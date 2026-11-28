package dev.droidhub.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.droidhub.app.ui.ThemeSeeds
import dev.droidhub.app.ui.parseHexColor
import dev.droidhub.app.ui.schemeFromSeed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeColorTest {
    private fun contrast(a: Color, b: Color): Float {
        val l1 = a.luminance() + 0.05f
        val l2 = b.luminance() + 0.05f
        return maxOf(l1, l2) / minOf(l1, l2)
    }

    @Test
    fun `colour codes are read only when they are one`() {
        assertEquals(0x1E88E5, parseHexColor("#1E88E5"))
        assertEquals(0xABCDEF, parseHexColor("abcdef"))
        assertNull(parseHexColor("#12345"))
        assertNull(parseHexColor("#GGGGGG"))
        assertNull(parseHexColor(null))
        assertNull(parseHexColor("system"))
    }

    @Test
    fun `every offered colour, even a very light one, keeps text readable on it in both modes`() {
        val seeds = ThemeSeeds.map { it.second } + listOf(0xFFFF00, 0x000000, 0xFFFFFF)
        for (seed in seeds) for (dark in listOf(false, true)) {
            val s = schemeFromSeed(seed, dark)
            val where = "seed=%06X dark=$dark".format(seed)
            assertTrue(contrast(s.primary, s.onPrimary) >= 4.5f, "primary $where")
            assertTrue(contrast(s.surface, s.onSurface) >= 7f, "surface $where")
            assertTrue(contrast(s.primaryContainer, s.onPrimaryContainer) >= 4.5f, "container $where")
            assertTrue((s.surface.luminance() < 0.2f) == dark, "dark mode is dark: $where")
        }
    }
}
