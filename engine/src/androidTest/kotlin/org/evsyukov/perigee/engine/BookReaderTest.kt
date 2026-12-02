package org.evsyukov.perigee.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookReaderTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir: File = File(context.cacheDir, "books").apply { mkdirs() }

    private suspend fun open(
        settings: EngineSettings = EngineSettings(),
        width: Int = WIDTH,
        height: Int = HEIGHT,
        xpointer: String? = null,
    ) = BookReader.open(context, TestBooks.epub(dir), width, height, settings, xpointer, DENSITY)

    private fun reading(block: suspend (BookReader) -> Unit) = runBlocking(Dispatchers.Default) {
        val reader = open()
        try {
            block(reader)
        } finally {
            reader.close()
        }
    }

    @Test
    fun positionsSortInDocumentOrderWithoutMovingTheBook() = reading { reader ->
        val place = reader.goToPage(4).xpointer
        val sorted = reader.read { document ->
            val early = checkNotNull(document.xpointerOfPage(2))
            val late = checkNotNull(document.xpointerOfPage(7))
            document.positionOrder(listOf(late, "/no-such-section", early, early, place))
        }
        assertArrayEquals(intArrayOf(2, 3, 4, 0), sorted)
        assertEquals(place, reader.current().xpointer)
    }

    @Test
    fun copyLaidOutForTheOtherOrientationIsShownAtOnceAndKeptForTheWayBack() = reading { reader ->
        val start = reader.goToPage(5)
        val place = reader.position
        val tall = Layout(EngineSettings(), WIDTH, HEIGHT)
        val wide = Layout(EngineSettings(twoPages = true), HEIGHT, WIDTH)
        assertFalse(reader.hasSpare(wide))

        reader.prepareSpare(wide)
        assertTrue(reader.hasSpare(wide))
        val turned = reader.apply(wide.settings, wide.width, wide.height)

        assertEquals(HEIGHT, turned.bitmap.width)
        assertEquals(WIDTH, turned.bitmap.height)
        assertEquals("turning the screen does not move the place", place, reader.position)
        val pageOfPlace = checkNotNull(reader.read { it.pageOf(place) })
        assertEquals("the left page of the two the place falls on", pageOfPlace - pageOfPlace % 2, turned.index)
        assertFalse("the copy is the one shown now", reader.hasSpare(wide))
        assertTrue("and the one shown before waits for the way back", reader.hasSpare(tall))

        val back = reader.apply(tall.settings, tall.width, tall.height)
        assertEquals(start.index, back.index)
        assertEquals(WIDTH, back.bitmap.width)
        assertTrue(reader.hasSpare(wide))
    }

    @Test
    fun copyLaidOutWithSettingsSinceChangedIsNotShown() = reading { reader ->
        val wide = Layout(EngineSettings(twoPages = true), HEIGHT, WIDTH)
        reader.prepareSpare(wide)
        val bigger = wide.settings.copy(fontSize = wide.settings.fontSize + 8)

        reader.apply(bigger, wide.width, wide.height)

        assertTrue("the copy is still laid out as it was", reader.hasSpare(wide))
        // Laid out again for what is asked now, the copy is used once more.
        reader.prepareSpare(Layout(EngineSettings(), WIDTH, HEIGHT))
        assertTrue(reader.hasSpare(Layout(EngineSettings(), WIDTH, HEIGHT)))
    }

    @Test
    fun badlyMadeBookWithParagraphsNeverClosedOpens() = runBlocking(Dispatchers.Default) {
        // Each paragraph ends up inside the one before it: hundreds of levels,
        // which the engine walks by recursion. This took the app down.
        val body = (1..360).joinToString("\n") { "<p>Paragraph $it was opened and never closed, like the rest of them." }
        val file = File(dir, "nested.fb2").apply {
            writeText(
                """<?xml version="1.0" encoding="UTF-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
<description><title-info><book-title>Nested</book-title><lang>en</lang></title-info></description>
<body><section><title><p>One</p></title>$body</section></body>
</FictionBook>""",
            )
        }
        val reader = BookReader.open(context, file, WIDTH, HEIGHT, densityDpi = DENSITY)
        try {
            assertTrue(reader.current().pageCount > 1)
            assertEquals(1, reader.turn(1).index)
        } finally {
            reader.close()
        }
    }

    @Test
    fun turningMovesOneScreenAndStopsAtTheEndsOfTheBook() = reading { reader ->
        val first = reader.current()
        assertEquals(0, first.index)
        assertEquals("no page before the first", 0, reader.turn(-1).index)
        assertEquals(1, reader.turn(1).index)
        assertEquals(4, reader.turn(3).index)

        val last = reader.goToPage(first.pageCount - 1)
        assertEquals(first.pageCount - 1, last.index)
        assertEquals("no page after the last", last.index, reader.turn(1).index)
        assertTrue("progress grows through the book", last.progress > first.progress)
    }

    @Test
    fun pageHasTheSizeAskedFor() = reading { reader ->
        val page = reader.current()
        assertEquals(WIDTH, page.bitmap.width)
        assertEquals(HEIGHT, page.bitmap.height)
    }

    @Test
    fun pagesNextToTheOneShownAreDrawnAhead() = reading { reader ->
        reader.goToPage(5)
        // Drawing ahead is queued behind the call that asked for the page.
        assertEquals(setOf(4, 5, 6), reader.cachedPages())

        val next = reader.turn(1)
        assertEquals(setOf(5, 6, 7), reader.cachedPages())
        assertSame("coming back shows the page already drawn", next, reader.turn(1).let { reader.turn(-1) })
    }

    @Test
    fun drawingAheadLeavesTheReaderWhereTheyWere() = reading { reader ->
        val shown = reader.goToPage(5)
        reader.cachedPages()
        assertEquals(5, reader.read { it.currentPage })
        assertEquals(shown.xpointer, reader.read { it.xpointer() })
    }

    @Test
    fun newSettingsRedrawThePageAndKeepThePlace() = reading { reader ->
        val before = reader.goToPage(reader.current().pageCount / 2)
        val after = reader.apply(EngineSettings(fontSize = 44))

        assertNotSame(before, after)
        assertTrue("larger type needs more pages", after.pageCount > before.pageCount)
        assertEquals(
            "the text the reader was at is on the page shown",
            after.index,
            reader.read { it.pageOf(before.xpointer) },
        )
    }

    @Test
    fun boldWordStartsKeepThePlace() = reading { reader ->
        val before = reader.goToPage(5)
        val bold = reader.apply(EngineSettings(boldWordStarts = true))
        assertTrue("wider letters take more pages", bold.pageCount > before.pageCount)
        assertEquals("the page shown holds the place read", reader.read { it.pageOf(before.xpointer) }, bold.index)
        val back = reader.apply(EngineSettings())
        assertEquals(before.index, back.index)
        assertEquals(before.pageCount, back.pageCount)
    }

    @Test
    fun newColoursPaintTheSamePage() = reading { reader ->
        val before = reader.goToPage(5)
        val night = EngineSettings(colors = PageColors.Night)

        val after = reader.apply(night)

        assertEquals(before.index, after.index)
        assertEquals(before.pageCount, after.pageCount)
        assertEquals(before.xpointer, after.xpointer)
        assertEquals(PageColors.Night, after.colors)
        assertEquals("the page is painted in the night's paper", PageColors.Night.background, after.bitmap.getPixel(0, 0) and 0xFFFFFF)
        assertEquals(PageColors.Day.background, before.bitmap.getPixel(0, 0) and 0xFFFFFF)
        val pixels = IntArray(WIDTH * HEIGHT).also { after.bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
        assertTrue("the text is in the night's ink", pixels.any { it and 0xFFFFFF == PageColors.Night.text })
    }

    @Test
    fun higherContrastPaintsTheSamePageDarker() = reading { reader ->
        val before = reader.goToPage(5)
        fun ink(page: Page): Int {
            val pixels = IntArray(WIDTH * HEIGHT).also { page.bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
            // The darkness of all pixels together: thicker strokes and darker edges both add to it.
            return pixels.sumOf { 255 - (it and 0xFF) }
        }
        val inkBefore = ink(before)

        val after = reader.apply(EngineSettings(contrast = EngineSettings.CONTRASTS.last))

        assertEquals(before.index, after.index)
        assertEquals(before.pageCount, after.pageCount)
        assertEquals(before.xpointer, after.xpointer)
        assertTrue("darker letters: ${ink(after)} against $inkBefore", ink(after) > inkBefore * 11 / 10)
        val back = reader.apply(EngineSettings())
        assertEquals("and as before once the contrast is back", inkBefore, ink(back))
    }

    @Test
    fun copyForTheOtherOrientationTakesNewColoursWithoutBeingLaidOutAgain() = reading { reader ->
        val wide = Layout(EngineSettings(twoPages = true), HEIGHT, WIDTH)
        reader.prepareSpare(wide)

        reader.apply(EngineSettings(colors = PageColors.Night))

        val wideAtNight = Layout(wide.settings.copy(colors = PageColors.Night), HEIGHT, WIDTH)
        assertTrue("the copy is painted along with the page shown", reader.hasSpare(wideAtNight))
        val turned = reader.apply(wideAtNight.settings, HEIGHT, WIDTH)
        assertEquals(PageColors.Night.background, turned.bitmap.getPixel(0, 0) and 0xFFFFFF)
    }

    @Test
    fun picturesKeepTheirColoursOnAPageOfAnotherScheme() = runBlocking(Dispatchers.Default) {
        fun png(colour: Int): String {
            val square = Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
            val bytes = ByteArrayOutputStream().also { square.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            return Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        val file = File(dir, "pictures.fb2").apply {
            writeText(
                """<?xml version="1.0" encoding="UTF-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
<description><title-info><book-title>Pictures</book-title><lang>en</lang></title-info></description>
<body><section><p>Before the pictures.</p><image l:href="#red.png"/><image l:href="#grey.png"/><p>After the pictures.</p></section></body>
<binary id="red.png" content-type="image/png">${png(Color.RED)}</binary>
<binary id="grey.png" content-type="image/png">${png(GREY)}</binary>
</FictionBook>""",
            )
        }
        for (colors in listOf(PageColors.Night, PageColors.Sepia)) {
            val reader = BookReader.open(context, file, WIDTH, HEIGHT, EngineSettings(colors = colors), densityDpi = DENSITY)
            try {
                val page = reader.current()
                val pixels = IntArray(WIDTH * HEIGHT).also { page.bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
                assertTrue("$colors: the red picture is the red it was drawn in", pixels.any { it and 0xFFFFFF == 0xFF0000 })
                assertTrue("$colors: the grey picture is the grey it was drawn in", pixels.any { it and 0xFFFFFF == GREY and 0xFFFFFF })
                assertEquals("$colors: the page is in the scheme's paper", colors.background, pixels[0] and 0xFFFFFF)
                assertTrue("$colors: the text is in the scheme's ink", pixels.any { it and 0xFFFFFF == colors.text })
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun colouredTextKeepsItsHueOnAPageOfAnotherScheme() = runBlocking(Dispatchers.Default) {
        val file = File(dir, "blue.html").apply {
            writeText(
                """<html><head><title>Blue</title></head>
<body><p style="color: #0000FF; font-size: 300%">Blue words, written large.</p><p>Black words.</p></body></html>""",
            )
        }
        val reader = BookReader.open(context, file, WIDTH, HEIGHT, EngineSettings(colors = PageColors.Night), densityDpi = DENSITY)
        try {
            val page = reader.current()
            val pixels = IntArray(WIDTH * HEIGHT).also { page.bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
            // Blue as light as a grey the night lightens: still blue, lighter on the dark page.
            val blues = pixels.filter { Color.blue(it) > Color.red(it) + 100 && Color.blue(it) > Color.green(it) + 100 }
            assertTrue("the words are still blue", blues.isNotEmpty())
            assertTrue("and no longer the blue they were drawn in", blues.none { it and 0xFFFFFF == 0x0000FF })
            assertTrue("the black words are in the night's ink", pixels.any { it and 0xFFFFFF == PageColors.Night.text })
        } finally {
            reader.close()
        }
    }

    @Test
    fun resizingLaysTheBookOutForTheNewPage() = reading { reader ->
        val portrait = reader.current()
        val landscape = reader.resize(HEIGHT, WIDTH)
        assertEquals(HEIGHT, landscape.bitmap.width)
        assertEquals(WIDTH, landscape.bitmap.height)
        assertSame("the same size again changes nothing", landscape, reader.resize(HEIGHT, WIDTH))
        assertTrue(portrait.pageCount != landscape.pageCount)
    }

    @Test
    fun aBookLaidOutAgainBreaksIntoTheSamePagesAsOneOpenedThatWay() = runBlocking(Dispatchers.Default) {
        val settings = EngineSettings(fontSize = 36, paragraphSpacingPercent = 20, paragraphIndent = true)
        suspend fun tops(reader: BookReader) = reader.read { doc -> (0..5).map { doc.xpointerOfPage(it) } }

        val fresh = open(settings, width = WIDTH, height = HEIGHT - 80)
        val expected = tops(fresh)
        fresh.close()

        val resized = open(settings)
        resized.resize(WIDTH, HEIGHT - 80)
        assertEquals("after a resize", expected, tops(resized))
        resized.close()

        val restyled = open(EngineSettings(), width = WIDTH, height = HEIGHT - 80)
        restyled.apply(settings)
        assertEquals("after new settings", expected, tops(restyled))
        restyled.close()

        val moved = open(settings, width = WIDTH, height = HEIGHT - 80)
        moved.goToPage(3)
        moved.turn(1)
        assertEquals("after reading on", expected, tops(moved))
        moved.close()
    }

    @Test
    fun positionOfEveryPageLeadsBackToThatPage() = runBlocking(Dispatchers.Default) {
        val settings = EngineSettings(fontSize = 36, paragraphSpacingPercent = 20, paragraphIndent = true)
        val reader = open(settings)
        val positions = (0..8).map { index ->
            // Pages reached by turning come from the ones drawn ahead.
            val page = if (index == 0) reader.current() else reader.turn(1)
            assertEquals(index, page.index)
            assertEquals("top of page $index", reader.read { it.xpointerOfPage(index) }, page.xpointer)
            page.xpointer
        }
        reader.close()

        for ((index, position) in positions.withIndex()) {
            val reopened = open(settings, xpointer = position)
            val page = reopened.current()
            assertEquals("reopened at the position of page $index", index, page.index)
            assertEquals("and reports the same position", position, page.xpointer)
            reopened.close()
        }
    }

    @Test
    fun turningTheScreenAndBackReturnsToTheSamePage() = reading { reader ->
        for (start in 3..9) {
            val page = reader.goToPage(start)
            repeat(3) {
                reader.resize(HEIGHT, WIDTH)
                reader.resize(WIDTH, HEIGHT)
            }
            assertEquals("from page $start", start, reader.current().index)
            assertEquals(page.xpointer, reader.position)
        }
    }

    @Test
    fun positionFollowsTheReaderNotTheLayout() = reading { reader ->
        val page = reader.goToPage(6)
        assertEquals(page.xpointer, reader.position)
        reader.apply(EngineSettings(fontSize = 44))
        assertEquals("a layout change keeps the position", page.xpointer, reader.position)
        val next = reader.turn(1)
        assertEquals("turning moves it", next.xpointer, reader.position)
    }

    /**
     * A book opened afresh at [place] shows what [shown] shows: a copy the engine's cache has no entry for
     * ([TestBooks.uncachedCopy]), opened with the cache off, so it is laid out from its bytes alone.
     */
    private suspend fun assertFreshOpeningShows(file: File, settings: EngineSettings, place: String, shown: Page) =
        withContext(Engine.thread) {
            TestBooks.uncachedCopy(context, file) { copy ->
                EngineDocument.open(context, copy, WIDTH, HEIGHT, settings, DENSITY, cacheable = false).use { doc ->
                    assertTrue(doc.goToXPointer(place))
                    assertEquals("${file.name}: the page of the place", doc.currentPage, shown.index)
                    assertEquals("${file.name}: the pages of the book", doc.pageCount, shown.pageCount)
                    assertEquals("${file.name}: the top of that page", doc.xpointer(), shown.xpointer)
                    val page = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).also { doc.renderPage(it) }
                    assertTrue("${file.name}: the page drawn", page.sameAs(shown.bitmap))
                }
            }
        }

    @Test
    fun noteSizeChangedOnTheOpenBookKeepsThePlaceAndShowsWhatAFreshOpeningShows() = runBlocking(Dispatchers.Default) {
        val compact = EngineSettings()
        val full = compact.copy(fullSizeFootnotes = true)
        for (file in listOf(TestBooks.notesEpub(dir), TestBooks.notesFb2(dir))) {
            val reader = BookReader.open(context, file, WIDTH, HEIGHT, compact, densityDpi = DENSITY)
            try {
                val before = reader.goToPage(reader.current().pageCount / 2)
                val place = reader.position
                val enlarged = reader.apply(full)
                assertTrue("${file.name}: notes at the size of the text take more room", enlarged.pageCount > before.pageCount)
                assertEquals("${file.name}: the page shown holds the place read", reader.read { it.pageOf(place) }, enlarged.index)
                assertFreshOpeningShows(file, full, place, enlarged)

                // Back to compact notes, from a place of its own in the full-size layout.
                reader.turn(1)
                val placeInFull = reader.position
                val compacted = reader.apply(compact)
                assertEquals("${file.name}: the page shown holds that place", reader.read { it.pageOf(placeInFull) }, compacted.index)
                assertFreshOpeningShows(file, compact, placeInFull, compacted)
            } finally {
                reader.close()
            }
        }
    }

    @Test
    fun turningTheScreenWithFullSizeNotesKeepsThePlace() = runBlocking(Dispatchers.Default) {
        val full = EngineSettings(fullSizeFootnotes = true)
        val reader = BookReader.open(context, TestBooks.notesEpub(dir), WIDTH, HEIGHT, full, densityDpi = DENSITY)
        try {
            val start = reader.goToPage(5)
            // A copy laid out for the other orientation with compact notes is not the one for full-size notes.
            reader.prepareSpare(Layout(EngineSettings(twoPages = true), HEIGHT, WIDTH))
            val wide = Layout(full.copy(twoPages = true), HEIGHT, WIDTH)
            assertFalse(reader.hasSpare(wide))
            reader.prepareSpare(wide)
            assertTrue(reader.hasSpare(wide))

            val turned = reader.apply(wide.settings, wide.width, wide.height)
            assertEquals("turning the screen does not move the place", start.xpointer, reader.position)
            val pageOfPlace = checkNotNull(reader.read { it.pageOf(start.xpointer) })
            assertEquals(pageOfPlace - pageOfPlace % 2, turned.index)
            val back = reader.apply(full, WIDTH, HEIGHT)
            assertEquals(start.index, back.index)
            assertEquals(start.xpointer, back.xpointer)
        } finally {
            reader.close()
        }
    }

    @Test
    fun storedPositionDoesNotMoveWhenTheBookIsOpenedInAnotherLayout() = runBlocking(Dispatchers.Default) {
        val portrait = open()
        val stored = portrait.goToPage(6).xpointer
        portrait.close()

        // Opened on a wide screen, where pages break elsewhere, and only looked at.
        val landscape = open(width = HEIGHT, height = WIDTH, xpointer = stored)
        landscape.current()
        assertEquals(stored, landscape.position)
        val jumped = open(width = HEIGHT, height = WIDTH)
        jumped.goTo(stored)
        assertEquals(stored, jumped.position)
        landscape.close()
        jumped.close()

        val again = open(xpointer = stored)
        assertEquals("back in the first layout the reader is on the same page", 6, again.current().index)
        again.close()
    }

    @Test
    fun highlightsAppearOnThePageShown() = reading { reader ->
        val plain = reader.current()
        val hit = reader.read { it.search("lazy dog").first() }
        assertEquals("the phrase is on the first page", 0, hit.page)

        val marked = reader.setHighlights(listOf(Highlight(hit.range.start, hit.range.end, 0xFFFF00)))
        assertFalse(plain.bitmap.sameAs(marked.bitmap))
        assertTrue("taking them away restores the page", plain.bitmap.sameAs(reader.setHighlights(emptyList()).bitmap))
    }

    @Test
    fun unknownPositionLeavesTheReaderInPlace() = reading { reader ->
        val shown = reader.goToPage(3)
        assertNull(reader.goTo("/body/DocFragment[99]/body/p[1]/text().0"))
        assertEquals(shown.index, reader.current().index)
    }

    @Test
    fun bookReopensAtASavedPosition() = runBlocking(Dispatchers.Default) {
        val first = open()
        val saved = first.goToPage(7)
        first.close()

        val second = open(xpointer = saved.xpointer)
        assertEquals(7, second.current().index)
        second.close()
    }

    @Test
    fun withTwoPagesAScreenIsTwoPages() = runBlocking(Dispatchers.Default) {
        val reader = open(EngineSettings(twoPages = true), width = HEIGHT, height = WIDTH)
        assertEquals(0, reader.current().index)
        assertEquals(2, reader.turn(1).index)
        assertEquals("an odd page is shown as the right one of its pair", 4, reader.goToPage(5).index)
        assertEquals(setOf(2, 4, 6), reader.cachedPages())
        reader.close()
    }

    @Test
    fun unreadableFileIsRejected() = runBlocking(Dispatchers.Default) {
        val missing = File(dir, "no-such-book.epub")
        val failure = runCatching { BookReader.open(context, missing, WIDTH, HEIGHT) }.exceptionOrNull()
        assertTrue("got $failure", failure is IllegalArgumentException)
    }

    @Test
    fun callAfterClosingIsCancelledNotFailed() = runBlocking(Dispatchers.Default) {
        val reader = open()
        reader.current()
        reader.close()
        reader.close()
        val failure = runCatching { reader.turn(1) }.exceptionOrNull()
        assertTrue("got $failure", failure is CancellationException)
    }

    @Test
    fun callsFromManyThreadsAreServedOneAtATime() = reading { reader ->
        val pages = coroutineScope {
            (1..40).map { n ->
                async { if (n % 2 == 0) reader.turn(1) else reader.read { it.search("quick", maxHits = 3).size } }
            }.awaitAll()
        }
        assertEquals("every search ran to the end", 20, pages.count { it == 3 })
        assertEquals("every turn was counted", 20, reader.current().index)
    }

    /**
     * A rotation closes the reader of the old screen while the new screen is
     * already opening the same book. Overlapping the two used to corrupt the
     * engine's allocator and kill the process.
     */
    @Test
    fun closingOneReaderWhileOpeningAnotherIsSafe() = runBlocking(Dispatchers.Default) {
        var current = open()
        repeat(30) {
            val closing = current
            val closed = launch { closing.close() }
            val opened = async { open(width = HEIGHT, height = WIDTH) }
            current = opened.await()
            closed.join()
            assertTrue(current.current().pageCount > 1)
        }
        current.close()
    }

    private companion object {
        const val WIDTH = 720
        const val HEIGHT = 1280
        const val DENSITY = 320
        const val GREY = 0xFF808080.toInt()
    }
}
