package dev.kaggle.rocky.data

import android.webkit.CookieManager
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * Endpoints (all require authentication):
 *  - GET /api/v1/kernels/list   -> browse / search notebooks
 *  - GET /api/v1/kernels/pull   -> notebook source (ipynb JSON) + metadata
 *  - GET /api/v1/kernels/files  -> output file names
 *  - GET /api/v1/kernels/output -> signed download URLs for output files + run log
 *  - GET /api/v1/kernels/status -> last run status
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

    suspend fun listKernels(
        query: String? = null,
        sortBy: String = "hotness",
        page: Int = 1,
        pageSize: Int = 20,
        user: String? = null,
        language: String? = null,
        group: String? = null,
    ): KernelListResponse {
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

    suspend fun pullKernel(owner: String, slug: String, version: Int? = null): KernelPullResponse {
        val url = base("kernels/pull")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .apply { version?.let { addQueryParameter("versionLabel", "V$it") } }
            .build()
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
        return KernelPullResponse(metadata = meta, blob = blob)
    }

    suspend fun listFiles(owner: String, slug: String, pageSize: Int = 100): KernelFilesResponse {
        val url = base("kernels/files")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .addQueryParameter("pageSize", pageSize.toString())
            .build()
        return KaggleResponses.parseKernelFiles(get(url))
    }

    suspend fun listOutput(owner: String, slug: String, pageSize: Int = 200): KernelOutputResponse {
        val url = base("kernels/output")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .addQueryParameter("pageSize", pageSize.toString())
            .build()
        return KaggleResponses.parseKernelOutput(get(url))
    }

    suspend fun status(owner: String, slug: String): KernelStatusResponse {
        val url = base("kernels/status")
            .addQueryParameter("userName", owner)
            .addQueryParameter("kernelSlug", slug)
            .build()
        return KaggleResponses.parseKernelStatus(get(url))
    }

    /** Cheapest call that validates stored credentials. */
    suspend fun verifyCredentials(): String =
        verifyCredentials(credentials.current() ?: throw NotAuthenticatedException())

    suspend fun verifyCredentials(candidate: Credentials): String {
        val url = base("kernels/list")
            .addQueryParameter("page", "1")
            .addQueryParameter("pageSize", "1")
            .build()
        return try {
            val body = get(url, candidate = candidate)
            runCatching {
                KaggleResponses.parseKernelList(body).kernels.firstOrNull()?.ref.orEmpty()
            }.getOrDefault("")
        } catch (e: KaggleApiException) {
            // Browser session cookies may be rejected by /api/v1/kernels/list even when the
            // Kaggle web session is valid; fall back to the authenticated web endpoint verified
            // by our Chromium check (200 when signed in, 401 when expired/invalid).
            if (candidate is Credentials.Cookie && e.isAuthError) {
                verifyWebCookieSession(candidate)
                ""
            } else {
                throw e
            }
        }
    }

    private suspend fun verifyWebCookieSession(cookie: Credentials.Cookie) {
        val url = "https://www.kaggle.com/api/i/users.UsersService/GetCurrentUserTheme".toHttpUrl()
        val xsrf = CookieParser.decodeXsrf(cookie.xsrfToken)
        withContext(Dispatchers.IO) {
            val body = "{}".toRequestBody("application/json".toMediaType())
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
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) throw response.toException()
            }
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

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(75, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
