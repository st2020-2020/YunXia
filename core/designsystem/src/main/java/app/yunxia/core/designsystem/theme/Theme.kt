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
    /** Severity accents for risk signals (security checkup), used on icons and short text, never as fills. */
    val riskHigh: Color,
    val riskMedium: Color,
    val riskOk: Color,
    /** The one bright colour: add and upload. [onAccent] is readable on it in both themes. */
    val accent: Color,
    val onAccent: Color,
    /** Raised cards and floating bars above the page. */
    val card: Color,
    /** Soft light in the corner of a page. */
    val glow: Color,
)

private val Mist = Color(0xFFEFF1F5)
private val Night = Color(0xFF14161D)
private val Snow = Color(0xFFF3F5FA)

private fun extended(dark: Boolean): YunxiaColors {
    val tints = if (dark) DarkTints else LightTints
    val ink = if (dark) Snow else Ink
    fun bg(role: TintRole) = tints.role(role).base
    val fg = if (dark) Color.White else Ink
    val warning = tints.role(TintRole.Docs)
    val neutral = if (dark) Color(0xFF2A2F3C) else Color(0xFFE2E5EC)
    return YunxiaColors(
        mutedText = if (dark) Color(0xFFA9B0C0) else Color(0xFF596072), divider = ink.copy(alpha = .09f),
        warningContainer = warning.base, onWarningContainer = fg, warning = fg,
        successContainer = tints.role(TintRole.Backup).base, onSuccessContainer = fg, success = fg,
        archiveContainer = neutral, onArchiveContainer = ink,
        tileFolderBg = bg(TintRole.Family), tileFolderFg = fg,
        tileDocBg = bg(TintRole.Alert), tileDocFg = fg,
        tileTextBg = bg(TintRole.Docs), tileTextFg = fg,
        tileArchiveBg = neutral, tileArchiveFg = ink,
        tileVideoBg = bg(TintRole.Family), tileVideoFg = fg,
        avatars = listOf(TintRole.Family, TintRole.Backup, TintRole.Travel, TintRole.Docs, TintRole.Alert).map(::bg) +
            tints.of("云匣").base,
        avatarOn = fg,
        riskHigh = if (dark) Color(0xFFFF8A80) else Color(0xFFB3261E),
        riskMedium = if (dark) Color(0xFFFFB74D) else Color(0xFF8A5000),
        riskOk = if (dark) Color(0xFF7BD39A) else Color(0xFF23693F),
        accent = Color(0xFFFA7C45), onAccent = Ink,
        card = if (dark) Color(0xFF232733) else Color(0xFFFBFCFE),
        glow = if (dark) oklch(.42f, .060f, 215f) else oklch(.88f, .050f, 215f),
    )
}

internal val LightExtended = extended(dark = false)
internal val DarkExtended = extended(dark = true)

private fun scheme(dark: Boolean): ColorScheme {
    val canvas = if (dark) Night else Mist
    val card = if (dark) DarkExtended.card else LightExtended.card
    val layer = if (dark) Color(0xFF2A2F3C) else Color(0xFFE2E5EC)
    val ink = if (dark) Snow else Ink
    val muted = if (dark) DarkExtended.mutedText else LightExtended.mutedText
    val peach = (if (dark) DarkTints else LightTints).role(TintRole.Travel).base
    val onPeach = if (dark) Color.White else Ink
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = ink, onPrimary = if (dark) Ink else Color.White, primaryContainer = peach, onPrimaryContainer = onPeach,
        secondary = ink, onSecondary = canvas, secondaryContainer = layer, onSecondaryContainer = ink,
        tertiary = ink, onTertiary = canvas, tertiaryContainer = layer, onTertiaryContainer = ink,
        error = if (dark) Color(0xFFFF9A90) else Color(0xFFB3261E), onError = if (dark) Ink else Color.White,
        errorContainer = (if (dark) DarkTints else LightTints).role(TintRole.Alert).base, onErrorContainer = onPeach,
        background = canvas, onBackground = ink, surface = canvas, onSurface = ink,
        surfaceVariant = layer, onSurfaceVariant = muted,
        surfaceDim = layer, surfaceBright = card, surfaceContainerLowest = card,
        surfaceContainerLow = card, surfaceContainer = card,
        surfaceContainerHigh = if (dark) Color(0xFF2A2F3C) else Color(0xFFF7F8FB), surfaceContainerHighest = layer,
        outline = ink.copy(alpha = .45f), outlineVariant = ink.copy(alpha = .10f),
        inverseSurface = ink, inverseOnSurface = canvas, inversePrimary = peach,
        scrim = Color.Black, surfaceTint = Color.Transparent,
    )
}

internal val LightScheme = scheme(false)
internal val DarkScheme = scheme(true)

internal val LocalYunxiaColors = staticCompositionLocalOf { LightExtended }
internal val LocalFolderTints = staticCompositionLocalOf { LightTints }

/** Accessors for Yunxia-specific theme values: `YunxiaTheme.colors`, `YunxiaTheme.mono`. */
object YunxiaTheme {
    /** Extended colours (warning / success / archive / file tiles / muted text). */
    val colors: YunxiaColors
        @Composable @ReadOnlyComposable get() = LocalYunxiaColors.current

    /** Folder colours, by role or by folder name. */
    val tints: FolderTints
        @Composable @ReadOnlyComposable get() = LocalFolderTints.current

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
    // Only the main action follows the wallpaper. Folder tints carry meaning and stay fixed.
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val palette = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        base.copy(primary = palette.primary, onPrimary = palette.onPrimary)
    } else base
    CompositionLocalProvider(
        LocalYunxiaColors provides if (darkTheme) DarkExtended else LightExtended,
        LocalFolderTints provides if (darkTheme) DarkTints else LightTints,
    ) {
        MaterialTheme(colorScheme = scheme, typography = YunxiaTypography, shapes = YunxiaShapes, content = content)
    }
}

/** Convenience for previews: theme following the system dark mode. */
@Composable
internal fun YunxiaPreviewTheme(content: @Composable () -> Unit) =
    YunxiaTheme(darkTheme = isSystemInDarkTheme(), content = content)
