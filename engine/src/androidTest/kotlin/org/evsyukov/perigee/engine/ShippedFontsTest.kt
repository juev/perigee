package org.evsyukov.perigee.engine

import android.content.Context
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The fonts that come with the app, and where a glyph a font lacks is taken from. */
@RunWith(AndroidJUnit4::class)
class ShippedFontsTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir: File = File(context.cacheDir, "books").apply { mkdirs() }

    @Test
    fun onlyLiterataAndPtSerifComeWithTheApp() {
        val bundled = context.assets.list("crengine/fonts").orEmpty().filter { it.endsWith(".ttf") }.sorted()
        assertEquals(BUNDLED_FILES, bundled)
        val faces = runBlocking { Engine.fontFaces(context) }
        assertTrue("offered: $faces", faces.containsAll(BUNDLED_FAMILIES))
    }

    /** A family that did not register would be drawn in the engine's default font, the same for all of them. */
    @Test
    fun eachFontThatComesWithTheAppDrawsRussianTextItsOwnWay() {
        val book = TestBooks.russianFb2(dir)
        val pages = BUNDLED_FAMILIES.associateWith { face ->
            EngineDocument.open(context, book, WIDTH, HEIGHT, EngineSettings(fontFace = face), DENSITY).use { doc ->
                val page = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
                doc.renderPage(page, emptyList())
                ByteBuffer.allocate(page.byteCount).also { page.copyPixelsToBuffer(it) }.array().contentHashCode()
            }
        }
        assertEquals("every family draws the page differently: $pages", BUNDLED_FAMILIES.size, pages.values.toSet().size)
    }

    @Test
    fun glyphAFontLacksIsLookedForInNotoSerifFirst() {
        val fallback = runBlocking { Engine.fallbackFaces(context) }
        val systemSerif = runBlocking { Engine.fontFaces(context) }.contains(Engine.FALLBACK_FACE)
        assertEquals("then the fonts of single scripts: $fallback", if (systemSerif) Engine.FALLBACK_FACE else "Literata", fallback.first())
    }

    private companion object {
        val BUNDLED_FILES = listOf(
            "Literata-Italic-Variable.ttf", "Literata-Variable.ttf", "PTSerif-Bold.ttf", "PTSerif-BoldItalic.ttf",
            "PTSerif-Italic.ttf", "PTSerif-Regular.ttf",
        )
        val BUNDLED_FAMILIES = listOf("Literata", "PT Serif")
        const val WIDTH = 600
        const val HEIGHT = 800
        const val DENSITY = 320
    }
}
