package dev.kaggle.rocky.ui.editor

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Message
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.kaggle.rocky.Graph
import dev.kaggle.rocky.data.Credentials
import dev.kaggle.rocky.util.openUrl
import kotlinx.coroutines.launch

/**
 * Embeds the real Kaggle JupyterLab v4 editor (`kaggle.com/code/<owner>/<slug>/edit`) in a WebView.
 *
 * That page hosts Kaggle's live JupyterLab iframe (`kkb-production.jupyter-proxy.kaggle.net`)
 * with interactive cloud sessions, starting/stopping CPU/GPU/TPU runtimes, running cells,
 * terminal/console, Save Version, and file uploads/downloads. Cookies from `Credentials.Cookie`
 * are synced into `CookieManager` before loading so cookie-authenticated users open straight
 * into their live editor without re-logging in.
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotebookEditorScreen(
    owner: String,
    slug: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val pageUrl = remember(owner, slug) { "https://www.kaggle.com/code/$owner/$slug/edit" }
    var storedCookieHeader by remember { mutableStateOf("") }
    var desktopMode by remember { mutableStateOf(false) }

    val pendingFileCallback = remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val fileChooser = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = pendingFileCallback.value
        pendingFileCallback.value = null
        callback?.onReceiveValue(
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        )
    }

    val webView = remember(context) { WebView(context) }
    val mobileUserAgent = remember(webView) {
        webView.settings.userAgentString.orEmpty()
            .replace("; wv)", ")")
            .replace(" Version/4.0", "")
    }
    var progress by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var canGoBack by remember { mutableStateOf(false) }

    DisposableEffect(webView, lifecycleOwner) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            // Default WebView UA carries the "; wv" / "Version/4.0" markers that some
            // login providers (e.g. Google) reject. Present as regular Chrome Mobile.
            if (mobileUserAgent.isNotBlank()) {
                userAgentString = mobileUserAgent
            }
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                loading = true
                progress = 0
                canGoBack = view?.canGoBack() == true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                loading = false
                progress = 100
                canGoBack = view?.canGoBack() == true
                CookieManager.getInstance().flush()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                canGoBack = view?.canGoBack() == true
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") return false
                return runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                }.getOrDefault(true)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress = newProgress
                loading = newProgress < 100
            }

            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                pendingFileCallback.value?.onReceiveValue(null)
                pendingFileCallback.value = filePathCallback
                val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                return try {
                    fileChooser.launch(Intent.createChooser(intent, "Pilih file"))
                    true
                } catch (_: Exception) {
                    pendingFileCallback.value = null
                    filePathCallback?.onReceiveValue(null)
                    false
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?,
            ): Boolean {
                val message = resultMsg ?: return false
                val transport = message.obj as? WebView.WebViewTransport ?: return false
                val popup = WebView(context)
                popup.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        v: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val target = request?.url?.toString()
                        if (!target.isNullOrBlank()) view?.loadUrl(target)
                        v?.post { v.destroy() }
                        return true
                    }
                }
                transport.webView = popup
                message.sendToTarget()
                return true
            }
        }

        webView.setDownloadListener { downloadUrl, userAgent, contentDisposition, mimeType, _ ->
            if (downloadUrl.startsWith("blob:", ignoreCase = true) ||
                downloadUrl.startsWith("data:", ignoreCase = true)
            ) {
                scope.launch {
                    snackbarHostState.showSnackbar(
                        "Unduhan ini belum didukung di editor. Coba tab Output di pembaca notebook."
                    )
                }
                return@setDownloadListener
            }
            val manager = context.getSystemService(DownloadManager::class.java)
            val started = manager != null && runCatching {
                val fileName = URLUtil.guessFileName(downloadUrl, contentDisposition, mimeType)
                val request = DownloadManager.Request(Uri.parse(downloadUrl))
                    .setTitle(fileName)
                    .setDescription("Unduhan dari Kaggle")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Rocky/$fileName")
                if (!userAgent.isNullOrBlank()) {
                    request.addRequestHeader("User-Agent", userAgent)
                }
                CookieManager.getInstance().getCookie(downloadUrl)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { request.addRequestHeader("Cookie", it) }
                if (!mimeType.isNullOrBlank()) request.setMimeType(mimeType)
                manager.enqueue(request)
                true
            }.getOrDefault(false)
            if (started) {
                scope.launch { snackbarHostState.showSnackbar("Mengunduh ke Downloads/Rocky") }
            } else {
                openUrl(context, downloadUrl)
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> webView.onResume()
                Lifecycle.Event.ON_PAUSE -> {
                    webView.onPause()
                    CookieManager.getInstance().flush()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            webView.onResume()
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            pendingFileCallback.value?.onReceiveValue(null)
            pendingFileCallback.value = null
            webView.stopLoading()
            webView.onPause()
            CookieManager.getInstance().flush()
            webView.destroy()
        }
    }

    BackHandler(enabled = canGoBack) { webView.goBack() }

    LaunchedEffect(pageUrl) {
        val cookieHeader = (Graph.container.credentials.current() as? Credentials.Cookie)
            ?.cookieHeader
            .orEmpty()
        storedCookieHeader = cookieHeader
        if (cookieHeader.isNotBlank()) {
            syncKaggleCookiesToWebView(cookieHeader)
        }
        if (webView.url == null) {
            webView.loadUrl(pageUrl)
        }
        snackbarHostState.showSnackbar(
            if (cookieHeader.isNotBlank()) {
                "Editor Jupyter Kaggle siap — tekan Run / Session untuk memulai komputasi."
            } else {
                "Login ke Kaggle di halaman ini untuk start session & run code."
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "$owner/$slug",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                loading -> "Memuat editor Jupyter Kaggle…"
                                desktopMode -> "Editor Jupyter Kaggle (Desktop)"
                                else -> "Editor Jupyter Kaggle"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Kembali",
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val nextDesktop = !desktopMode
                            desktopMode = nextDesktop
                            webView.settings.userAgentString = if (nextDesktop) {
                                DESKTOP_USER_AGENT
                            } else {
                                mobileUserAgent.ifBlank { null }
                            }
                            webView.reload()
                        }
                    ) {
                        Icon(
                            imageVector = if (desktopMode) {
                                Icons.Outlined.PhoneAndroid
                            } else {
                                Icons.Outlined.DesktopWindows
                            },
                            contentDescription = if (desktopMode) "Mode mobile" else "Mode desktop",
                        )
                    }
                    IconButton(onClick = { webView.reload() }) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Muat ulang",
                        )
                    }
                    IconButton(onClick = { openUrl(context, webView.url ?: pageUrl) }) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInBrowser,
                            contentDescription = "Buka di browser",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            AndroidView(
                factory = { webView },
                modifier = Modifier.fillMaxSize(),
            )
            if (loading) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0, 100) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                )
            }
        }
    }
}

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

/**
 * Copies the stored cookie-header pairs into Android's WebView CookieManager so the
 * embedded Kaggle JupyterLab v4 editor opens directly inside the authenticated session.
 */
fun syncKaggleCookiesToWebView(cookieHeader: String) {
    val manager = CookieManager.getInstance()
    cookieHeader.split(';').forEach { part ->
        val trimmed = part.trim()
        val eq = trimmed.indexOf('=')
        if (eq <= 0) return@forEach
        val name = trimmed.substring(0, eq).trim()
        val value = trimmed.substring(eq + 1).trim()
        if (name.isBlank()) return@forEach
        if (name.startsWith("__Host-")) {
            // RFC 6265bis: __Host- cookies must be host-only (no Domain attribute), Secure, Path=/
            manager.setCookie("https://www.kaggle.com", "$name=$value; Path=/; Secure; SameSite=Lax")
        } else {
            manager.setCookie("https://www.kaggle.com", "$name=$value; Domain=.kaggle.com; Path=/; Secure")
        }
    }
    manager.flush()
}

/** Clears the Kaggle web login stored by the embedded editor (used when logging out). */
fun clearKaggleWebSession() {
    CookieManager.getInstance().apply {
        removeAllCookies(null)
        flush()
    }
    WebStorage.getInstance().deleteAllData()
}
