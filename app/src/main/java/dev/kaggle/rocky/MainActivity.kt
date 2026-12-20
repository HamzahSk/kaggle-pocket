package dev.kaggle.rocky

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.kaggle.rocky.ui.RootScreen
import dev.kaggle.rocky.ui.nav.Routes
import dev.kaggle.rocky.ui.theme.RockyTheme
import dev.kaggle.rocky.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val pendingDeepLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingDeepLink.value = parseNotebookRoute(intent?.data)
        setContent {
            val themeMode by Graph.container.settings.theme.collectAsStateWithLifecycle(
                initialValue = ThemeMode.System,
            )
            RockyTheme(themeMode) {
                RootScreen(
                    deepLinks = pendingDeepLink,
                    onDeepLinkConsumed = { pendingDeepLink.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseNotebookRoute(intent.data)?.let { pendingDeepLink.value = it }
    }
}

private fun parseNotebookRoute(uri: Uri?): String? {
    if (uri == null) return null
    val segments = uri.pathSegments
    val codeIndex = segments.indexOf("code")
    if (codeIndex < 0 || segments.size < codeIndex + 3) return null
    val owner = segments[codeIndex + 1]
    val slug = segments[codeIndex + 2]
    if (owner.isBlank() || slug.isBlank()) return null
    return Routes.notebook(owner, slug)
}
