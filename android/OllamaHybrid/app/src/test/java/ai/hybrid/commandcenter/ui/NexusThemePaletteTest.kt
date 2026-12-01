package ai.hybrid.commandcenter.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class NexusThemePaletteTest {

    @Test
    fun pearlIsARealLightPaletteWithReadableDarkText() {
        val palette = NexusTheme.PEARL.palette
        assertTrue(NexusTheme.PEARL.isLight)
        assertTrue(luminance(palette.void) > 0.85)
        assertTrue(luminance(palette.night) > 0.95)
        assertTrue(luminance(palette.text) < 0.05)
        assertTrue(luminance(palette.primary) < 0.30)
    }

    @Test
    fun existingSignatureCosmosAndAnimePalettesRemainDark() {
        listOf(NexusTheme.NEON_CITY, NexusTheme.COSMOS, NexusTheme.ANIME).forEach { theme ->
            assertFalse(theme.isLight)
            assertTrue(luminance(theme.palette.void) < 0.02)
        }
    }

    private fun luminance(color: androidx.compose.ui.graphics.Color): Double {
        fun channel(value: Float): Double {
            val v = value.toDouble()
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) +
            0.7152 * channel(color.green) +
            0.0722 * channel(color.blue)
    }
}
