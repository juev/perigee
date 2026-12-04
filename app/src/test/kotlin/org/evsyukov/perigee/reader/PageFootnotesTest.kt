package org.evsyukov.perigee.reader

import org.evsyukov.perigee.data.ReaderPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFootnotesTest {
    @Test
    fun thePlacementChoiceReflowsTheReaderInBothOrientations() {
        val portrait = Viewport(1080, 2400, 2f, 320, 0)
        val landscape = Viewport(2400, 1080, 2f, 320, 0)
        val defaults = ReaderPrefs()
        assertTrue(defaults.pageFootnotes)
        for (viewport in listOf(portrait, landscape)) {
            val (width, height, on) = ReaderViewModel.laidOut(defaults, viewport)
            assertTrue(on.footnotes)
            assertFalse(on.fullSizeFootnotes)
            assertEquals(Triple(width, height, on.copy(footnotes = false)),
                ReaderViewModel.laidOut(defaults.copy(pageFootnotes = false), viewport))
        }
    }
}