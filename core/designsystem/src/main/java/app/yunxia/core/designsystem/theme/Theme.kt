package app.yunxia.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle

/** Colours that Material 3 has no slot for: warning / success / archive tones, file tiles, muted text. */
data class YunxiaColors(
    val mutedText: Color,
    val divider: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val warning: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val success: Color,
    val archiveContainer: Color,
    val onArchiveContainer: Color,
    val tileFolderBg: Color,
    val tileFolderFg: Color,
    val tileDocBg: Color,
    val tileDocFg: Color,
    val tileTextBg: Color,
    val tileTextFg: Color,
    val tileArchiveBg: Color,
    val tileArchiveFg: Color,
    val tileVideoBg: Color,
    val tileVideoFg: Color,
    /** Six avatar colours (background); text on them is [avatarOn]. */
    val avatars: List<Color>,
    val avatarOn: Color,
    /**
     * Severity accents. The gallery theme is monochrome on purpose; these are the only status hues and
     * are reserved for risk signals (security checkup), used on icons and short text, never as fills.
     */
    val riskHigh: Color,
    val riskMedium: Color,
    val riskOk: Color,
)

private val Paper = Color.White
private val Mist = Color(0xFFF5F5F7)
private val Night = Color(0xFF101011)
private val Graphite = Color(0xFF202022)
private val Blue = Color(0xFF1165BC)

private fun extended(ink: Color, surface: Color, dark: Boolean) = YunxiaColors(
    mutedText = ink.copy(alpha = .55f), divider = ink.copy(alpha = .10f),
    warningContainer = surface, onWarningContainer = ink, warning = ink,
    successContainer = surface, onSuccessContainer = ink, success = ink,
    archiveContainer = surface, onArchiveContainer = ink,
    tileFolderBg = surface, tileFolderFg = ink,
    tileDocBg = surface, tileDocFg = ink,
    tileTextBg = surface, tileTextFg = ink,
    tileArchiveBg = surface, tileArchiveFg = ink,
    tileVideoBg = surface, tileVideoFg = ink,
    avatars = List(6) { surface }, avatarOn = ink,
    riskHigh = if (dark) Color(0xFFFF8A80) else Color(0xFFC4352B),
    riskMedium = if (dark) Color(0xFFFFB74D) else Color(0xFFA35F00),
    riskOk = if (dark) Color(0xFF7BD39A) else Color(0xFF2E7D4F),
)

internal val LightExtended = extended(Color.Black, Mist, dark = false)
internal val DarkExtended = extended(Color.White, Graphite, dark = true)

private fun gallery(dark: Boolean): ColorScheme {
    val canvas = if (dark) Night else Paper
    val layer = if (dark) Graphite else Mist
    val ink = if (dark) Paper else Color.Black
    val accent = if (dark) Color(0xFF78B2FF) else Blue
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accent, onPrimary = canvas, primaryContainer = layer, onPrimaryContainer = ink,
        secondary = ink, onSecondary = canvas, secondaryContainer = layer, onSecondaryContainer = ink,
        tertiary = ink, onTertiary = canvas, tertiaryContainer = layer, onTertiaryContainer = ink,
        error = ink, onError = canvas, errorContainer = layer, onErrorContainer = ink,
        background = canvas, onBackground = ink, surface = canvas, onSurface = ink,
        surfaceVariant = layer, onSurfaceVariant = ink.copy(alpha = .55f),
        surfaceDim = layer, surfaceBright = canvas, surfaceContainerLowest = canvas,
        surfaceContainerLow = layer, surfaceContainer = layer,
        surfaceContainerHigh = layer, surfaceContainerHighest = layer,
        outline = ink.copy(alpha = .42f), outlineVariant = ink.copy(alpha = .10f),
        inverseSurface = ink, inverseOnSurface = canvas, inversePrimary = canvas,
        scrim = Color.Black, surfaceTint = Color.Transparent,
    )
}

internal val LightScheme = gallery(false)
internal val DarkScheme = gallery(true)

internal val LocalYunxiaColors = staticCompositionLocalOf { LightExtended }

/** Accessors for Yunxia-specific theme values: `YunxiaTheme.colors`, `YunxiaTheme.mono`. */
object YunxiaTheme {
    /** Extended colours (warning / success / archive / file tiles / muted text). */
    val colors: YunxiaColors
        @Composable @ReadOnlyComposable get() = LocalYunxiaColors.current

    /** Monospace style for paths, keys and ETags. */
    val mono: TextStyle get() = YunxiaMono
}

/**
 * App theme. [dynamicColor] uses wallpaper colours on Android 12+ (extended colours stay fixed).
 */
@Composable
fun YunxiaTheme(
    darkTheme: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val base = if (darkTheme) DarkScheme else LightScheme
    // Keep the gallery surfaces neutral even when the user opts into wallpaper colour.
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val palette = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        base.copy(primary = palette.primary, onPrimary = palette.onPrimary)
    } else base
    CompositionLocalProvider(LocalYunxiaColors provides if (darkTheme) DarkExtended else LightExtended) {
        MaterialTheme(colorScheme = scheme, typography = YunxiaTypography, shapes = YunxiaShapes, content = content)
    }
}

/** Convenience for previews: theme following the system dark mode. */
@Composable
internal fun YunxiaPreviewTheme(content: @Composable () -> Unit) =
    YunxiaTheme(darkTheme = isSystemInDarkTheme(), content = content)
