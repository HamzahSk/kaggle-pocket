package dev.kaggle.rocky.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.kaggle.rocky.Graph
import dev.kaggle.rocky.data.CookieParser
import dev.kaggle.rocky.data.Credentials
import dev.kaggle.rocky.data.KaggleApiException
import dev.kaggle.rocky.util.openUrl
import dev.kaggle.rocky.util.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class AuthMode { Cookie, Token, Basic }

@Composable
fun AuthScreen() {
    val context = LocalContext.current
    val container = Graph.container
    val scope = rememberCoroutineScope()

    var mode by rememberSaveable { mutableStateOf(AuthMode.Cookie) }
    var cookieText by rememberSaveable { mutableStateOf("") }
    var token by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var tokenVisible by rememberSaveable { mutableStateOf(false) }
    var keyVisible by rememberSaveable { mutableStateOf(false) }
    var cookieVisible by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (loading) return
        val credentials = when (mode) {
            AuthMode.Cookie -> {
                CookieParser.parse(cookieText) ?: run {
                    error = "Tempel cookie Kaggle lengkap (format name=value; ...). Cookie __Host-KAGGLEID wajib ada."
                    return
                }
            }
            AuthMode.Token -> {
                if (token.isBlank()) {
                    error = "Tempel API token Kaggle dulu ya."
                    return
                }
                Credentials.Token(token.trim())
            }

            AuthMode.Basic -> {
                if (username.isBlank() || key.isBlank()) {
                    error = "Username dan API key harus diisi."
                    return
                }
                Credentials.Basic(username.trim(), key.trim())
            }
        }
        loading = true
        error = null
        scope.launch {
            try {
                // Validasi dulu, baru simpan; RootScreen otomatis pindah ke beranda
                // begitu aliran kredensial mengeluarkan nilai.
                container.api.verifyCredentials(credentials)
                container.credentials.save(credentials)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = when {
                    e is KaggleApiException && e.isAuthError && mode == AuthMode.Cookie ->
                        "Kaggle menolak cookie ini (HTTP ${e.statusCode}). Pastikan header lengkap tanpa spasi/baris terpotong dan sesi masih aktif."
                    e is KaggleApiException && e.isAuthError ->
                        "Kaggle menolak kredensial ini (HTTP ${e.statusCode}). Pastikan token/API key masih aktif."
                    else -> e.userMessage()
                }
                loading = false
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
            .imePadding()
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Rocky",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Kaggle notebook, enak dibaca di HP",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Masuk dengan sesi Kaggle", style = MaterialTheme.typography.titleLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        AuthMode.Cookie to "Cookie",
                        AuthMode.Token to "API Token",
                        AuthMode.Basic to "Legacy",
                    ).forEach { (item, label) ->
                        FilterChip(
                            selected = mode == item,
                            onClick = { mode = item; error = null },
                            label = { Text(label, maxLines = 1) },
                        )
                    }
                }
                Text(
                    text = when (mode) {
                        AuthMode.Cookie -> "Cookie dipakai oleh permintaan native, lalu isi notebook dirender di Rocky—halaman Kaggle tidak dibuka di WebView."
                        AuthMode.Token -> "Gunakan Personal API Token (KGAT_…) untuk akses penuh ke API resmi /api/v1."
                        AuthMode.Basic -> "Gunakan username dan legacy API key dari kaggle.json."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (mode == AuthMode.Cookie) {
                    OutlinedTextField(
                        value = cookieText,
                        onValueChange = { cookieText = it; error = null },
                        label = { Text("Cookie header Kaggle") },
                        placeholder = { Text("__Host-KAGGLEID=…; XSRF-TOKEN=…") },
                        minLines = 3,
                        maxLines = 8,
                        visualTransformation = if (cookieVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { cookieVisible = !cookieVisible }) {
                                Icon(
                                    imageVector = if (cookieVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = if (cookieVisible) "Sembunyikan cookie" else "Tampilkan cookie",
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (cookieVisible) KeyboardType.Ascii else KeyboardType.Password,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Cookie sesi setara password. Jangan tempel di chat atau bagikan; sesi yang pernah dibagikan sebaiknya dicabut/logout.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (mode == AuthMode.Token) {
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it; error = null },
                        label = { Text("Personal API Token") },
                        placeholder = { Text("KGAT_…") },
                        singleLine = true,
                        visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { tokenVisible = !tokenVisible }) {
                                Icon(
                                    imageVector = if (tokenVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = if (tokenVisible) "Sembunyikan token" else "Tampilkan token",
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Ambil token di kaggle.com → Settings → API → Create New Token.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { openUrl(context, "https://www.kaggle.com/settings/api") },
                    )
                } else {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it; error = null },
                        label = { Text("Username Kaggle") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it; error = null },
                        label = { Text("API Key") },
                        placeholder = { Text("dari kaggle.json") },
                        singleLine = true,
                        visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { keyVisible = !keyVisible }) {
                                Icon(
                                    imageVector = if (keyVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = if (keyVisible) "Sembunyikan key" else "Tampilkan key",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "API key klasik ada di file kaggle.json (Create Legacy API Key).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (error != null) {
                    Text(
                        text = error.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Button(
                    onClick = { submit() },
                    enabled = !loading,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Menghubungkan…")
                    } else {
                        Text("Hubungkan ke Kaggle", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = "Kredensial disimpan terenkripsi di perangkat (Android Keystore) dan hanya dikirim ke www.kaggle.com. Rocky bukan aplikasi resmi Kaggle.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}
