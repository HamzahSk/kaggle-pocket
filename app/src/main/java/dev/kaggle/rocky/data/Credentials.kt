package dev.kaggle.rocky.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.net.URLDecoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Normalizes a pasted Kaggle Cookie header into a safe OkHttp header value and
 * extracts a URL-decoded XSRF token for `X-XSRF-TOKEN`.
 */
object CookieParser {
    private val prefixRegex = Regex("(?i)^cookie:\\s*")
    private val controlRegex = Regex("[\\r\\n\\t]+")

    fun parse(raw: String): Credentials.Cookie? {
        val lines = raw.split(Regex("\\r?\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null

        // If pasted directly from DevTools HTTP/2 headers (multiple `cookie:` lines or
        // other header lines such as `:method:` / `user-agent:`), extract ONLY lines
        // beginning with `cookie:` so non-cookie headers like `sec-ch-ua` are ignored.
        val cookieLines = lines.filter { prefixRegex.containsMatchIn(it) }
        val nonCookieHeaderLines = lines.count { line ->
            !prefixRegex.containsMatchIn(line) &&
                (line.startsWith(':') || Regex("^[A-Za-z][A-Za-z0-9-]*:\\s").containsMatchIn(line))
        }
        val sourceChunks = if (cookieLines.size > 1 || (cookieLines.isNotEmpty() && nonCookieHeaderLines > 0)) {
            cookieLines.map { it.replace(prefixRegex, "").trim() }
        } else {
            listOf(raw.trim().replace(prefixRegex, "").replace(controlRegex, "; "))
        }

        val map = LinkedHashMap<String, String>()
        for (chunk in sourceChunks) {
            for (part in chunk.split(';')) {
                val item = part.trim()
                val eq = item.indexOf('=')
                if (eq <= 0 || eq >= item.length - 1) continue
                val name = item.substring(0, eq).trim()
                val value = item.substring(eq + 1).trim()
                if (name.isBlank() || value.isBlank() || name.contains(' ') || name.contains(':')) continue
                map[name] = value
            }
        }

        if (map.isEmpty() || !map.containsKey("__Host-KAGGLEID")) return null

        val header = map.entries.joinToString("; ") { (k, v) -> "$k=$v" }
        val decodedXsrf = decodeXsrf(map["XSRF-TOKEN"].orEmpty())
        return Credentials.Cookie(cookieHeader = header, xsrfToken = decodedXsrf)
    }

    fun decodeXsrf(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !trimmed.contains('%')) return trimmed
        return runCatching { URLDecoder.decode(trimmed, Charsets.UTF_8.name()) }
            .getOrDefault(trimmed)
    }
}

/**
 * Kaggle session cookies are the primary sign-in method. API-token and legacy
 * username/key credentials remain readable for existing installations.
 */
sealed interface Credentials {
    data class Token(val token: String) : Credentials
    data class Basic(val username: String, val key: String) : Credentials
    data class Cookie(val cookieHeader: String, val xsrfToken: String) : Credentials

    val authorizationHeader: String?
        get() = when (this) {
            is Token -> "Bearer $token"
            is Basic -> "Basic " + Base64.encodeToString(
                "$username:$key".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP
            )
            is Cookie -> null
        }

    val accountLabel: String
        get() = when (this) {
            is Token -> "API token"
            is Basic -> username
            is Cookie -> "Kaggle session"
        }
}

private val Context.credentialDataStore by preferencesDataStore("rocky.credentials")

class CredentialStore(private val context: Context) {

    private object Keys {
        val mode = stringPreferencesKey("mode")
        val token = stringPreferencesKey("token")
        val username = stringPreferencesKey("username")
        val key = stringPreferencesKey("key")
        val cookie = stringPreferencesKey("cookie")
        val xsrf = stringPreferencesKey("xsrf")
    }

    val flow: Flow<Credentials?> = context.credentialDataStore.data.map { prefs ->
        when (prefs[Keys.mode]) {
            "token" -> prefs[Keys.token]?.let { SecretCrypto.decrypt(it) }?.let(Credentials::Token)
            "basic" -> {
                val user = prefs[Keys.username]?.let { SecretCrypto.decrypt(it) }
                val key = prefs[Keys.key]?.let { SecretCrypto.decrypt(it) }
                if (user != null && key != null) Credentials.Basic(user, key) else null
            }
            "cookie" -> {
                val cookie = prefs[Keys.cookie]?.let { SecretCrypto.decrypt(it) }
                val xsrf = prefs[Keys.xsrf]?.let { SecretCrypto.decrypt(it) }.orEmpty()
                cookie?.let { Credentials.Cookie(it, xsrf) }
            }
            else -> null
        }
    }

    suspend fun current(): Credentials? = flow.first()

    suspend fun save(credentials: Credentials) {
        context.credentialDataStore.edit { prefs ->
            when (credentials) {
                is Credentials.Token -> {
                    prefs[Keys.mode] = "token"
                    prefs[Keys.token] = SecretCrypto.encrypt(credentials.token)
                    prefs.remove(Keys.username)
                    prefs.remove(Keys.key)
                    prefs.remove(Keys.cookie)
                    prefs.remove(Keys.xsrf)
                }
                is Credentials.Basic -> {
                    prefs[Keys.mode] = "basic"
                    prefs[Keys.username] = SecretCrypto.encrypt(credentials.username)
                    prefs[Keys.key] = SecretCrypto.encrypt(credentials.key)
                    prefs.remove(Keys.token)
                    prefs.remove(Keys.cookie)
                    prefs.remove(Keys.xsrf)
                }
                is Credentials.Cookie -> {
                    prefs[Keys.mode] = "cookie"
                    prefs[Keys.cookie] = SecretCrypto.encrypt(credentials.cookieHeader)
                    prefs[Keys.xsrf] = SecretCrypto.encrypt(credentials.xsrfToken)
                    prefs.remove(Keys.token)
                    prefs.remove(Keys.username)
                    prefs.remove(Keys.key)
                }
            }
        }
    }

    suspend fun clear() {
        context.credentialDataStore.edit { it.clear() }
    }
}

/**
 * Small AES/GCM helper backed by the Android Keystore. Keeps the Kaggle token out of
 * plain-text preference files without pulling in an extra dependency.
 */
private object SecretCrypto {

    private const val KEY_ALIAS = "rocky.credentials.key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun secretKey(): SecretKey {
        val store = keyStore()
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun encrypt(plainText: String): String = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        Base64.encodeToString(payload, Base64.NO_WRAP)
    }.getOrElse {
        // Keystore unavailable (some emulators / broken ROMs): fall back to plain storage
        // rather than locking the user out.
        "plain:" + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String? = runCatching {
        if (encoded.startsWith("plain:")) {
            String(Base64.decode(encoded.removePrefix("plain:"), Base64.NO_WRAP), Charsets.UTF_8)
        } else {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            val iv = payload.copyOfRange(0, IV_BYTES)
            val body = payload.copyOfRange(IV_BYTES, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }
    }.getOrNull()
}
