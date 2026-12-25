package app.yunxia.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderTintTest {
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + .05f) / (lo + .05f)
    }

    @Test fun textIsReadableOnEveryFolderInBothThemes() {
        for (tints in listOf(LightTints, DarkTints)) {
            val all = TintRole.entries.map(tints::role) + (0..200).map { tints.of("文件夹 $it") }
            for (tint in all.distinct()) {
                assertTrue("name ${contrast(tint.ink, tint.base)}", contrast(tint.ink, tint.base) >= 4.5f)
                assertTrue("detail ${contrast(tint.subInk, tint.base)}", contrast(tint.subInk, tint.base) >= 4.5f)
            }
        }
    }

    @Test fun secondaryTextAndAccentAreReadable() {
        for ((colors, scheme) in listOf(LightExtended to LightScheme, DarkExtended to DarkScheme)) {
            for (page in listOf(scheme.background, colors.card)) {
                assertTrue(contrast(colors.mutedText, page) >= 4.5f)
                assertTrue(contrast(scheme.error, page) >= 4.5f)
            }
            assertTrue(contrast(colors.onAccent, colors.accent) >= 4.5f)
            assertTrue(contrast(scheme.onPrimaryContainer, scheme.primaryContainer) >= 4.5f)
        }
    }

    @Test fun aNameKeepsItsColourAndNamesSpreadOverAllColours() {
        assertEquals(tintIndex("旅行", 8), tintIndex("旅行", 8))
        assertEquals((0 until 8).toSet(), (2000..2060).map { tintIndex("$it", 8) }.toSet())
    }
}
