package org.evsyukov.perigee.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The gaps of justified lines, measured on the page as drawn: the widest run of empty columns inside a
 * line. Line by line, the paragraph of [AUSTEN] has a gap of 0.90 em and [RUSSIAN] one before a Latin word
 * the plain Russian dictionary cannot hyphenate; docs/spikes/word-gaps-preview.md has the measurements.
 */
@RunWith(AndroidJUnit4::class)
class JustificationTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir: File = File(context.cacheDir, "books").apply { mkdirs() }

    @Test
    fun aLooseLineIsRepaired() {
        val widest = widestGap(book("en", AUSTEN))
        assertTrue("widest gap $widest px, ceiling $LIMIT px", widest <= LIMIT)
    }

    @Test
    fun aLatinWordInARussianBookIsHyphenated() {
        val widest = widestGap(book("ru", RUSSIAN), firstLine = 1) // the first line has no way out
        assertTrue("widest gap $widest px, ceiling $LIMIT px", widest <= LIMIT)
    }

    @Test
    fun interlineChangesKeepTheSameWordsOnEachLine() {
        val file = book("ru", "Полночь.", "Полночь. Полночь. Полночь.", PROSE, name = "interline")
        val layouts = listOf(NARROW to TextAlign.Justify, NARROW to TextAlign.Left, WIDTH to TextAlign.Justify)
        for ((width, alignment) in layouts) {
            val settings = layout("PT Serif").copy(textAlign = alignment, lineSpacingPercent = 100)
            EngineDocument.open(context, file, width, HEIGHT, settings, RENDER_DPI).use { doc ->
                val before = lines(render(doc, width)).take(10)
                assertTrue("the first prose paragraph is visible", before.size >= 7)
                for (interline in listOf(150, 200, 100)) {
                    doc.apply(settings.copy(lineSpacingPercent = interline))
                    val after = lines(render(doc, width)).take(before.size)
                    val firstChangedLine = before.indices.firstOrNull { before[it] != after.getOrNull(it) }
                    assertEquals("$width px, $alignment, $interline%: changed line", null, firstChangedLine)
                }
            }
        }
    }

    @Test
    fun interlineChangesKeepThePlaceAndMatchAReopenedBook() {
        val name = "leading-${System.nanoTime().toString(36)}"
        val file = book("ru", *Array(140) { "$PROSE ${it + 1}." }, name = name)
        val settings = layout("PT Serif").copy(lineSpacingPercent = 100)
        val taller = settings.copy(lineSpacingPercent = 150)
        val cache = File(context.cacheDir, "crengine")
        assertTrue("book can be cached", file.length() >= 30_000)
        val place = EngineDocument.open(context, file, NARROW, HEIGHT, settings, RENDER_DPI).use { doc ->
            assertTrue(doc.goToPage(doc.pageCount / 2))
            doc.xpointer()
        }
        assertTrue(
            "a 100% layout is available for reopening",
            cache.list().orEmpty().any { it.startsWith("${file.name}.") && it.endsWith(".cr3") },
        )
        val livePage = TestBooks.uncachedCopy(context, file) { copy ->
            // Applying 150% in this copy must not overwrite the original's 100% cache entry.
            EngineDocument.open(context, copy, NARROW, HEIGHT, settings, RENDER_DPI, cacheable = false).use { doc ->
                assertTrue(doc.goToXPointer(place))
                val originalCount = doc.pageCount
                doc.apply(taller)
                assertTrue("larger leading makes more pages", doc.pageCount > originalCount)
                assertEquals("the saved place is on the page shown", doc.pageOf(place), doc.currentPage)
                render(doc, NARROW)
            }
        }
        val reopened = EngineDocument.open(context, file, NARROW, HEIGHT, taller, RENDER_DPI).use { doc ->
            assertTrue(doc.goToXPointer(place))
            render(doc, NARROW)
        }
        assertTrue("reopening matches the live change at the saved place", livePage.sameAs(reopened))
    }

    private fun book(language: String, vararg paragraphs: String, name: String = "gaps-$language"): File =
        File(dir, "$name.fb2").apply {
            writeText(
                """<?xml version="1.0" encoding="UTF-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
<description><title-info><book-title>x</book-title><lang>$language</lang></title-info></description>
<body><section>${paragraphs.joinToString("") { "<p>$it</p>" }}</section></body>
</FictionBook>""",
            )
        }

    /** The widest gap inside the lines of the first page from [firstLine] on, the last line of the text left out. */
    private fun widestGap(book: File, firstLine: Int = 0): Int {
        val page = EngineDocument.open(context, book, WIDTH, HEIGHT, layout("Roboto"), RENDER_DPI).use { doc ->
            render(doc, WIDTH)
        }
        return lines(page).drop(firstLine).dropLast(1).maxOf { columns ->
            columns.zipWithNext { a, b -> b - a - 1 }.max()
        }
    }

    private fun layout(font: String) = EngineSettings(
        fontFace = font,
        fontSize = SIZE,
        marginHorizontal = 0,
        marginTop = 0,
        marginBottom = 0,
        textAlign = TextAlign.Justify,
        hyphenation = true,
    )

    private fun render(doc: EngineDocument, width: Int): Bitmap =
        Bitmap.createBitmap(width, HEIGHT, Bitmap.Config.ARGB_8888).also(doc::renderPage)

    /** The x positions of ink in each band of text, independent of the band's y position. */
    private fun lines(page: Bitmap): List<List<Int>> {
        val width = page.width
        val pixels = IntArray(width * HEIGHT).also { page.getPixels(it, 0, width, 0, 0, width, HEIGHT) }
        fun ink(x: Int, y: Int) = Color.green(pixels[y * width + x]) < 128
        val inked = (0 until HEIGHT).map { y -> (0 until width).any { x -> ink(x, y) } }
        val starts = (0 until HEIGHT).filter { inked[it] && (it == 0 || !inked[it - 1]) }
        val ends = (0 until HEIGHT).filter { inked[it] && (it == HEIGHT - 1 || !inked[it + 1]) }
        return starts.zip(ends).map { (top, bottom) ->
            (0 until width).filter { x -> (top..bottom).any { y -> ink(x, y) } }
        }
    }

    private companion object {
        // The width in ems of the phone the paragraph was measured on, 22 em at 63 px.
        const val SIZE = 63
        const val RENDER_DPI = 560
        const val WIDTH = 1384
        const val HEIGHT = 2800
        const val NARROW = 350

        // 0.75 em of 63 px: a gap past it is what the repair takes away.
        const val LIMIT = 47

        const val AUSTEN = "At length, however, Mrs. Bennet had no more to say; and Lady Lucas, who had been long yawning at the repetition of delights which she saw no likelihood of sharing, was left to the comforts of cold ham and chicken. Elizabeth now began to revive. But not long was the interval of tranquillity; for when supper was over, singing was talked of, and she had the mortification of seeing Mary, after very little entreaty, preparing to oblige the company. By many significant looks and silent entreaties did she endeavour to prevent such a proof of complaisance,--but in vain; Mary would not understand them; such an opportunity of exhibiting was delightful to her, and she began her song. Elizabeth’s eyes were fixed on her, with most painful sensations; and she watched her progress through the several stanzas with an impatience which was very ill rewarded at their close; for Mary, on receiving amongst the thanks of the table the hint of a hope that she might be prevailed on to favour them again, after the pause of half a minute began another. Mary’s powers were by no means fitted for such a display; her voice was weak, and her manner affected. Elizabeth was in agonies. She looked at Jane to see how she bore it; but Jane was very composedly talking to Bingley. She looked at his two sisters, and saw them making signs of derision at each other, and at Darcy, who continued, however, impenetrably grave. She looked at her father to entreat his interference, lest Mary should be singing all night. He took the hint, and, when Mary had finished her second song, said aloud,--"
        const val RUSSIAN = "Необходимый минимум, который нужно прописать (а точнее изменить в файле mcabberrc), это:"
        const val PROSE = "На берегу реки потемнели камни. Ветер качнул фонарь, и на мокрых досках появилось длинное отражение. " +
            "Путешественники остановились посреди набережной, прислушались к дождю и продолжили разговор."
    }
}
