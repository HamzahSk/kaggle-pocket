package dev.kaggle.rocky.util

import android.content.Context
import android.content.Intent
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

fun parseInstant(raw: String?): Instant? {
    if (raw.isNullOrBlank()) return null
    val cleaned = raw.trim()
    return runCatching { Instant.parse(cleaned) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(cleaned).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(cleaned, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSSSSS]")).toInstant(ZoneOffset.UTC) }.getOrNull()
        ?: runCatching { LocalDateTime.parse(cleaned.replace(' ', 'T')).toInstant(ZoneOffset.UTC) }.getOrNull()
}

fun relativeTime(raw: String?): String {
    val instant = parseInstant(raw) ?: return "—"
    val seconds = Duration.between(instant, Instant.now()).seconds
    if (seconds < 60) return "baru saja"
    val minutes = seconds / 60
    if (minutes < 60) return "$minutes menit lalu"
    val hours = minutes / 60
    if (hours < 24) return "$hours jam lalu"
    val days = hours / 24
    if (days < 30) return "$days hari lalu"
    val months = days / 30
    if (months < 12) return "$months bulan lalu"
    return "${days / 365} tahun lalu"
}

fun formatDate(raw: String?): String {
    val instant = parseInstant(raw) ?: return "—"
    return DateTimeFormatter.ofPattern("d MMM yyyy").withZone(ZoneOffset.UTC).format(instant)
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = listOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return if (index == 0) "${value.toLong()} ${units[index]}"
    else String.format(java.util.Locale.US, "%.1f %s", value, units[index])
}

fun formatCount(count: Int): String = when {
    count >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", count / 1_000_000.0)
    count >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", count / 1_000.0)
    else -> count.toString()
}

fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    }
}

fun shareUrl(context: Context, url: String, title: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, "$title\n$url")
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Bagikan notebook"))
    }
}

fun humanLanguage(language: String): String = when (language.lowercase()) {
    "python" -> "Python"
    "r" -> "R"
    "rmarkdown" -> "R Markdown"
    "sqlite" -> "SQLite"
    "julia" -> "Julia"
    else -> language.ifBlank { "—" }
}

fun humanKernelType(type: String): String = when (type.lowercase()) {
    "notebook" -> "Notebook"
    "script" -> "Script"
    else -> type.ifBlank { "—" }
}
