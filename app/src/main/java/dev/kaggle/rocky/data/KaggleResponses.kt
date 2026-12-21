package dev.kaggle.rocky.data

import java.io.IOException
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Tolerant parsers for the Kaggle kernels endpoints.
 *
 * Kaggle's gateway is not consistent about response envelopes: depending on the
 * endpoint (and apparently the account / token), `kernels/list` may answer with a
 * bare JSON array `[{...}]` or with `{"kernels":[...],"nextPageToken":"..."}`.
 * The same applies to files/output. These helpers accept both shapes and are
 * forgiving about field naming (camelCase vs snake_case) and primitive types.
 */
object KaggleResponses {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    private val isoDate = Regex("^\\d{4}-\\d{2}-\\d{2}")

    fun parseKernelList(body: String): KernelListResponse {
        val root = parseRoot(body)
        return when (root) {
            is JsonArray -> KernelListResponse(kernels = root.mapNotNull { it.toKernelOrNull() })
            is JsonObject -> {
                val array = root.arr("kernels", "items", "data", "results")
                KernelListResponse(
                    kernels = array?.mapNotNull { it.toKernelOrNull() }.orEmpty(),
                    nextPageToken = root.str("nextPageToken", "next_page_token", "nextPage", "next") ?: "",
                )
            }
            else -> KernelListResponse()
        }
    }

    fun parseKernelPull(body: String): KernelPullResponse {
        val root = parseRoot(body)
        val obj = root as? JsonObject
            ?: throw IOException("Kaggle mengirim isi notebook dengan format yang tidak dikenali.")

        val looksLikeNotebook = obj.containsKey("cells") || obj.containsKey("nbformat")
        if (looksLikeNotebook) {
            return KernelPullResponse(
                metadata = null,
                blob = KernelBlobDto(source = body.trim()),
            )
        }

        val metaObj = obj.obj("metadata", "meta", "kernelMetadata", "kernel")
        val metadata = metaObj?.toKernelMetadata()
        val blobElement = obj["blob"]
        val blobObj = blobElement as? JsonObject

        val source = when {
            blobElement is JsonPrimitive -> blobElement.contentOrNull()
            blobObj != null -> sourceFrom(blobObj)
            else -> sourceFrom(obj)
        } ?: ""

        val blob = if (blobElement != null || source.isNotBlank()) {
            KernelBlobDto(
                source = source,
                language = blobObj?.str("language", "languageName", "kernelLanguage")
                    ?: metadata?.language.orEmpty(),
                kernelType = blobObj?.str("kernelType", "kernel_type", "type")
                    ?: metadata?.kernelType.orEmpty(),
                slug = blobObj?.str("slug", "kernelSlug", "kernel_slug")
                    ?: metadata?.slug.orEmpty(),
            )
        } else {
            null
        }
        return KernelPullResponse(metadata = metadata, blob = blob)
    }

    fun parseKernelFiles(body: String): KernelFilesResponse {
        val root = parseRoot(body)
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("files", "items", "data", "results")
            else -> null
        }
        val files = array?.mapNotNull { element ->
            when (element) {
                is JsonObject -> KernelFileDto(
                    name = element.str("name", "fileName", "file_name", "filename", "path").orEmpty(),
                    size = element.lng("size", "totalBytes", "total_bytes", "fileSize", "bytes") ?: 0L,
                    creationDate = element.timestamp("creationDate", "creation_date", "createdAt", "lastModified")
                        ?: element.str("creationDate", "creation_date", "createdAt"),
                )
                is JsonPrimitive -> KernelFileDto(name = element.contentOrNull().orEmpty())
                else -> null
            }?.takeIf { it.name.isNotBlank() }
        }.orEmpty()
        val token = (root as? JsonObject)?.str("nextPageToken", "next_page_token") ?: ""
        return KernelFilesResponse(files = files, nextPageToken = token)
    }

    fun parseKernelOutput(body: String): KernelOutputResponse {
        val root = parseRoot(body)
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("files", "items", "data", "outputFiles", "results")
            else -> null
        }
        val files = array?.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            KernelOutputFileDto(
                fileName = o.str("fileName", "file_name", "filename", "name", "path").orEmpty(),
                url = o.str("url", "downloadUrl", "download_url", "link", "signedUrl", "signed_url").orEmpty(),
            )
        }?.filter { it.fileName.isNotBlank() && it.url.isNotBlank() }.orEmpty()
        val obj = root as? JsonObject
        return KernelOutputResponse(
            files = files,
            log = obj?.str("log", "outputLog", "sessionLog"),
            nextPageToken = obj?.str("nextPageToken", "next_page_token") ?: "",
        )
    }

    fun parseKernelStatus(body: String): KernelStatusResponse {
        val root = parseRoot(body)
        return when (root) {
            is JsonPrimitive -> KernelStatusResponse(status = root.contentOrNull().orEmpty())
            is JsonObject -> KernelStatusResponse(
                status = root.str("status", "state").orEmpty(),
                failureMessage = root.str("failureMessage", "failure_message", "error", "message"),
            )
            else -> KernelStatusResponse()
        }
    }

    /** Parses `POST /api/i/users.UsersService/GetCurrentUser` to obtain the numeric user ID. */
    fun parseCurrentUserId(body: String): Long? {
        val root = parseRoot(body) as? JsonObject ?: return null
        return root.lng("id", "userId", "user_id")
    }

    /** Parses `POST /api/i/search.SearchContentService/ListSearchContent` documents into KernelMetadataDto. */
    fun parseSearchContentList(body: String): KernelListResponse {
        val root = parseRoot(body) as? JsonObject ?: return KernelListResponse()
        val docs = root.arr("documents") ?: return KernelListResponse()
        val kernels = docs.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val ownerObj = o.obj("ownerUser")
            val enriched = o.obj("enrichedInfo")
            val urlPath = enriched?.str("url").orEmpty().trim('/')
            val urlParts = urlPath.split('/')
            val author = ownerObj?.str("userName", "displayName")
                ?: urlParts.getOrNull(1).takeIf { urlParts.firstOrNull() == "code" }
                .orEmpty()
            val slug = o.str("slug")
                ?: urlParts.getOrNull(2).takeIf { urlParts.firstOrNull() == "code" }
                .orEmpty()
            val ref = if (author.isNotBlank() && slug.isNotBlank()) "$author/$slug" else ""
            if (ref.isBlank() && slug.isBlank()) return@mapNotNull null
            KernelMetadataDto(
                id = o.lng("id") ?: 0L,
                ref = ref,
                title = o.str("title") ?: slug,
                author = author,
                slug = slug,
                lastRunTime = o.timestamp("updateTime", "createTime"),
                language = "python",
                kernelType = "notebook",
                isPrivate = o.bool("isPrivate") ?: false,
                totalVotes = o.int("votes") ?: 0,
            )
        }
        val nextToken = root.str("nextPageToken", "next_page_token") ?: ""
        return KernelListResponse(kernels = kernels, nextPageToken = nextToken)
    }

    /** Parses `POST /api/i/kernels.KernelsService/GetKernelLandingPage` shelves into KernelMetadataDto. */
    fun parseLandingPage(body: String): KernelListResponse {
        val root = parseRoot(body) as? JsonObject ?: return KernelListResponse()
        val shelves = root.arr("shelves") ?: return KernelListResponse()
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<KernelMetadataDto>()
        for (shelfEl in shelves) {
            val shelf = shelfEl as? JsonObject ?: continue
            val kernels = shelf.arr("kernels") ?: continue
            for (kEl in kernels) {
                val o = kEl as? JsonObject ?: continue
                val authorObj = o.obj("author")
                val scriptUrl = o.str("scriptUrl").orEmpty().trim('/')
                val urlParts = scriptUrl.split('/')
                val author = authorObj?.str("userName", "displayName")
                    ?: urlParts.getOrNull(1).takeIf { urlParts.firstOrNull() == "code" }
                    .orEmpty()
                val slug = o.str("currentUrlSlug", "slug")
                    ?: urlParts.getOrNull(2).takeIf { urlParts.firstOrNull() == "code" }
                    .orEmpty()
                val ref = if (author.isNotBlank() && slug.isNotBlank()) "$author/$slug" else ""
                if (ref.isBlank() || !seen.add(ref)) continue
                val isNotebook = o.bool("isNotebook") ?: true
                result.add(
                    KernelMetadataDto(
                        id = o.lng("id") ?: 0L,
                        ref = ref,
                        title = o.str("title") ?: slug,
                        author = author,
                        slug = slug,
                        lastRunTime = o.timestamp("lastRunTime", "scriptVersionDateCreated", "dateCreated"),
                        language = (o.str("languageName", "aceLanguageName") ?: "python").lowercase(),
                        kernelType = if (isNotebook) "notebook" else "script",
                        totalVotes = o.int("totalVotes") ?: 0,
                        categoryIds = o.str("categories"),
                    )
                )
            }
        }
        return KernelListResponse(kernels = result)
    }

    /** Metadata extracted from `POST /api/i/kernels.KernelsService/GetOrCreateKernelSession`. */
    data class WebSessionDraft(
        val sessionId: Long = 0L,
        val sessionStatus: String = "",
        val sessionTimeoutSeconds: Int = 0,
        val enableLsp: Boolean = false,
        val sequence: Long = 0L,
        val kernelVersionId: Long = 0L,
        val blobId: Long = 0L,
        val dockerImageVersionId: Long = 0L,
        val sourceUrl: String = "",
        val rawSourceType: String = "EDITOR_TYPE_NOTEBOOK",
        val rawLanguage: String = "LANGUAGE_PYTHON",
        val language: String = "python",
        val kernelType: String = "notebook",
        val isInternetEnabled: Boolean = false,
        val accelerator: String = "ACCELERATOR_TYPE_NONE",
        val isGpuEnabled: Boolean = false,
    )

    data class QuotaBucket(
        val timeUsed: String = "0s",
        val totalTimeAllowed: String = "",
        val timeReserved: String = "0s",
        val minimumTimeAllowed: String = "",
    ) {
        val usedSeconds: Long get() = parseDurationSeconds(timeUsed)
        val totalSeconds: Long get() = parseDurationSeconds(totalTimeAllowed)
        val fraction: Float
            get() = if (totalSeconds > 0L) (usedSeconds.toFloat() / totalSeconds).coerceIn(0f, 1f) else 0f
    }

    data class AcceleratorQuotaInfo(
        val quotaRefreshTime: String? = null,
        val gpuQuota: QuotaBucket = QuotaBucket(),
        val tpuQuota: QuotaBucket = QuotaBucket(),
    )

    data class KernelVersionItem(
        val versionId: Long = 0L,
        val versionNumber: Int = 0,
        val versionName: String = "",
        val versionType: String = "",
        val status: String = "",
        val dateEvaluated: String? = null,
        val runTimeSeconds: Double? = null,
        val linesTotal: Int = 0,
        val linesInserted: Int = 0,
        val viewerUrl: String? = null,
    )

    data class KernelDraftUpdateResult(
        val sequence: Long = 0L,
        val kernelVersionId: Long = 0L,
        val isInternetEnabled: Boolean? = null,
        val dockerImageVersionId: Long? = null,
    )

    /** Result of `POST /api/i/kernels.LegacyKernelsService/GetKernelViewModel`. */
    data class WebKernelViewModel(
        val metadata: KernelMetadataDto,
        val status: KernelStatusResponse,
        val renderedOutputUrl: String? = null,
        val dataSourceNames: List<String> = emptyList(),
    )

    /** Parses `POST /api/i/kernels.KernelsService/GetKernel` for owned/private notebooks. */
    fun parseKernel(body: String, fallbackOwner: String = "", fallbackSlug: String = ""): KernelMetadataDto? {
        val o = parseRoot(body) as? JsonObject ?: return null
        val authorObj = o.obj("author")
        val urlParts = o.str("url").orEmpty().trim('/').split('/')
        val author = authorObj?.str("userName", "displayName")
            ?: urlParts.getOrNull(1).takeIf { urlParts.firstOrNull() == "code" }
            ?: fallbackOwner
        val slug = o.str("slug", "currentUrlSlug")
            ?: urlParts.getOrNull(2).takeIf { urlParts.firstOrNull() == "code" }
            ?: fallbackSlug
        val ref = if (author.isNotBlank() && slug.isNotBlank()) "$author/$slug" else ""
        if (ref.isBlank() && (o.lng("id") ?: 0L) == 0L) return null
        return KernelMetadataDto(
            id = o.lng("id") ?: 0L,
            ref = ref,
            title = o.str("title") ?: slug.ifBlank { ref },
            author = author,
            slug = slug,
            lastRunTime = o.timestamp("updatedTime", "lastRunTime"),
            isPrivate = o.bool("isPrivate") ?: false,
        )
    }

    /** Parses `POST /api/i/kernels.KernelsService/GetOrCreateKernelSession`. */
    fun parseKernelSession(body: String): WebSessionDraft? {
        val o = parseRoot(body) as? JsonObject ?: return null
        val draft = o.obj("draft")
        val blob = draft?.obj("blob")
        val settings = blob?.obj("settings")
        val rawLangEnum = settings?.str("language").orEmpty().ifBlank { "LANGUAGE_PYTHON" }
        val rawLang = rawLangEnum.lowercase()
        val lang = when {
            "python" in rawLang -> "python"
            rawLang == "r" || "language_r" in rawLang -> "r"
            rawLang.isNotBlank() -> rawLang.removePrefix("language_")
            else -> "python"
        }
        val rawSourceEnum = settings?.str("sourceType").orEmpty().ifBlank { "EDITOR_TYPE_NOTEBOOK" }
        val rawSourceType = rawSourceEnum.lowercase()
        val kernelType = when {
            "script" in rawSourceType -> "script"
            else -> "notebook"
        }
        val accel = settings?.str("accelerator").orEmpty().ifBlank { "ACCELERATOR_TYPE_NONE" }
        val isGpu = settings?.bool("isGpuEnabled") ?: accel.contains("GPU", ignoreCase = true)
        val sourceUrl = blob?.str("sourceUrl").orEmpty()
        return WebSessionDraft(
            sessionId = o.lng("sessionId") ?: 0L,
            sessionStatus = o.str("sessionStatus").orEmpty(),
            sessionTimeoutSeconds = o.int("sessionTimeoutSeconds") ?: 0,
            enableLsp = o.bool("enableLsp") ?: false,
            sequence = draft?.lng("sequence") ?: 0L,
            kernelVersionId = draft?.lng("kernelVersionId") ?: 0L,
            blobId = blob?.lng("id") ?: 0L,
            dockerImageVersionId = settings?.lng("dockerImageVersionId") ?: 0L,
            sourceUrl = sourceUrl,
            rawSourceType = rawSourceEnum,
            rawLanguage = rawLangEnum,
            language = lang,
            kernelType = kernelType,
            isInternetEnabled = settings?.bool("isInternetEnabled") ?: false,
            accelerator = accel,
            isGpuEnabled = isGpu,
        )
    }

    /** Parses `POST /api/i/kernels.KernelsService/GetAcceleratorQuotaStatistics`. */
    fun parseAcceleratorQuota(body: String): AcceleratorQuotaInfo? {
        val o = parseRoot(body) as? JsonObject ?: return null
        fun parseBucket(key: String): QuotaBucket {
            val b = o.obj(key) ?: return QuotaBucket()
            return QuotaBucket(
                timeUsed = b.str("timeUsed") ?: "0s",
                totalTimeAllowed = b.str("totalTimeAllowed").orEmpty(),
                timeReserved = b.str("timeReserved") ?: "0s",
                minimumTimeAllowed = b.str("minimumTimeAllowed").orEmpty(),
            )
        }
        return AcceleratorQuotaInfo(
            quotaRefreshTime = o.timestamp("quotaRefreshTime") ?: o.str("quotaRefreshTime"),
            gpuQuota = parseBucket("gpuQuota"),
            tpuQuota = parseBucket("tpuQuota"),
        )
    }

    /** Parses `POST /api/i/kernels.KernelsService/ListKernelVersions`. */
    fun parseKernelVersions(body: String): List<KernelVersionItem> {
        val o = parseRoot(body) as? JsonObject ?: return emptyList()
        val items = o.arr("items") ?: return emptyList()
        return items.mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            val ver = item.obj("version")
            val run = item.obj("run")
            val runInfo = run?.obj("runInfo")
            val runTime = (runInfo?.get("runTimeSeconds") as? JsonPrimitive)?.contentOrNull()?.toDoubleOrNull()
            KernelVersionItem(
                versionId = ver?.lng("id") ?: 0L,
                versionNumber = ver?.int("versionNumber") ?: run?.int("kernelVersionNumber") ?: 0,
                versionName = ver?.str("versionName").orEmpty(),
                versionType = ver?.str("versionType") ?: run?.str("kernelVersionType").orEmpty(),
                status = run?.str("status").orEmpty().lowercase(),
                dateEvaluated = run?.timestamp("dateEvaluated", "dateCreated"),
                runTimeSeconds = runTime,
                linesTotal = ver?.int("linesTotal") ?: 0,
                linesInserted = ver?.int("linesInserted") ?: 0,
                viewerUrl = item.str("viewerUrl"),
            )
        }
    }

    /** Parses `POST /api/i/kernels.KernelsService/UpdateKernelDraft`. */
    fun parseDraftUpdateResult(body: String): KernelDraftUpdateResult? {
        val o = parseRoot(body) as? JsonObject ?: return null
        val newSettings = o.obj("newSettings")
        return KernelDraftUpdateResult(
            sequence = o.lng("sequence") ?: 0L,
            kernelVersionId = o.lng("kernelVersionId") ?: 0L,
            isInternetEnabled = newSettings?.bool("isInternetEnabled"),
            dockerImageVersionId = newSettings?.lng("dockerImageVersionId"),
        )
    }

    private fun parseDurationSeconds(raw: String): Long {
        val cleaned = raw.trim().removeSuffix("s")
        return cleaned.toDoubleOrNull()?.toLong() ?: 0L
    }

    /** Parses `POST /api/i/kernels.LegacyKernelsService/GetKernelViewModel`. */
    fun parseKernelViewModel(
        body: String,
        fallbackOwner: String = "",
        fallbackSlug: String = "",
    ): WebKernelViewModel? {
        val root = parseRoot(body) as? JsonObject ?: return null
        val kernelObj = root.obj("kernel") ?: return null
        val runObj = root.obj("kernelRun")
        val authorObj = root.obj("author") ?: kernelObj.obj("author")
        val urlParts = kernelObj.str("url").orEmpty().trim('/').split('/')
        val author = authorObj?.str("userName", "displayName")
            ?: urlParts.getOrNull(1).takeIf { urlParts.firstOrNull() == "code" }
            ?: fallbackOwner
        val slug = kernelObj.str("slug", "currentUrlSlug")
            ?: urlParts.getOrNull(2).takeIf { urlParts.firstOrNull() == "code" }
            ?: fallbackSlug
        val ref = if (author.isNotBlank() && slug.isNotBlank()) "$author/$slug" else ""
        val rawLang = runObj?.str("language").orEmpty().lowercase()
        val lang = when {
            "python" in rawLang -> "python"
            rawLang == "r" || "language_r" in rawLang -> "r"
            rawLang.isNotBlank() -> rawLang.removePrefix("language_")
            else -> "python"
        }
        val rawSourceType = runObj?.str("sourceType").orEmpty().lowercase()
        val kernelType = if ("script" in rawSourceType) "script" else "notebook"
        val dataSources = root.arr("renderableDataSources")
            ?.mapNotNull { (it as? JsonObject)?.str("name") }
            .orEmpty()
        val runInfo = runObj?.obj("runInfo")
        val dockerImage = runInfo?.str("dockerImageName")
        val versionNum = root.int("currentVersionNumber")
            ?: runObj?.int("kernelVersionNumber")
            ?: 0
        val voteBtn = root.obj("voteButton")
        val meta = KernelMetadataDto(
            id = kernelObj.lng("id") ?: 0L,
            ref = ref,
            title = kernelObj.str("title") ?: runObj?.str("title") ?: slug.ifBlank { ref },
            author = author,
            slug = slug,
            lastRunTime = runObj?.timestamp("dateEvaluated", "dateCreated")
                ?: kernelObj.timestamp("updatedTime"),
            language = lang,
            kernelType = kernelType,
            isPrivate = kernelObj.bool("isPrivate") ?: false,
            totalVotes = voteBtn?.int("medalVotes") ?: 0,
            currentVersionNumber = versionNum,
            dockerImage = dockerImage,
            datasetDataSources = dataSources.takeIf { it.isNotEmpty() }?.joinToString(", "),
        )
        val rawStatus = runObj?.str("status").orEmpty().lowercase()
        val status = KernelStatusResponse(
            status = rawStatus,
            failureMessage = null,
        )
        return WebKernelViewModel(
            metadata = meta,
            status = status,
            renderedOutputUrl = runObj?.str("renderedOutputUrl"),
            dataSourceNames = dataSources,
        )
    }

    // ---- helpers ----

    private fun parseRoot(body: String): JsonElement? {
        val cleaned = body.trim().trimStart('\uFEFF')
        if (cleaned.isEmpty()) return null
        return runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
    }

    private fun sourceFrom(o: JsonObject): String? {
        val value = o["source"] ?: o["code"] ?: o["content"] ?: return null
        return when (value) {
            is JsonNull -> null
            is JsonPrimitive -> value.contentOrNull()
            is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull() }.joinToString("")
            is JsonObject -> value.toString()
        }
    }

    private fun JsonElement.toKernelOrNull(): KernelMetadataDto? {
        val o = this as? JsonObject ?: return null
        val kernel = o.toKernelMetadata()
        return kernel.takeIf { it.ref.isNotBlank() || it.id != 0L || it.title.isNotBlank() }
    }

    private fun JsonObject.toKernelMetadata(): KernelMetadataDto {
        val author = str("author", "ownerName", "owner_name", "owner", "userName", "username", "creatorName")
            .orEmpty()
        val slug = str("slug", "kernelSlug", "kernel_slug", "kernelName", "kernel_name", "name")
            .orEmpty()
        var ref = str("ref", "kernelRef", "kernel_ref", "fullRef", "full_ref").orEmpty().trim('/')
        if (ref.isBlank() && author.isNotBlank() && slug.isNotBlank()) ref = "$author/$slug"
        val finalAuthor = author.ifBlank { ref.substringBefore('/', "") }
        val finalSlug = slug.ifBlank { ref.substringAfter('/', "") }

        return KernelMetadataDto(
            id = lng("id", "kernelId", "kernel_id", "idNo", "id_no") ?: 0L,
            ref = ref,
            title = str("title", "kernelTitle", "kernel_title")?.takeIf { it.isNotBlank() }
                ?: finalSlug.ifBlank { ref },
            author = finalAuthor,
            slug = finalSlug,
            lastRunTime = timestamp("lastRunTime", "last_run_time", "lastRun", "dateRun", "runTime", "updated"),
            language = str("language", "languageName", "language_name", "kernelLanguage") ?: "python",
            kernelType = str("kernelType", "kernel_type", "type") ?: "notebook",
            isPrivate = bool("isPrivate", "is_private", "private") ?: false,
            enableGpu = bool("enableGpu", "enable_gpu", "gpu", "isGpuEnabled") ?: false,
            enableTpu = bool("enableTpu", "enable_tpu", "tpu", "isTpuEnabled") ?: false,
            enableInternet = bool("enableInternet", "enable_internet", "internet") ?: false,
            totalVotes = int("totalVotes", "total_votes", "voteCount", "vote_count", "votes") ?: 0,
            currentVersionNumber = int(
                "currentVersionNumber",
                "current_version_number",
                "versionNumber",
                "version_number",
                "currentVersion",
                "version",
            ) ?: 0,
            dockerImage = str("dockerImage", "docker_image")?.takeIf { it.isNotBlank() },
            machineShape = str("machineShape", "machine_shape", "accelerator")?.takeIf { it.isNotBlank() },
            categoryIds = str("categoryIds", "category_ids", "keywords")?.takeIf { it.isNotBlank() },
            datasetDataSources = str("datasetDataSources", "dataset_data_sources", "datasetSources"),
            competitionDataSources = str("competitionDataSources", "competition_data_sources", "competitionSources"),
            kernelDataSources = str("kernelDataSources", "kernel_data_sources", "kernelSources"),
            modelDataSources = str("modelDataSources", "model_data_sources", "modelSources"),
        )
    }

    private fun JsonObject.obj(vararg keys: String): JsonObject? {
        for (key in keys) {
            val value = this[key]
            if (value is JsonObject) return value
        }
        return null
    }

    private fun JsonObject.arr(vararg keys: String): JsonArray? {
        for (key in keys) {
            val value = this[key]
            if (value is JsonArray) return value
        }
        return null
    }

    private fun JsonObject.str(vararg keys: String): String? {
        for (key in keys) {
            val value = this[key] ?: continue
            val text = when (value) {
                is JsonNull -> null
                is JsonPrimitive -> value.contentOrNull()
                is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull() }
                    .joinToString(", ")
                    .takeIf { it.isNotBlank() }
                else -> null
            }
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun JsonObject.timestamp(vararg keys: String): String? {
        for (key in keys) {
            when (val value = this[key]) {
                null, is JsonNull -> continue
                is JsonObject -> {
                    // Protobuf Timestamp: {"seconds": 1700000000, "nanos": 0}
                    val seconds = (value["seconds"] as? JsonPrimitive)?.contentOrNull()?.toLongOrNull()
                    if (seconds != null && seconds > 0) return Instant.ofEpochSecond(seconds).toString()
                }
                is JsonPrimitive -> {
                    val content = value.contentOrNull() ?: continue
                    if (isoDate.containsMatchIn(content)) return content
                    val number = content.toDoubleOrNull() ?: continue
                    if (number <= 0.0) continue
                    val millis = if (number > 100_000_000_000.0) number.toLong() else (number * 1000).toLong()
                    return Instant.ofEpochMilli(millis).toString()
                }
                else -> Unit
            }
        }
        return null
    }

    private fun JsonObject.lng(vararg keys: String): Long? {
        for (key in keys) {
            val value = this[key] as? JsonPrimitive ?: continue
            if (value is JsonNull) continue
            val content = value.contentOrNull() ?: continue
            val parsed = content.toLongOrNull() ?: content.toDoubleOrNull()?.toLong()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun JsonObject.int(vararg keys: String): Int? = lng(*keys)?.toInt()

    private fun JsonObject.bool(vararg keys: String): Boolean? {
        for (key in keys) {
            val value = this[key] as? JsonPrimitive ?: continue
            if (value is JsonNull) continue
            when (value.contentOrNull()?.lowercase()) {
                "true", "1", "yes" -> return true
                "false", "0", "no" -> return false
            }
        }
        return null
    }

    /** `JsonPrimitive.content` returns "null" for JSON nulls; this normalises that to Kotlin null. */
    private fun JsonPrimitive.contentOrNull(): String? {
        if (this is JsonNull) return null
        val text = content
        return if (!isString && text == "null") null else text
    }
}
