package org.evsyukov.perigee.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reading size targets a common x-height. Each face keeps its own natural line height.
 */
@RunWith(AndroidJUnit4::class)
class FaceMetricsTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir: File = File(context.cacheDir, "books").apply { mkdirs() }

    @Test
    fun ptSerifScalesFromTheRequestEveryTime() {
        // PT Serif's x-height is half its em. At 63 px the target is 33.264 px, hence a 67 px em.
        val settings = EngineSettings(fontFace = "PT Serif", fontSize = SIZE)
        EngineDocument.open(context, book(), WIDTH, HEIGHT, settings, DENSITY_DPI).use { doc ->
            assertEquals(67, doc.engineFontSize)
            for ((requested, expected) in listOf(40 to 42, 192 to 203, 63 to 67, 63 to 67)) {
                doc.apply(settings.copy(fontSize = requested))
                assertEquals(expected, doc.engineFontSize)
            }
        }
    }

    @Test
    fun facesMatchLetterHeightAndKeepNaturalLineMetrics() {
        val sizes = SHIPPED.associateWith { measure(book(), it) }
        for ((face, ink) in sizes) {
            assertTrue("$face: ${ink.letters}px", kotlin.math.abs(ink.letters - SIZE * 0.528) <= 1.5)
        }
        assertTrue("natural line heights differ", sizes.values.map { it.lines }.distinct().size > 1)
    }

    @Test
    fun theLineSpacingSettingScalesEveryFace() {
        val wider = SHIPPED.associateWith {
            measure(book(), it, lineSpacingPercent = 150).lines.toDouble() / measure(book(), it).lines
        }
        assertTrue("150 % against 120 %: $wider", wider.values.all { it in 1.2..1.3 })
    }

    @Test
    fun compactCapsOnlyNormalLineHeightAndKeepsLetterSize() {
        val plain = book()
        val styled = book("body { line-height: 2; }")
        for (face in SHIPPED) {
            val em = EngineDocument.open(context, plain, WIDTH, HEIGHT, EngineSettings(fontFace = face, fontSize = SIZE), DENSITY_DPI)
                .use { it.engineFontSize }
            val natural = measure(plain, face, lineSpacingPercent = 100)
            val compact = measure(plain, face, lineSpacingPercent = 0)
            assertEquals(face, natural.letters, compact.letters)
            assertEquals(face, minOf(natural.lines, em * 13 / 10), compact.lines)
            assertEquals(face, measure(styled, face, lineSpacingPercent = 100).lines, measure(styled, face, lineSpacingPercent = 0).lines)
        }
    }

    @Test
    fun aBookThatSetsItsLineHeightKeepsIt() {
        val styled = book("body { line-height: 2; }")
        for (face in SHIPPED) {
            val em = EngineDocument.open(context, styled, WIDTH, HEIGHT, EngineSettings(fontFace = face, fontSize = SIZE), DENSITY_DPI)
                .use { it.engineFontSize }
            val pitch = measure(styled, face, lineSpacingPercent = 100).lines
            assertTrue("$face: expected twice $em, got $pitch", kotlin.math.abs(pitch - 2 * em) <= 1)
        }
    }

    @Test
    fun aSizeTheEngineUsedToCutOffIsDrawn() {
        val large = measure(book(), "Roboto", fontSize = 100).letters
        val larger = measure(book(), "Roboto", fontSize = 140).letters
        assertTrue("x-height grows with the setting: $large -> $larger", larger > large * 13 / 10)
    }

    @Test
    fun anotherFaceKeepsThePlaceRead() = EngineDocument.open(
        context, TestBooks.epub(dir), WIDTH, HEIGHT, EngineSettings(fontFace = "Roboto", fontSize = SIZE), DENSITY_DPI,
    ).use { doc ->
        doc.goToPage(doc.pageCount / 2)
        val position = doc.xpointer()

        doc.apply(EngineSettings(fontFace = "Literata", fontSize = SIZE))

        val shown = doc.currentPage
        assertTrue(doc.goToXPointer(position))
        assertEquals("the old position is on the page shown after the change", shown, doc.currentPage)
    }

    private fun book(css: String? = null): File {
        val style = css?.let { """<stylesheet type="text/css">$it</stylesheet>""" }.orEmpty()
        val name = "letters-${css.hashCode()}.fb2"
        return File(dir, name).apply {
            writeText(
                """<?xml version="1.0" encoding="UTF-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">$style
<description><title-info><book-title>x</book-title><lang>en</lang></title-info></description>
<body><section><p>${"xxxxxxxx ".repeat(800)}</p></section></body>
</FictionBook>""",
            )
        }
    }

    /** The height of a line of x and the distance from one line to the next, the commonest of each on the page. */
    private class Ink(val letters: Int, val lines: Int)

    private fun measure(book: File, face: String, fontSize: Int = SIZE, lineSpacingPercent: Int = 120): Ink {
        val settings = EngineSettings(
            fontFace = face,
            fontSize = fontSize,
            lineSpacingPercent = lineSpacingPercent,
            textAlign = TextAlign.Left,
            hyphenation = false,
        )
        val page = EngineDocument.open(context, book, WIDTH, HEIGHT, settings, DENSITY_DPI).use { doc ->
            Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).also(doc::renderPage)
        }
        val pixels = IntArray(WIDTH * HEIGHT).also { page.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
        val inked = (0 until HEIGHT).map { y -> (0 until WIDTH).any { x -> Color.green(pixels[y * WIDTH + x]) < 128 } }
        val starts = (0 until HEIGHT).filter { inked[it] && (it == 0 || !inked[it - 1]) }
        val ends = (0 until HEIGHT).filter { inked[it] && (it == HEIGHT - 1 || !inked[it + 1]) }
        val bands = starts.zip(ends) { start, end -> end - start + 1 }
        return Ink(commonest(bands), commonest(starts.zipWithNext { a, b -> b - a }))
    }

    private fun commonest(values: List<Int>): Int = values.groupingBy { it }.eachCount().maxBy { it.value }.key

    private val SHIPPED: List<String> by lazy {
        val available = runBlocking { Engine.fontFaces(context) }
        listOf("Literata", "PT Serif", "Roboto", "Noto Serif").filter { it in available }
    }

    private companion object {
        // 18 dp on the owner's 560 dpi phone, whose render DPI is 336.
        const val SIZE = 63
        const val DENSITY_DPI = 560
        const val WIDTH = 1080
        const val HEIGHT = 2000
    }
}
