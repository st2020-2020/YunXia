package app.yunxia.core.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Text and main actions in the light theme. Declared here: the scheme in Theme.kt is built from these tints. */
internal val Ink = Color(0xFF1B1E27)

/** Perceptual colour: equal [lightness] and [chroma] look equally light and equally strong at every [hue] (degrees). */
internal fun oklch(lightness: Float, chroma: Float, hue: Float, alpha: Float = 1f): Color {
    val r = hue * PI.toFloat() / 180f
    return Color(lightness, chroma * cos(r), chroma * sin(r), 1f, ColorSpaces.Oklab)
        .convert(ColorSpaces.Srgb).copy(alpha = alpha)
}

/** The colours of one frosted folder. All tints of a theme share a lightness and chroma band. */
@Immutable
data class FolderTint(
    /** Frosted front. */
    val base: Color,
    /** Back board, top and bottom of its gradient. */
    val back: Color,
    val backDeep: Color,
    val shadow: Color,
    /** Page behind an opened folder. */
    val wash: Color,
    /** Text on the front. */
    val ink: Color,
    val subInk: Color,
    /** Strength of the light on the front's top edge, 0..1. */
    val rim: Float,
    /** Soft light at the top of its page when there is no photo to take it from. */
    val glow: Color = base,
)

/** Tints with a fixed meaning. Folders get theirs from the name, see [FolderTints.of]. */
enum class TintRole { Travel, Family, Docs, Backup, Alert, Vault }

@Immutable
class FolderTints internal constructor(private val dark: Boolean) {
    private class Hue(val degrees: Float, val lightness: Float, val chroma: Float)

    private val hues = listOf(
        Hue(56f, .865f, .088f), Hue(274f, .835f, .070f), Hue(200f, .865f, .062f), Hue(92f, .905f, .088f),
        Hue(12f, .860f, .075f), Hue(150f, .880f, .070f), Hue(240f, .855f, .066f), Hue(320f, .855f, .062f),
    ).map(::tint)

    /** Smoked, almost black: the encrypted vault. */
    val vault = FolderTint(
        base = oklch(if (dark) .30f else .36f, .045f, 268f),
        back = oklch(if (dark) .25f else .27f, .040f, 268f),
        backDeep = oklch(if (dark) .20f else .20f, .035f, 268f),
        shadow = if (dark) Color.Black else oklch(.16f, .030f, 268f),
        wash = if (dark) oklch(.205f, .018f, 268f) else oklch(.945f, .012f, 268f),
        ink = Color.White, subInk = Color(0xFFE3E6EF), rim = .28f,
        // Smoke would look like dirt on a light page.
        glow = if (dark) oklch(.38f, .060f, 274f) else oklch(.82f, .060f, 274f),
    )

    fun role(role: TintRole): FolderTint = when (role) {
        TintRole.Travel -> hues[0]
        TintRole.Family -> hues[1]
        TintRole.Backup -> hues[2]
        TintRole.Docs -> hues[3]
        TintRole.Alert -> hues[4]
        TintRole.Vault -> vault
    }

    /** The same name always gets the same colour, on every device and in every sort order. */
    fun of(name: String): FolderTint = hues[tintIndex(name, hues.size)]

    private fun tint(h: Hue): FolderTint = if (dark) FolderTint(
        base = oklch(.47f, .064f, h.degrees),
        back = oklch(.38f, .066f, h.degrees), backDeep = oklch(.29f, .058f, h.degrees),
        shadow = Color.Black, wash = oklch(.205f, .018f, h.degrees),
        ink = Color.White, subInk = Color(0xFFD9DEE9), rim = .34f,
    ) else FolderTint(
        base = oklch(h.lightness, h.chroma, h.degrees),
        back = oklch(h.lightness - .13f, h.chroma * 1.12f, h.degrees),
        backDeep = oklch(h.lightness - .22f, h.chroma * 1.10f, h.degrees),
        shadow = oklch(h.lightness - .35f, h.chroma * .90f, h.degrees),
        wash = oklch(.968f, h.chroma * .16f, h.degrees),
        ink = Ink, subInk = Color(0xFF333845), rim = .75f,
    )
}

/** FNV-1a: String.hashCode clusters short, similar folder names such as 2024, 2025 and 2026. */
internal fun tintIndex(name: String, count: Int): Int {
    var h = 0x811C9DC5.toInt()
    for (c in name) {
        h = (h xor c.code) * 0x01000193
    }
    h = h xor (h ushr 15)
    return Math.floorMod(h, count)
}

internal val LightTints = FolderTints(dark = false)
internal val DarkTints = FolderTints(dark = true)

/** Resolved tint for a [role] in the current theme. */
val TintRole.tint: FolderTint
    @Composable @ReadOnlyComposable get() = YunxiaTheme.tints.role(this)
