package com.docworkspace.app

import androidx.compose.ui.graphics.Color
import com.docworkspace.app.ui.DarkPalette
import com.docworkspace.app.ui.DocPalette
import com.docworkspace.app.ui.LightPalette
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    private fun linear(channel: Float): Float =
        if (channel <= 0.04045f) channel / 12.92f else Math.pow(((channel + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()

    private fun luminance(color: Color): Float =
        0.2126f * linear(color.red) + 0.7152f * linear(color.green) + 0.0722f * linear(color.blue)

    private fun contrast(a: Color, b: Color): Float {
        val light = maxOf(luminance(a), luminance(b))
        val dark = minOf(luminance(a), luminance(b))
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun assertReadable(palette: DocPalette) {
        listOf(palette.background, palette.elevated, palette.subtle).forEach { surface ->
            assertTrue("foreground on $surface", contrast(palette.foreground, surface) >= 4.5f)
            assertTrue("muted on $surface", contrast(palette.muted, surface) >= 4.5f)
            assertTrue("faint on $surface", contrast(palette.faint, surface) >= 4.5f)
        }
        assertTrue(contrast(palette.onInk, palette.ink) >= 4.5f)
        assertTrue(contrast(palette.onAccent, palette.accent) >= 4.5f)
        assertTrue(contrast(palette.danger, palette.dangerSoft) >= 4.5f)
        assertTrue(contrast(palette.warning, palette.warningSoft) >= 4.5f)
        assertTrue(contrast(palette.success, palette.successSoft) >= 4.5f)
        assertTrue(contrast(palette.info, palette.infoSoft) >= 4.5f)
    }

    @Test
    fun lightPaletteTextAndSemanticColorsMeetWcagAa() {
        assertReadable(LightPalette)
    }

    @Test
    fun darkPaletteTextAndSemanticColorsMeetWcagAa() {
        assertReadable(DarkPalette)
    }
}
