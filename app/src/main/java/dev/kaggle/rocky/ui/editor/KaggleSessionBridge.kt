package dev.kaggle.rocky.ui.editor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/**
 * Headless off-screen session bridge (`0dp x 0dp`, `View.INVISIBLE`).
 *
 * Kaggle's `CreateKernelSession` RPC enforces a browser-generated Google reCAPTCHA v3
 * token (`recaptchaV3Token`). This invisible bridge runs purely in the background with
 * zero visible WebView UI so the user interacts exclusively with native Jetpack Compose
 * cells, buttons, and console. It detects the live `jupyterProxyUrl` and forwards it to
 * `JupyterClient` (direct OkHttp REST + WebSocket execution).
 */
@SuppressLint("SetJavaScriptEnabled")
class KaggleSessionBridge(
    context: Context,
    private val owner: String,
    private val slug: String,
    private val onLog: (String) -> Unit,
    private val onSessionStatus: (String) -> Unit,
    private val onSessionId: (Long) -> Unit,
    private val onProxyUrl: (String) -> Unit,
    private val onReady: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var destroyed = false
    private val pageUrl = "https://www.kaggle.com/code/$owner/$slug/edit"

    val view: WebView = WebView(context).apply {
        visibility = View.INVISIBLE
        isFocusable = false
        isClickable = false
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            val defaultUa = userAgentString.orEmpty()
            if (defaultUa.isNotBlank()) {
                userAgentString = defaultUa
                    .replace("; wv)", ")")
                    .replace(" Version/4.0", "")
            }
        }
        addJavascriptInterface(BridgeJsInterface(), "RockyBridge")
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!destroyed && view != null) {
                    view.evaluateJavascript(OBSERVER_JS, null)
                }
            }
        }
    }

    fun startLoading(cookieHeader: String) {
        if (destroyed) return
        mainHandler.post {
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(view, true)
            }
            if (cookieHeader.isNotBlank()) {
                syncCookiesToCookieManager(cookieHeader)
            }
            onLog("Menyiapkan bridge sesi Kaggle di background…")
            view.loadUrl(pageUrl)
        }
    }

    fun triggerStartSession() {
        evalJs(START_SESSION_JS)
    }

    fun triggerStopSession() {
        evalJs(STOP_SESSION_JS)
    }

    fun triggerRestartSession() {
        evalJs(RESTART_SESSION_JS)
    }

    fun triggerInterrupt() {
        evalJs(INTERRUPT_JS)
    }

    fun destroy() {
        destroyed = true
        mainHandler.post {
            runCatching {
                view.stopLoading()
                view.removeJavascriptInterface("RockyBridge")
                view.destroy()
            }
        }
    }

    private fun evalJs(script: String) {
        if (destroyed) return
        mainHandler.post {
            if (!destroyed) {
                view.evaluateJavascript(script, null)
            }
        }
    }

    private inner class BridgeJsInterface {
        @JavascriptInterface
        fun onEvent(payloadJson: String) {
            mainHandler.post {
                if (destroyed) return@post
                runCatching {
                    val obj = JSONObject(payloadJson)
                    when (obj.optString("type")) {
                        "ready" -> onReady()
                        "log" -> onLog(obj.optString("message"))
                        "status" -> {
                            val status = obj.optString("status")
                            if (status.isNotBlank()) onSessionStatus(status)
                        }
                        "sessionId" -> {
                            val sid = obj.optLong("sessionId", 0L)
                            if (sid > 0L) onSessionId(sid)
                        }
                        "proxyUrl" -> {
                            val url = obj.optString("url")
                            if (url.startsWith("https://")) onProxyUrl(url)
                        }
                    }
                }
            }
        }
    }

    companion object {
        fun syncCookiesToCookieManager(cookieHeader: String) {
            val manager = CookieManager.getInstance()
            cookieHeader.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq <= 0) return@forEach
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isBlank()) return@forEach
                if (name.startsWith("__Host-")) {
                    manager.setCookie("https://www.kaggle.com", "$name=$value; Path=/; Secure; SameSite=Lax")
                } else {
                    manager.setCookie("https://www.kaggle.com", "$name=$value; Domain=.kaggle.com; Path=/; Secure")
                }
            }
            manager.flush()
        }

        private val OBSERVER_JS = """
            (function() {
              if (window.__rockyBridgeInstalled) return;
              window.__rockyBridgeInstalled = true;
              let lastProxyUrl = '';
              const emit = (obj) => {
                try { window.RockyBridge.onEvent(JSON.stringify(obj)); } catch (e) {}
              };
              const isLiveProxy = (url) => {
                if (typeof url !== 'string' || !url.startsWith('https://')) return false;
                try {
                  const u = new URL(url);
                  if (!u.hostname.includes('jupyter-proxy')) return false;
                  const p = u.pathname || '/';
                  if (p.includes('/static/') || p.includes('jupyterlab-index') || p.includes('/api/events/subscribe')) return false;
                  const base = p.split('/api/')[0].replace(/^\/+|\/+$/g, '');
                  return base.length > 0;
                } catch (e) {
                  return false;
                }
              };
              const emitProxyIfNew = (url) => {
                if (!isLiveProxy(url)) return;
                if (url === lastProxyUrl) return;
                lastProxyUrl = url;
                emit({type: 'proxyUrl', url});
              };
              const checkObj = (data) => {
                if (!data || typeof data !== 'object') return;
                if (data.sessionId) emit({type: 'sessionId', sessionId: Number(data.sessionId)});
                if (data.id && data.acceleratorChanged !== undefined) emit({type: 'sessionId', sessionId: Number(data.id)});
                if (data.sessionStatus) emit({type: 'status', status: String(data.sessionStatus)});
                if (data.status && typeof data.status === 'string') emit({type: 'status', status: data.status});
                const proxy = data.jupyterProxyUrl || data.proxyUrl || data.sessionUrl;
                if (typeof proxy === 'string') emitProxyIfNew(proxy);
              };
              const origFetch = window.fetch;
              window.fetch = async function(...args) {
                const url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                if (isLiveProxy(url) && url.includes('/api/')) {
                  emitProxyIfNew(url.split('/api/')[0]);
                }
                const resp = await origFetch.apply(this, args);
                if (/CreateKernelSession|GetOrCreateKernelSession|CancelKernelSession|ListKernelSessions/i.test(url)) {
                  resp.clone().json().then(checkObj).catch(() => {});
                }
                return resp;
              };
              window.addEventListener('message', (ev) => {
                try {
                  const d = ev && ev.data;
                  if (!d || typeof d !== 'object') return;
                  const candidate = (d.params && d.params.proxyUrl) || d.proxyUrl || d.jupyterProxyUrl;
                  if (typeof candidate === 'string') emitProxyIfNew(candidate);
                } catch (e) {}
              });
              emit({type: 'ready'});
              emit({type: 'log', message: 'Bridge sesi siap (menunggu sesi VM Kaggle aktif).'});
            })();
        """.trimIndent()

        private val START_SESSION_JS = """
            (function() {
              const emit = (obj) => { try { window.RockyBridge.onEvent(JSON.stringify(obj)); } catch (e) {} };
              const norm = (el) => (el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().toLowerCase();
              const candidates = Array.from(document.querySelectorAll('button, [role="button"]'));
              const target = candidates.find(b => /start session|turn on|run all|power on/.test(norm(b)));
              if (target) {
                target.click();
                emit({type: 'log', message: 'Sinyal Start Session dikirim ke Kaggle.'});
              } else {
                emit({type: 'log', message: 'Menunggu tombol Start Session dari Kaggle…'});
              }
            })();
        """.trimIndent()

        private val STOP_SESSION_JS = """
            (function() {
              const emit = (obj) => { try { window.RockyBridge.onEvent(JSON.stringify(obj)); } catch (e) {} };
              const norm = (el) => (el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().toLowerCase();
              const target = Array.from(document.querySelectorAll('button, [role="button"]')).find(b => /stop session|power off/.test(norm(b)));
              if (target) {
                target.click();
                emit({type: 'log', message: 'Sinyal Stop Session dikirim.'});
              }
            })();
        """.trimIndent()

        private val RESTART_SESSION_JS = """
            (function() {
              const emit = (obj) => { try { window.RockyBridge.onEvent(JSON.stringify(obj)); } catch (e) {} };
              const norm = (el) => (el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().toLowerCase();
              const target = Array.from(document.querySelectorAll('button, [role="button"]')).find(b => /restart/.test(norm(b)));
              if (target) {
                target.click();
                emit({type: 'log', message: 'Sinyal Restart Kernel dikirim.'});
              }
            })();
        """.trimIndent()

        private val INTERRUPT_JS = """
            (function() {
              const emit = (obj) => { try { window.RockyBridge.onEvent(JSON.stringify(obj)); } catch (e) {} };
              const norm = (el) => (el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().toLowerCase();
              const target = Array.from(document.querySelectorAll('button, [role="button"]')).find(b => /interrupt|stop/.test(norm(b)));
              if (target) {
                target.click();
                emit({type: 'log', message: 'Sinyal Interrupt dikirim.'});
              }
            })();
        """.trimIndent()
    }
}
