package app.payloadhub.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.payloadhub.Graph

/** The console itself: white shell, ink-black core, and a light bar that tells its state. */
object Hue {
    val Ink = Color(0xFF0B0D12)
    val Blue = Color(0xFF3E7BFF)
    val Amber = Color(0xFFF2A33A)
    val Red = Color(0xFFE5484D)
}

private val Dark = darkColorScheme(
    primary = Color(0xFF7EA6FF), onPrimary = Color(0xFF06122E), primaryContainer = Color(0xFF1B2A4D), onPrimaryContainer = Color(0xFFD9E4FF),
    secondaryContainer = Color(0xFF1F2430), onSecondaryContainer = Color(0xFFE7E9EF), secondary = Color(0xFFB9C0CF), onSecondary = Hue.Ink,
    background = Hue.Ink, onBackground = Color(0xFFECEEF3), surface = Hue.Ink, onSurface = Color(0xFFECEEF3), onSurfaceVariant = Color(0xFF9BA3B4),
    surfaceContainerLowest = Color(0xFF07090D), surfaceContainerLow = Color(0xFF12151C), surfaceContainer = Color(0xFF161A22), surfaceContainerHigh = Color(0xFF1C212B), surfaceContainerHighest = Color(0xFF252B37),
    outline = Color(0xFF4A5264), outlineVariant = Color(0xFF262C38), error = Color(0xFFFF8A8D), onError = Color(0xFF3B0507), errorContainer = Color(0xFF4A1417), onErrorContainer = Color(0xFFFFDADB),
)
private val Light = lightColorScheme(
    primary = Color(0xFF1F57DB), onPrimary = Color.White, primaryContainer = Color(0xFFDCE6FF), onPrimaryContainer = Color(0xFF0A2566),
    secondaryContainer = Color(0xFFE3E6EC), onSecondaryContainer = Hue.Ink, secondary = Color(0xFF4A5264), onSecondary = Color.White,
    background = Color(0xFFF1F2F5), onBackground = Hue.Ink, surface = Color(0xFFF1F2F5), onSurface = Hue.Ink, onSurfaceVariant = Color(0xFF596174),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFAFBFC), surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFE9EBF0), surfaceContainerHighest = Color(0xFFDFE2E9),
    outline = Color(0xFF8B93A4), outlineVariant = Color(0xFFD9DDE5), error = Color(0xFFC0262C), onError = Color.White, errorContainer = Color(0xFFFFE1E2), onErrorContainer = Color(0xFF5C0D10),
)

private val base = Typography()
private val Type = Typography(
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.3).sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.2).sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(letterSpacing = 0.sp), bodyMedium = base.bodyMedium.copy(letterSpacing = 0.sp), bodySmall = base.bodySmall.copy(letterSpacing = 0.sp),
)

private fun strong(c: ColorScheme, dark: Boolean): ColorScheme {
    val ink = if (dark) Color.White else Color.Black
    val paper = if (dark) Color.Black else Color.White
    return c.copy(
        background = paper, surface = paper, onBackground = ink, onSurface = ink, onSurfaceVariant = if (dark) Color(0xFFE0E4EC) else Color(0xFF232833), outline = ink, outlineVariant = if (dark) Color(0xFF9BA3B4) else Color(0xFF4A5264),
        surfaceContainerLow = paper, surfaceContainer = if (dark) Color(0xFF1C212B) else Color(0xFFEDEFF4), surfaceContainerHigh = if (dark) Color(0xFF252B37) else Color(0xFFDFE2E9),
        primary = if (dark) Color(0xFFB5CBFF) else Color(0xFF0A3099), error = if (dark) Color(0xFFFFB3B5) else Color(0xFF8C0A10),
    )
}

private val Bold = Type.run {
    fun b(t: TextStyle, w: FontWeight = FontWeight.SemiBold) = t.copy(fontWeight = w)
    copy(headlineSmall = b(headlineSmall, FontWeight.ExtraBold), titleLarge = b(titleLarge, FontWeight.ExtraBold), titleMedium = b(titleMedium, FontWeight.ExtraBold), bodyLarge = b(bodyLarge), bodyMedium = b(bodyMedium), bodySmall = b(bodySmall), labelLarge = b(labelLarge, FontWeight.Bold), labelMedium = b(labelMedium, FontWeight.Bold), labelSmall = b(labelSmall, FontWeight.Bold))
}

/** Addresses, paths and what payloads print. */
val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)

@Composable
fun HubTheme(content: @Composable () -> Unit) {
    val s by Graph.prefs.state.collectAsStateWithLifecycle()
    val dark = isSystemInDarkTheme()
    val base = if (dark) Dark else Light
    CompositionLocalProvider(LocalSettings provides s) { MaterialTheme(
    colorScheme = if (s.contrast) strong(base, dark) else base, typography = if (s.bold) Bold else Type,
    shapes = Shapes(extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(18.dp), extraLarge = RoundedCornerShape(24.dp)),
    content = content,
) }
}
