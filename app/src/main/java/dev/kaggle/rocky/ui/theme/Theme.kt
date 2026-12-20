package dev.kaggle.rocky.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Kaggle-ish blue on a deep navy background. */
private val DarkColors = darkColorScheme(
    primary = Color(0xFF20BEFF),
    onPrimary = Color(0xFF00243A),
    primaryContainer = Color(0xFF123A52),
    onPrimaryContainer = Color(0xFFB9E6FF),
    secondary = Color(0xFF8FD7F5),
    onSecondary = Color(0xFF04293A),
    secondaryContainer = Color(0xFF1B2E40),
    onSecondaryContainer = Color(0xFFD3ECF9),
    tertiary = Color(0xFFFFC46B),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE7EEF8),
    surface = Color(0xFF111A2B),
    onSurface = Color(0xFFE7EEF8),
    surfaceVariant = Color(0xFF1A2638),
    onSurfaceVariant = Color(0xFFA9B8CC),
    surfaceContainer = Color(0xFF162133),
    outline = Color(0xFF3B4B62),
    outlineVariant = Color(0xFF263448),
    error = Color(0xFFFF8F8A),
    onError = Color(0xFF3A0A08),
    errorContainer = Color(0xFF4A1B1A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF00689D),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCDE9FF),
    onPrimaryContainer = Color(0xFF001E2F),
    secondary = Color(0xFF4C6172),
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF111823),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111823),
    surfaceVariant = Color(0xFFE7EDF4),
    onSurfaceVariant = Color(0xFF47535F),
    outline = Color(0xFF7C8996),
    outlineVariant = Color(0xFFD3DCE5),
    error = Color(0xFFB3261E),
)

val RockyTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 25.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
    ),
)

@Composable
fun RockyTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = RockyTypography,
        content = content,
    )
}
