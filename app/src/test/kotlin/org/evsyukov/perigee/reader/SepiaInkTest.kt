package org.evsyukov.perigee.reader

import org.evsyukov.perigee.data.ColorScheme
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.engine.PageColors
import org.junit.Assert.assertEquals
import org.junit.Test

class SepiaInkTest {
    @Test
    fun openDyslexicUsesItsSepiaInk() {
        val colors = ReaderViewModel.colorsOf(ColorScheme.Sepia, "OpenDyslexic")
        assertEquals(0x3C2A17, colors.text)
        assertEquals(0xF0DEC7, colors.background)
        assertEquals(0x5B4935, ReaderViewModel.colorsOf(ColorScheme.Sepia, "Literata").text)
        assertEquals(0x4B3A26, ReaderViewModel.colorsOf(ColorScheme.Sepia, "PT Serif").text)
    }

    @Test
    fun otherSchemesIgnoreTheFontFace() {
        for (scheme in listOf(ColorScheme.Day, ColorScheme.Night, ColorScheme.Oled, ColorScheme.Paper, ColorScheme.Psl, ColorScheme.WarmNight)) {
            assertEquals(scheme.name, ReaderViewModel.colorsOf(scheme), ReaderViewModel.colorsOf(scheme, "OpenDyslexic"))
        }
    }

    @Test
    fun sepiaFallbackLeavesUnknownAndImportedFacesAsBefore() {
        assertEquals(PageColors.Sepia, ReaderViewModel.colorsOf(ColorScheme.Sepia))
        assertEquals(PageColors.Sepia, ReaderViewModel.colorsOf(ColorScheme.Sepia, ""))
        assertEquals(PageColors.Sepia, ReaderViewModel.colorsOf(ColorScheme.Sepia, "My Imported Font"))
        assertEquals(PageColors.Sepia, ReaderViewModel.colorsOf(ColorScheme.Sepia, "Roboto Custom"))
    }

    @Test
    fun layoutUsesTheFacesSepiaInk() {
        val prefs = ReaderPrefs(colorScheme = ColorScheme.Sepia, fontFace = "OpenDyslexic")
        val settings = ReaderViewModel.laidOut(prefs, Viewport(1080, 2400, 2f, 320, 0)).third
        assertEquals("OpenDyslexic", settings.fontFace)
        assertEquals(0x3C2A17, settings.colors.text)
        assertEquals(0xF0DEC7, settings.colors.background)
    }

    @Test
    fun aMissingFaceFallsBackBeforeChoosingSepiaInk() {
        val available = listOf("Literata", "Roboto", "OpenDyslexic")
        val face = availableFont("Missing Imported Face", available)
        assertEquals("Roboto", face)
        val settings = ReaderViewModel.laidOut(
            ReaderPrefs(colorScheme = ColorScheme.Sepia, fontFace = face),
            Viewport(1080, 2400, 2f, 320, 0),
        ).third
        assertEquals(face, settings.fontFace)
        assertEquals(0x574532, settings.colors.text)
    }
}
