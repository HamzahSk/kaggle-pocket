package dev.kaggle.rocky.data

import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

enum class KernelConnectionState {
    Stopped,
    Starting,
    Connecting,
    Idle,
    Busy,
    Stopping,
    Error,
}

enum class ConsoleEntryKind { System, Input, Stdout, Stderr, Result, Error }

data class ConsoleEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: String = Instant.now().toString().substringAfter('T').take(8),
    val kind: ConsoleEntryKind,
    val text: String,
)

sealed interface JupyterExecutionEvent {
    val parentMsgId: String?

    data class Status(
        val executionState: String,
        override val parentMsgId: String?,
    ) : JupyterExecutionEvent

    data class ExecuteInput(
        val executionCount: Int,
        override val parentMsgId: String?,
    ) : JupyterExecutionEvent

    data class Stream(
        val name: String,
        val text: String,
        override val parentMsgId: String?,
    ) : JupyterExecutionEvent

    data class DisplayData(
        val plainText: String?,
        val html: String?,
        val imageBase64Png: String?,
        val isResult: Boolean,
        override val parentMsgId: String?,
    ) : JupyterExecutionEvent

    data class Error(
        val ename: String,
        val evalue: String,
        val traceback: List<String>,
        override val parentMsgId: String?,
    ) : JupyterExecutionEvent

    data class ExecuteReply(
        val status: String,
        val executionCount: Int?,
        override val parentMsgId: String?,
    ) : JupyterExecutionEvent
}

/**
 * Pure Kotlin parser/builder for the standard Jupyter Server REST + WebSocket v5.3 protocol.
 */
object JupyterMessageParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun buildExecuteRequest(
        code: String,
        clientSessionId: String,
        msgId: String = UUID.randomUUID().toString(),
        username: String = "rocky",
    ): String {
        val obj = buildJsonObject {
            put(
                "header",
                buildJsonObject {
                    put("msg_id", msgId)
                    put("username", username)
                    put("session", clientSessionId)
                    put("date", Instant.now().toString())
                    put("msg_type", "execute_request")
                    put("version", "5.3")
                },
            )
            put("parent_header", buildJsonObject {})
            put("metadata", buildJsonObject {})
            put(
                "content",
                buildJsonObject {
                    put("code", code)
                    put("silent", false)
                    put("store_history", true)
                    put("user_expressions", buildJsonObject {})
                    put("allow_stdin", false)
                    put("stop_on_error", false)
                },
            )
            put("buffers", JsonArray(emptyList()))
            put("channel", "shell")
        }
        return obj.toString()
    }

    fun buildChannelsWsUrl(proxyBaseUrl: String, kernelId: String, clientSessionId: String): String {
        val normalized = proxyBaseUrl.trim().trimEnd('/')
        val wsBase = when {
            normalized.startsWith("https://", ignoreCase = true) ->
                "wss://" + normalized.removePrefix("https://")
            normalized.startsWith("http://", ignoreCase = true) ->
                "ws://" + normalized.removePrefix("http://")
            else -> normalized
        }
        return "$wsBase/api/kernels/$kernelId/channels?session_id=$clientSessionId"
    }

    /**
     * Rejects Kaggle's static JupyterLab shell URL (`/static/assets/jupyterlab-v4/...`)
     * and the bare root proxy host (`https://kkb-production.jupyter-proxy.kaggle.net`),
     * both of which return HTTP 404 on `/api/kernels`.
     */
    fun isLiveProxyUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https" && parsed.scheme != "http") return false
        val path = parsed.encodedPath
        if (path.contains("/static/", ignoreCase = true)) return false
        if (path.contains("jupyterlab-index", ignoreCase = true)) return false
        if (path.contains("/api/events/subscribe", ignoreCase = true)) return false
        val cleanBasePath = path
            .substringBefore("/api/")
            .trim('/')
        return cleanBasePath.isNotBlank()
    }

    fun parseEvent(rawJson: String): JupyterExecutionEvent? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val header = root["header"] as? JsonObject ?: return null
        val parent = root["parent_header"] as? JsonObject
        val content = root["content"] as? JsonObject ?: return null
        val msgType = (header["msg_type"] as? JsonPrimitive)?.content.orEmpty()
        val parentMsgId = (parent?.get("msg_id") as? JsonPrimitive)?.content

        return when (msgType) {
            "status" -> JupyterExecutionEvent.Status(
                executionState = (content["execution_state"] as? JsonPrimitive)?.content.orEmpty(),
                parentMsgId = parentMsgId,
            )

            "execute_input" -> JupyterExecutionEvent.ExecuteInput(
                executionCount = (content["execution_count"] as? JsonPrimitive)?.intOrNull ?: 0,
                parentMsgId = parentMsgId,
            )

            "stream" -> JupyterExecutionEvent.Stream(
                name = (content["name"] as? JsonPrimitive)?.content ?: "stdout",
                text = (content["text"] as? JsonPrimitive)?.content.orEmpty(),
                parentMsgId = parentMsgId,
            )

            "execute_result", "display_data" -> {
                val data = content["data"] as? JsonObject
                val plain = data?.strOrNull("text/plain")
                val html = data?.strOrNull("text/html")
                val png = data?.strOrNull("image/png")
                if (plain == null && html == null && png == null) null
                else JupyterExecutionEvent.DisplayData(
                    plainText = plain,
                    html = html,
                    imageBase64Png = png,
                    isResult = msgType == "execute_result",
                    parentMsgId = parentMsgId,
                )
            }

            "error" -> {
                val ename = (content["ename"] as? JsonPrimitive)?.content ?: "Error"
                val evalue = (content["evalue"] as? JsonPrimitive)?.content.orEmpty()
                val tb = (content["traceback"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content }
                    .orEmpty()
                JupyterExecutionEvent.Error(ename, evalue, tb, parentMsgId)
            }

            "execute_reply" -> JupyterExecutionEvent.ExecuteReply(
                status = (content["status"] as? JsonPrimitive)?.content ?: "ok",
                executionCount = (content["execution_count"] as? JsonPrimitive)?.intOrNull,
                parentMsgId = parentMsgId,
            )

            else -> null
        }
    }

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.content
}

/**
 * Direct OkHttp REST + WebSocket client for Kaggle's live Jupyter Server proxy
 * (`https://kkb-production.jupyter-proxy.kaggle.net`).
 */
class JupyterClient(
    private val httpClient: OkHttpClient,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val clientSessionId = UUID.randomUUID().toString()
    private val handlers = ConcurrentHashMap<String, (JupyterExecutionEvent) -> Unit>()

    private val _connectionState = MutableStateFlow(KernelConnectionState.Stopped)
    val connectionState: StateFlow<KernelConnectionState> = _connectionState.asStateFlow()

    @Volatile
    private var proxyBaseUrl: String? = null

    @Volatile
    private var authCookie: String? = null

    @Volatile
    private var kernelId: String? = null

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var globalListener: ((JupyterExecutionEvent) -> Unit)? = null

    val currentKernelId: String? get() = kernelId
    val isConnected: Boolean get() = webSocket != null && kernelId != null

    fun setGlobalEventListener(listener: ((JupyterExecutionEvent) -> Unit)?) {
        globalListener = listener
    }

    suspend fun connect(
        rawProxyUrl: String,
        cookieHeader: String?,
        kernelName: String = "python3",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!JupyterMessageParser.isLiveProxyUrl(rawProxyUrl)) {
                throw IOException("Sesi kernel Kaggle belum aktif (menunggu URL proxy sesi, bukan URL statis).")
            }
            val base = normalizeProxyBase(rawProxyUrl)
            proxyBaseUrl = base
            authCookie = cookieHeader
            _connectionState.value = KernelConnectionState.Connecting

            val existingId = listFirstKernelId(base, cookieHeader)
            val resolvedId = existingId ?: createKernel(base, cookieHeader, kernelName)
            kernelId = resolvedId

            val wsUrl = JupyterMessageParser.buildChannelsWsUrl(base, resolvedId, clientSessionId)
            val reqBuilder = Request.Builder()
                .url(wsUrl)
                .header("Origin", "https://www.kaggle.com")
            if (!cookieHeader.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookieHeader)
            }

            webSocket?.close(1000, "reconnect")
            webSocket = httpClient.newWebSocket(
                reqBuilder.build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        _connectionState.value = KernelConnectionState.Idle
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val ev = JupyterMessageParser.parseEvent(text) ?: return
                        if (ev is JupyterExecutionEvent.Status) {
                            _connectionState.value = when (ev.executionState) {
                                "busy" -> KernelConnectionState.Busy
                                "idle" -> KernelConnectionState.Idle
                                else -> _connectionState.value
                            }
                        }
                        globalListener?.invoke(ev)
                        val pid = ev.parentMsgId
                        if (pid != null) {
                            handlers[pid]?.invoke(ev)
                            if (ev is JupyterExecutionEvent.ExecuteReply) {
                                handlers.remove(pid)
                            }
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (this@JupyterClient.webSocket === webSocket) {
                            this@JupyterClient.webSocket = null
                            _connectionState.value = KernelConnectionState.Stopped
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (this@JupyterClient.webSocket === webSocket) {
                            this@JupyterClient.webSocket = null
                            _connectionState.value = KernelConnectionState.Error
                        }
                    }
                },
            )
            resolvedId
        }.onFailure {
            _connectionState.value = KernelConnectionState.Error
        }
    }

    fun execute(code: String, onEvent: (JupyterExecutionEvent) -> Unit): String? {
        val ws = webSocket ?: return null
        val msgId = UUID.randomUUID().toString()
        handlers[msgId] = onEvent
        val payload = JupyterMessageParser.buildExecuteRequest(code, clientSessionId, msgId)
        val sent = ws.send(payload)
        if (!sent) {
            handlers.remove(msgId)
            return null
        }
        return msgId
    }

    suspend fun interrupt(): Result<Unit> = withContext(Dispatchers.IO) {
        val base = proxyBaseUrl ?: return@withContext Result.failure(IOException("Kernel belum terhubung"))
        val kid = kernelId ?: return@withContext Result.failure(IOException("Kernel ID belum tersedia"))
        postAction("$base/api/kernels/$kid/interrupt")
    }

    suspend fun restart(): Result<Unit> = withContext(Dispatchers.IO) {
        val base = proxyBaseUrl ?: return@withContext Result.failure(IOException("Kernel belum terhubung"))
        val kid = kernelId ?: return@withContext Result.failure(IOException("Kernel ID belum tersedia"))
        postAction("$base/api/kernels/$kid/restart")
    }

    fun disconnect() {
        handlers.clear()
        webSocket?.close(1000, "user_stop")
        webSocket = null
        kernelId = null
        proxyBaseUrl = null
        _connectionState.value = KernelConnectionState.Stopped
    }

    private fun postAction(url: String): Result<Unit> = runCatching {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Origin", "https://www.kaggle.com")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
        authCookie?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("Cookie", it) }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Jupyter membalas HTTP ${resp.code}")
        }
    }

    private fun listFirstKernelId(base: String, cookieHeader: String?): String? {
        val reqBuilder = Request.Builder()
            .url("$base/api/kernels")
            .header("Accept", "application/json")
            .header("Origin", "https://www.kaggle.com")
            .get()
        if (!cookieHeader.isNullOrBlank()) reqBuilder.header("Cookie", cookieHeader)
        return runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val arr = json.parseToJsonElement(body).jsonArray
                (arr.firstOrNull()?.jsonObject?.get("id") as? JsonPrimitive)?.content
            }
        }.getOrNull()
    }

    private fun createKernel(base: String, cookieHeader: String?, kernelName: String): String {
        val payload = buildJsonObject { put("name", kernelName) }.toString()
        val reqBuilder = Request.Builder()
            .url("$base/api/kernels")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.kaggle.com")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
        if (!cookieHeader.isNullOrBlank()) reqBuilder.header("Cookie", cookieHeader)
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Gagal membuat kernel Jupyter (HTTP ${resp.code})")
            val body = resp.body?.string().orEmpty()
            val obj = json.parseToJsonElement(body).jsonObject
            return (obj["id"] as? JsonPrimitive)?.content
                ?: throw IOException("Respons Jupyter tidak berisi kernel ID")
        }
    }

    private fun normalizeProxyBase(rawUrl: String): String {
        val parsed = rawUrl.trim().toHttpUrlOrNull()
            ?: throw IOException("URL proxy Jupyter tidak valid")
        val scheme = parsed.scheme
        val host = parsed.host
        val portPart = if ((scheme == "https" && parsed.port == 443) || (scheme == "http" && parsed.port == 80)) {
            ""
        } else {
            ":${parsed.port}"
        }
        val path = parsed.encodedPath
            .substringBefore("/static/")
            .substringBefore("/api/")
            .trimEnd('/')
        return "$scheme://$host$portPart$path"
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}
