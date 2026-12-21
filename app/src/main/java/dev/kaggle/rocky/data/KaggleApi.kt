package dev.kaggle.rocky.data

import android.webkit.CookieManager
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

class KaggleApiException(
    val statusCode: Int,
    message: String,
) : IOException(message) {
    val isAuthError: Boolean get() = statusCode == 401 || statusCode == 403
}

class NotAuthenticatedException : IOException("Belum login ke Kaggle")

/**
 * Thin, dependency-light client for the Kaggle notebooks API.
 *
 * - Token / Basic credentials use the official `/api/v1/kernels/...` REST endpoints.
 * - Browser Cookie sessions use Kaggle's authenticated web endpoints (`/api/i/...`)
 *   for listing/search/your-work/verification, while keeping `/api/v1/kernels/pull`
 *   and `/api/v1/kernels/output` which accept session cookies + `X-XSRF-TOKEN`.
 */
class KaggleApi(
    private val client: OkHttpClient,
    private val credentials: CredentialStore,
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Volatile
    private var cachedOwnerUserId: Long? = null

    suspend fun listKernels(
        query: String? = null,
        sortBy: String = "hotness",
        page: Int = 1,
        pageSize: Int = 20,
        user: String? = null,
        language: String? = null,
        group: String? = null,
    ): KernelListResponse {
        val stored = credentials.current() ?: throw NotAuthenticatedException()
        if (stored is Credentials.Cookie) {
            return listKernelsWithCookie(
                cookie = stored,
                query = query,
                sortBy = sortBy,
                page = page,
                pageSize = pageSize,
                language = language,
                group = group,
            )
        }
        val url = base("kernels/list")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("pageSize", pageSize.toString())
            .addQueryParameter("sortBy", sortBy)
            .apply {
                query?.takeIf { it.isNotBlank() }?.let { addQueryParameter("search", it) }
                user?.takeIf { it.isNotBlank() }?.let { addQueryParameter("user", it) }
                language?.takeIf { it.isNotBlank() }?.let { addQueryParameter("language", it) }
                group?.takeIf { it.isNotBlank() }?.let { addQueryParameter("group", it) }
            }
            .build()
        return KaggleResponses.parseKernelList(get(url))
    }

    private suspend fun listKernelsWithCookie(
        cookie: Credentials.Cookie,
        query: String?,
        sortBy: String,
        page: Int,
        pageSize: Int,
        language: String?,
        group: String?,
    ): KernelListResponse {
        val isYourWork = group.equals("profile", ignoreCase = true)
        if (isYourWork) {
            val uid = resolveCurrentUserId(cookie)
            val body = buildJsonObject {
                put("pageSize", pageSize)
                put("skip", ((page - 1).coerceAtLeast(0)) * pageSize)
                put(
                    "filters",
                    buildJsonObject {
                        put("query", query.orEmpty())
                        put("documentTypes", buildJsonArray { add("KERNEL") })
                        put("listType", "LIST_TYPE_YOUR_WORK")
                        put("privacy", "ALL")
                        if (uid != null && uid > 0) {
                            put("ownerUserId", uid)
                        }
                    },
                )
            }
            val raw = postInternal("search.SearchContentService/ListSearchContent", body.toString(), cookie)
            return KaggleResponses.parseSearchContentList(raw)
        }

        // For the initial Trending view, pull curated shelves from GetKernelLandingPage
        // (richer metadata: language, notebook/script, votes, lastRunTime).
        val landingItems = if (query.isNullOrBlank() && page == 1 && sortBy == "hotness") {
            runCatching {
                val rawLanding = postInternal("kernels.KernelsService/GetKernelLandingPage", "{}", cookie)
                KaggleResponses.parseLandingPage(rawLanding).kernels
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val searchBody = buildJsonObject {
            put("pageSize", pageSize)
            put("skip", ((page - 1).coerceAtLeast(0)) * pageSize)
            put(
                "filters",
                buildJsonObject {
                    put("query", query.orEmpty())
                    put("documentTypes", buildJsonArray { add("KERNEL") })
                },
            )
        }
        val rawSearch = postInternal("search.SearchContentService/ListSearchContent", searchBody.toString(), cookie)
        val searchItems = KaggleResponses.parseSearchContentList(rawSearch).kernels
        val merged = (landingItems + searchItems).distinctBy { it.ref }
        val filtered = if (!language.isNullOrBlank() && landingItems.isNotEmpty()) {
            merged.filter { it.language.equals(language, ignoreCase = true) }
        } else {
            merged
        }
        return KernelListResponse(kernels = filtered)
    }

    suspend fun pullKernel(owner: String, slug: String, version: Int? = null): KernelPullResponse {
        val url = base("kernels/pull")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .apply { version?.let { addQueryParameter("versionLabel", "V$it") } }
            .build()
        val cookieCreds = credentials.current() as? Credentials.Cookie
        return try {
            val parsed = KaggleResponses.parseKernelPull(get(url))
            val blob = parsed.blob
            val meta = (parsed.metadata ?: KernelMetadataDto()).let { m ->
                m.copy(
                    ref = m.ref.ifBlank { "$owner/$slug" },
                    author = m.author.ifBlank { owner },
                    slug = m.slug.ifBlank { slug },
                    title = m.title.ifBlank { m.ref.ifBlank { "$owner/$slug" } },
                    language = m.language.ifBlank { blob?.language.orEmpty() }.ifBlank { "python" },
                    kernelType = m.kernelType.ifBlank { blob?.kernelType.orEmpty() }.ifBlank { "notebook" },
                )
            }
            KernelPullResponse(metadata = meta, blob = blob)
        } catch (e: KaggleApiException) {
            // Private owned notebooks return 403 "Permission 'kernels.get' was denied" on
            // /api/v1/kernels/pull with cookie-only auth; load via Kaggle's web endpoints.
            if (e.isAuthError && cookieCreds != null) {
                pullKernelWithCookie(owner, slug, cookieCreds)
            } else {
                throw e
            }
        }
    }

    private suspend fun pullKernelWithCookie(
        owner: String,
        slug: String,
        cookie: Credentials.Cookie,
    ): KernelPullResponse {
        val getKernelBody = buildJsonObject {
            put("username", owner)
            put("slug", slug)
        }
        val rawKernel = postInternal("kernels.KernelsService/GetKernel", getKernelBody.toString(), cookie)
        val kernelMeta = KaggleResponses.parseKernel(rawKernel, owner, slug)
            ?: throw IOException("Notebook tidak ditemukan di sesi cookie.")
        if (kernelMeta.id <= 0L) {
            throw IOException("ID notebook tidak tersedia dari Kaggle.")
        }

        val sessionBody = buildJsonObject {
            put("kernelId", kernelMeta.id)
        }
        val rawSession = postInternal(
            "kernels.KernelsService/GetOrCreateKernelSession",
            sessionBody.toString(),
            cookie,
        )
        val draft = KaggleResponses.parseKernelSession(rawSession)
            ?: throw IOException("Draft notebook tidak dapat dibaca.")
        if (draft.sourceUrl.isBlank()) {
            throw IOException("URL sumber notebook kosong. Coba buka di editor interaktif.")
        }

        val source = getExternal(draft.sourceUrl)
        val viewModel = runCatching {
            val vmBody = buildJsonObject {
                put("authorUserName", owner)
                put("kernelSlug", slug)
                put("kernelVersionId", 0)
            }
            val rawVm = postInternal(
                "kernels.LegacyKernelsService/GetKernelViewModel",
                vmBody.toString(),
                cookie,
            )
            KaggleResponses.parseKernelViewModel(rawVm, owner, slug)
        }.getOrNull()

        val baseMeta = viewModel?.metadata ?: kernelMeta
        val meta = baseMeta.copy(
            id = baseMeta.id.takeIf { it > 0L } ?: kernelMeta.id,
            ref = baseMeta.ref.ifBlank { "$owner/$slug" },
            author = baseMeta.author.ifBlank { owner },
            slug = baseMeta.slug.ifBlank { slug },
            title = baseMeta.title.ifBlank { kernelMeta.title }.ifBlank { "$owner/$slug" },
            language = baseMeta.language.ifBlank { draft.language }.ifBlank { "python" },
            kernelType = baseMeta.kernelType.ifBlank { draft.kernelType }.ifBlank { "notebook" },
            isPrivate = baseMeta.isPrivate || kernelMeta.isPrivate,
            enableInternet = draft.isInternetEnabled,
        )
        val blob = KernelBlobDto(
            source = source,
            language = meta.language,
            kernelType = meta.kernelType,
            slug = meta.slug,
        )
        return KernelPullResponse(metadata = meta, blob = blob)
    }

    suspend fun listFiles(owner: String, slug: String, pageSize: Int = 100): KernelFilesResponse {
        val url = base("kernels/files")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .addQueryParameter("pageSize", pageSize.toString())
            .build()
        return try {
            KaggleResponses.parseKernelFiles(get(url))
        } catch (e: KaggleApiException) {
            // /api/v1/kernels/files rejects cookie-only sessions; derive file names from
            // /api/v1/kernels/output which accepts session cookies + X-XSRF-TOKEN for public notebooks.
            if (e.isAuthError && credentials.current() is Credentials.Cookie) {
                val out = listOutput(owner, slug, pageSize)
                KernelFilesResponse(
                    files = out.files.map { KernelFileDto(name = it.fileName) },
                    nextPageToken = out.nextPageToken,
                )
            } else {
                throw e
            }
        }
    }

    suspend fun listOutput(owner: String, slug: String, pageSize: Int = 200): KernelOutputResponse {
        val url = base("kernels/output")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .addQueryParameter("pageSize", pageSize.toString())
            .build()
        return try {
            KaggleResponses.parseKernelOutput(get(url))
        } catch (e: KaggleApiException) {
            if (e.isAuthError && credentials.current() is Credentials.Cookie) {
                KernelOutputResponse()
            } else {
                throw e
            }
        }
    }

    suspend fun status(owner: String, slug: String): KernelStatusResponse {
        val url = base("kernels/status")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .build()
        val cookieCreds = credentials.current() as? Credentials.Cookie
        return try {
            KaggleResponses.parseKernelStatus(get(url))
        } catch (e: KaggleApiException) {
            if (e.isAuthError && cookieCreds != null) {
                val vmBody = buildJsonObject {
                    put("authorUserName", owner)
                    put("kernelSlug", slug)
                    put("kernelVersionId", 0)
                }
                val rawVm = postInternal(
                    "kernels.LegacyKernelsService/GetKernelViewModel",
                    vmBody.toString(),
                    cookieCreds,
                )
                KaggleResponses.parseKernelViewModel(rawVm, owner, slug)?.status
                    ?: KernelStatusResponse()
            } else {
                throw e
            }
        }
    }

    /** Complete bundle loaded in the background for the native Jetpack Compose editor. */
    data class EditorSessionBundle(
        val metadata: KernelMetadataDto,
        val draft: KaggleResponses.WebSessionDraft,
        val rawSource: String,
        val quota: KaggleResponses.AcceleratorQuotaInfo? = null,
        val versions: List<KaggleResponses.KernelVersionItem> = emptyList(),
        val viewModelStatus: String = "",
    )

    /**
     * Loads notebook metadata, draft session, `.ipynb` source, accelerator quota, and
     * version history concurrently via Kaggle's `/api/i/kernels.KernelsService` endpoints.
     */
    suspend fun loadEditorSession(owner: String, slug: String): EditorSessionBundle {
        val cookie = requireCookieForEditor()
        val rawKernel = postInternal(
            "kernels.KernelsService/GetKernel",
            buildJsonObject {
                put("username", owner)
                put("slug", slug)
            }.toString(),
            cookie,
        )
        val kernelMeta = KaggleResponses.parseKernel(rawKernel, owner, slug)
            ?: throw IOException("Notebook tidak ditemukan.")
        if (kernelMeta.id <= 0L) {
            throw IOException("ID notebook tidak tersedia dari Kaggle.")
        }

        val rawSession = postInternal(
            "kernels.KernelsService/GetOrCreateKernelSession",
            buildJsonObject { put("kernelId", kernelMeta.id) }.toString(),
            cookie,
        )
        val draft = KaggleResponses.parseKernelSession(rawSession)
            ?: throw IOException("Sesi draft notebook tidak dapat dibaca.")

        return coroutineScope {
            val sourceDeferred = async {
                val fromUrl = if (draft.sourceUrl.isNotBlank()) {
                    runCatching { getExternal(draft.sourceUrl) }.getOrNull()
                } else {
                    null
                }
                fromUrl?.takeIf { it.isNotBlank() }
                    ?: if (draft.sessionId > 0L) {
                        runCatching { getKernelSessionSource(draft.sessionId, cookie) }.getOrNull()
                    } else {
                        null
                    }
                    ?: ""
            }
            val viewModelDeferred = async {
                runCatching {
                    val rawVm = postInternal(
                        "kernels.LegacyKernelsService/GetKernelViewModel",
                        buildJsonObject {
                            put("authorUserName", owner)
                            put("kernelSlug", slug)
                            put("kernelVersionId", 0)
                        }.toString(),
                        cookie,
                    )
                    KaggleResponses.parseKernelViewModel(rawVm, owner, slug)
                }.getOrNull()
            }
            val quotaDeferred = async {
                runCatching { getAcceleratorQuota(cookie) }.getOrNull()
            }
            val versionsDeferred = async {
                runCatching { listKernelVersions(kernelMeta.id, cookie) }.getOrDefault(emptyList())
            }

            val source = sourceDeferred.await()
            val vm = viewModelDeferred.await()
            val quota = quotaDeferred.await()
            val versions = versionsDeferred.await()

            val baseMeta = vm?.metadata ?: kernelMeta
            val mergedMeta = baseMeta.copy(
                id = baseMeta.id.takeIf { it > 0L } ?: kernelMeta.id,
                ref = baseMeta.ref.ifBlank { "$owner/$slug" },
                author = baseMeta.author.ifBlank { owner },
                slug = baseMeta.slug.ifBlank { slug },
                title = baseMeta.title.ifBlank { kernelMeta.title }.ifBlank { "$owner/$slug" },
                language = baseMeta.language.ifBlank { draft.language }.ifBlank { "python" },
                kernelType = baseMeta.kernelType.ifBlank { draft.kernelType }.ifBlank { "notebook" },
                isPrivate = baseMeta.isPrivate || kernelMeta.isPrivate,
                enableInternet = draft.isInternetEnabled,
                enableGpu = draft.isGpuEnabled,
                enableTpu = draft.accelerator.contains("TPU", ignoreCase = true),
            )
            EditorSessionBundle(
                metadata = mergedMeta,
                draft = draft,
                rawSource = source,
                quota = quota,
                versions = versions,
                viewModelStatus = vm?.status?.status.orEmpty(),
            )
        }
    }

    /** Saves edited `.ipynb` source and runtime settings directly to Kaggle's draft backend. */
    suspend fun updateKernelDraft(
        kernelId: Long,
        sequence: Long,
        source: String,
        dockerImageVersionId: Long,
        rawLanguage: String,
        rawSourceType: String,
        isInternetEnabled: Boolean,
        accelerator: String,
        isGpuEnabled: Boolean,
    ): KaggleResponses.KernelDraftUpdateResult {
        val cookie = requireCookieForEditor()
        val body = buildJsonObject {
            put("kernelId", kernelId)
            put("sequence", sequence)
            put(
                "settings",
                buildJsonObject {
                    put("dataSources", buildJsonArray {})
                    put("accelerator", accelerator)
                    put("isInternetEnabled", isInternetEnabled)
                    put("language", rawLanguage)
                    put("sourceType", rawSourceType)
                    if (dockerImageVersionId > 0L) {
                        put("dockerImageVersionId", dockerImageVersionId)
                    }
                    put("isGpuEnabled", isGpuEnabled)
                },
            )
            put("source", source)
        }
        val raw = postInternal("kernels.KernelsService/UpdateKernelDraft", body.toString(), cookie)
        return KaggleResponses.parseDraftUpdateResult(raw)
            ?: KaggleResponses.KernelDraftUpdateResult(sequence = sequence + 1L)
    }

    /** Cancels an active interactive kernel session in the background. */
    suspend fun cancelKernelSession(sessionId: Long) {
        val cookie = requireCookieForEditor()
        val body = buildJsonObject { put("kernelSessionId", sessionId) }
        postInternal("kernels.KernelsService/CancelKernelSession", body.toString(), cookie)
    }

    /** Sends a keepalive ping so Kaggle doesn't time out an active interactive session. */
    suspend fun sendSessionKeepalive(sessionId: Long) {
        val cookie = requireCookieForEditor()
        val body = buildJsonObject { put("kernelSessionId", sessionId) }
        postInternal("kernels.KernelsService/UpdateKernelSessionKeepalive", body.toString(), cookie)
    }

    /** Refreshes GPU/TPU accelerator quota statistics. */
    suspend fun getAcceleratorQuota(): KaggleResponses.AcceleratorQuotaInfo? {
        val cookie = credentials.current() as? Credentials.Cookie ?: return null
        return runCatching { getAcceleratorQuota(cookie) }.getOrNull()
    }

    /** Refreshes kernel version history. */
    suspend fun listKernelVersions(kernelId: Long): List<KaggleResponses.KernelVersionItem> {
        val cookie = credentials.current() as? Credentials.Cookie ?: return emptyList()
        return runCatching { listKernelVersions(kernelId, cookie) }.getOrDefault(emptyList())
    }

    private suspend fun getAcceleratorQuota(cookie: Credentials.Cookie): KaggleResponses.AcceleratorQuotaInfo? {
        val raw = postInternal("kernels.KernelsService/GetAcceleratorQuotaStatistics", "{}", cookie)
        return KaggleResponses.parseAcceleratorQuota(raw)
    }

    private suspend fun listKernelVersions(
        kernelId: Long,
        cookie: Credentials.Cookie,
    ): List<KaggleResponses.KernelVersionItem> {
        val raw = postInternal(
            "kernels.KernelsService/ListKernelVersions",
            buildJsonObject { put("kernelId", kernelId) }.toString(),
            cookie,
        )
        return KaggleResponses.parseKernelVersions(raw)
    }

    private suspend fun getKernelSessionSource(sessionId: Long, cookie: Credentials.Cookie): String {
        return postInternal(
            "kernels.KernelsService/GetKernelSessionSource",
            buildJsonObject { put("kernelSessionId", sessionId) }.toString(),
            cookie,
        )
    }

    private suspend fun requireCookieForEditor(): Credentials.Cookie {
        return credentials.current() as? Credentials.Cookie
            ?: throw IOException(
                "Editor native memerlukan login Cookie Kaggle. Masuk ulang lewat tab Cookie di layar login."
            )
    }

    /** Cheapest call that validates stored credentials. */
    suspend fun verifyCredentials(): String =
        verifyCredentials(credentials.current() ?: throw NotAuthenticatedException())

    suspend fun verifyCredentials(candidate: Credentials): String {
        if (candidate is Credentials.Cookie) {
            // Validate directly via Kaggle's authenticated web endpoints (200 when active,
            // 401 when expired/invalid) and cache the numeric user ID for `Milik Saya`.
            val themeBody = postInternal("users.UsersService/GetCurrentUserTheme", "{}", candidate)
            runCatching {
                val userBody = postInternal("users.UsersService/GetCurrentUser", "{}", candidate)
                cachedOwnerUserId = KaggleResponses.parseCurrentUserId(userBody)
            }
            return if (themeBody.isNotBlank()) "session" else ""
        }
        val url = base("kernels/list")
            .addQueryParameter("page", "1")
            .addQueryParameter("pageSize", "1")
            .build()
        val body = get(url, candidate = candidate)
        return runCatching {
            KaggleResponses.parseKernelList(body).kernels.firstOrNull()?.ref.orEmpty()
        }.getOrDefault("")
    }

    private suspend fun resolveCurrentUserId(cookie: Credentials.Cookie): Long? {
        cachedOwnerUserId?.let { return it }
        return runCatching {
            val userBody = postInternal("users.UsersService/GetCurrentUser", "{}", cookie)
            KaggleResponses.parseCurrentUserId(userBody)?.also { cachedOwnerUserId = it }
        }.getOrNull()
    }

    private suspend fun postInternal(
        endpoint: String,
        jsonBody: String,
        cookie: Credentials.Cookie,
    ): String {
        val url = "https://www.kaggle.com/api/i/$endpoint".toHttpUrl()
        val xsrf = CookieParser.decodeXsrf(cookie.xsrfToken)
        return withContext(Dispatchers.IO) {
            val body = jsonBody.toRequestBody(JSON_MEDIA_TYPE)
            val requestBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Origin", "https://www.kaggle.com")
                .header("Referer", "https://www.kaggle.com/code")
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Cookie", cookie.cookieHeader)
                .post(body)
            if (xsrf.isNotBlank()) {
                requestBuilder.header("X-XSRF-TOKEN", xsrf)
            }
            val request = requestBuilder.build()
            var lastError: IOException? = null
            repeat(2) { attempt ->
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) return@withContext response.body?.string().orEmpty()
                        throw response.toException()
                    }
                } catch (e: KaggleApiException) {
                    throw e
                } catch (e: IOException) {
                    lastError = e
                    if (attempt == 0) Thread.sleep(600)
                }
            }
            throw lastError ?: IOException("Permintaan ke Kaggle gagal")
        }
    }

    /** Downloads pre-signed external URLs (e.g. GCS draft `.ipynb`) without Kaggle cookies. */
    private suspend fun getExternal(rawUrl: String): String {
        val url = rawUrl.toHttpUrl()
        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()
            var lastError: IOException? = null
            repeat(2) { attempt ->
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) return@withContext response.body?.string().orEmpty()
                        throw response.toException()
                    }
                } catch (e: KaggleApiException) {
                    throw e
                } catch (e: IOException) {
                    lastError = e
                    if (attempt == 0) Thread.sleep(600)
                }
            }
            throw lastError ?: IOException("Gagal mengunduh sumber notebook")
        }
    }

    private fun base(path: String): HttpUrl.Builder =
        "https://www.kaggle.com/api/v1/$path".toHttpUrl().newBuilder()

    private suspend fun get(url: HttpUrl, candidate: Credentials? = null): String {
        val stored = candidate ?: credentials.current() ?: throw NotAuthenticatedException()
        val browserCookies = withContext(Dispatchers.Main) {
            CookieManager.getInstance().getCookie("https://www.kaggle.com")
        }
        val auth = stored.authorizationHeader
        val cookieHeader = when (stored) {
            is Credentials.Cookie -> stored.cookieHeader
            else -> browserCookies
        }
        if (auth == null && cookieHeader.isNullOrBlank()) throw NotAuthenticatedException()
        return withContext(Dispatchers.IO) {
            val requestBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Origin", "https://www.kaggle.com")
                .header("Referer", "https://www.kaggle.com/")
                .header("User-Agent", if (stored is Credentials.Cookie) BROWSER_USER_AGENT else USER_AGENT)
                .get()
            auth?.let { requestBuilder.header("Authorization", it) }
            cookieHeader?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("Cookie", it) }
            (stored as? Credentials.Cookie)?.xsrfToken?.takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("X-XSRF-TOKEN", CookieParser.decodeXsrf(it))
            }
            val request = requestBuilder.build()

            var lastError: IOException? = null
            repeat(2) { attempt ->
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) return@withContext response.body?.string().orEmpty()
                        throw response.toException()
                    }
                } catch (e: KaggleApiException) {
                    throw e
                } catch (e: IOException) {
                    lastError = e
                    if (attempt == 0) Thread.sleep(600)
                }
            }
            throw lastError ?: IOException("Permintaan ke Kaggle gagal")
        }
    }

    private fun Response.toException(): KaggleApiException {
        val body = body?.string().orEmpty()
        val message = runCatching {
            val root = json.parseToJsonElement(body)
            when (root) {
                is JsonObject -> (root["message"] ?: root["error"] ?: root["detail"])?.jsonPrimitive?.content
                is kotlinx.serialization.json.JsonPrimitive -> root.content
                else -> null
            }
        }.getOrNull()
        val fallback = when (code) {
            401 -> "Kredensial Kaggle tidak valid atau sudah kedaluwarsa."
            403 -> "Akses ditolak. Notebook mungkin privat."
            404 -> "Notebook tidak ditemukan."
            429 -> "Terlalu banyak permintaan. Coba lagi sebentar."
            else -> "Kaggle membalas HTTP $code."
        }
        return KaggleApiException(code, message?.takeIf { it.isNotBlank() } ?: fallback)
    }

    companion object {
        private const val USER_AGENT = "Rocky-Android/1.0 (Kaggle notebook reader)"
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(75, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
