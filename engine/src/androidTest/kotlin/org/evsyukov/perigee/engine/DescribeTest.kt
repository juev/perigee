package org.evsyukov.perigee.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** What a book file tells a list of books, read without opening it for reading. */
@RunWith(AndroidJUnit4::class)
class DescribeTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir: File = File(context.cacheDir, "described").apply { mkdirs() }

    private fun describe(file: File, name: String = file.name): BookDescription? = runBlocking {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { Engine.describe(context, it, name) }
    }

    private fun cover(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(COVER_WIDTH, COVER_HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun assertCover(expected: Int, description: BookDescription) {
        val bytes = description.cover
        assertNotNull("the book has a cover", bytes)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes!!.size)
        assertEquals(COVER_WIDTH, bitmap.width)
        assertEquals(COVER_HEIGHT, bitmap.height)
        assertEquals(expected, bitmap.getPixel(1, 1))
    }

    @Test
    fun fb2TellsTitleAuthorsSeriesAndCover() {
        val book = describe(fb2(File(dir, "saga.fb2"), cover(Color.RED)))!!
        assertEquals("Вторая книга", book.title)
        assertEquals(listOf("Иван Петрович Сидоров", "Anna Smith"), book.authors)
        assertEquals("ru", book.language)
        assertEquals("Большая сага", book.series)
        assertEquals("2", book.seriesNumber)
        assertEquals("a line a paragraph", "О том, что было дальше.\nИ чем кончилось.", book.description)
        assertCover(Color.RED, book)
    }

    @Test
    fun epubTellsTitleAuthorsSeriesAndCover() {
        val book = describe(epub(File(dir, "saga.epub"), cover(Color.BLUE)))!!
        assertEquals("Second Book", book.title)
        assertEquals("a comma inside a name does not split it", listOf("Smith, Anna", "John Doe"), book.authors)
        assertEquals("en", book.language)
        assertEquals("Long Saga", book.series)
        assertEquals("2", book.seriesNumber)
        // As the file has it, markup and all.
        assertEquals("What came next, <i>and</i> how it ended.", book.description)
        assertCover(Color.BLUE, book)
    }

    @Test
    fun epubRendersTheRasterCoverWrappedInSvg() {
        val file = epub(File(dir, "svg-cover.epub"), cover(Color.BLUE), svgCover = true)
        assertCover(Color.BLUE, describe(file)!!)

        EngineDocument.open(context, file, 600, 800).use { doc ->
            val page = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
            doc.renderPage(page)
            assertEquals("the reader draws the cover image", Color.BLUE, page.getPixel(300, 300))
        }
    }

    @Test
    fun epubSeriesIsTheCollectionTypedSeriesNotAListTheBookIsOn() {
        val series = """
    <meta id="c1" property="belongs-to-collection">Best 100 Novels</meta>
    <meta property="collection-type" refines="#c1">set</meta>
    <meta property="group-position" refines="#c1">21</meta>
    <meta id="c2" property="belongs-to-collection">Sherlock Holmes</meta>
    <meta property="collection-type" refines="#c2">series</meta>
    <meta property="group-position" refines="#c2">3</meta>"""
        val book = describe(epub(File(dir, "holmes.epub"), cover(Color.BLUE), version = "3.0", series = series))!!
        assertEquals("Sherlock Holmes", book.series)
        assertEquals("3", book.seriesNumber)
    }

    @Test
    fun epubOnlyOnListsHasNoSeries() {
        val series = """
    <meta id="c1" property="belongs-to-collection">Best 100 Novels</meta>
    <meta property="collection-type" refines="#c1">set</meta>
    <meta property="group-position" refines="#c1">8</meta>"""
        val book = describe(epub(File(dir, "listed.epub"), cover(Color.BLUE), version = "3.0", series = series))!!
        assertEquals("", book.series)
        assertEquals("", book.seriesNumber)
    }

    @Test
    fun epubCollectionWithoutTypeIsTakenForASeries() {
        val series = """
    <meta id="c1" property="belongs-to-collection">Long Saga</meta>
    <meta property="group-position" refines="#c1">4</meta>"""
        val book = describe(epub(File(dir, "untyped.epub"), cover(Color.BLUE), version = "3.0", series = series))!!
        assertEquals("Long Saga", book.series)
        assertEquals("4", book.seriesNumber)
    }

    @Test
    fun bookWithoutCoverOrSeriesHasNone() {
        val book = describe(TestBooks.fb2(dir))!!
        assertEquals("Perigee Test Book", book.title)
        assertEquals(listOf("Test Author"), book.authors)
        assertEquals("", book.series)
        assertEquals("", book.seriesNumber)
        assertNull(book.cover)
    }

    @Test
    fun describingDoesNotFillTheEngineCache() {
        // A whole folder of books is described in one go; each must not leave a parsed copy behind.
        val cache = File(context.cacheDir, "crengine")
        describe(TestBooks.epub(dir))
        val before = cache.list().orEmpty().toSet()
        describe(fb2(File(dir, "uncached.fb2"), cover(Color.GREEN)))
        describe(TestBooks.fb2(dir))
        assertEquals(before, cache.list().orEmpty().toSet())
    }

    @Test
    fun describedBookStillOpensForReading() {
        val file = TestBooks.epub(dir)
        describe(file)
        EngineDocument.open(context, file, 600, 800).use { doc ->
            assertEquals("Perigee Test Book", doc.info().title)
            assertEquals(true, doc.pageCount > 1)
        }
    }

    @Test
    fun fileThatIsNotABookIsRefused() {
        assertNull("an empty file", describe(File(dir, "empty.epub").apply { writeBytes(ByteArray(0)) }))
        val noise = File(dir, "noise.epub").apply { writeBytes(ByteArray(4096) { (it * 31 % 251).toByte() }) }
        // Whatever the engine makes of noise, it must come back without a crash.
        describe(noise)
    }

    private fun fb2(file: File, cover: ByteArray): File = file.apply {
        writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
<description><title-info>
  <author><first-name>Иван</first-name><middle-name>Петрович</middle-name><last-name>Сидоров</last-name></author>
  <author><first-name>Anna</first-name><last-name>Smith</last-name></author>
  <book-title>Вторая книга</book-title>
  <coverpage><image l:href="#cover.png"/></coverpage>
  <lang>ru</lang>
  <annotation><p>О том, что было дальше.</p><p>И чем кончилось.</p></annotation>
  <sequence name="Большая сага" number="2"/>
</title-info></description>
<body>
<section><title><p>Глава первая</p></title>
${(1..40).joinToString("\n") { "<p>Абзац номер $it этой книги, достаточно длинный для одной строки.</p>" }}
</section>
</body>
<binary id="cover.png" content-type="image/png">${Base64.encodeToString(cover, Base64.NO_WRAP)}</binary>
</FictionBook>""",
        )
    }

    private fun epub(
        file: File,
        cover: ByteArray,
        version: String = "2.0",
        series: String = CALIBRE_SERIES,
        svgCover: Boolean = false,
    ): File {
        ZipOutputStream(file.outputStream()).use { zip ->
            val mimetype = "application/epub+zip".toByteArray()
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimetype.size.toLong()
                compressedSize = size
                crc = CRC32().apply { update(mimetype) }.value
            })
            zip.write(mimetype)
            zip.closeEntry()

            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            entry(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""".toByteArray(),
            )
            entry(
                "content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="$version" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>Second Book</dc:title>
    <dc:creator>Smith, Anna</dc:creator>
    <dc:creator>John Doe</dc:creator>
    <dc:language>en</dc:language>
    <dc:description>What came next, &lt;i&gt;and&lt;/i&gt; how it ended.</dc:description>
    <dc:identifier id="id">perigee-described-epub</dc:identifier>
    <meta name="cover" content="cover-image"/>
$series
  </metadata>
  <manifest>
    <item id="cover-image" href="images/cover.png" media-type="image/png"/>
    ${if (svgCover) """<item id="cover-page" href="pages/cover.xhtml" media-type="application/xhtml+xml"/>""" else ""}
    <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    ${if (svgCover) """<itemref idref="cover-page"/>""" else ""}
    <itemref idref="c1"/>
  </spine>
</package>""".toByteArray(),
            )
            entry("images/cover.png", cover)
            if (svgCover) {
                entry(
                    "pages/cover.xhtml",
                    """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Cover</title></head>
<body><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
           viewBox="0 0 $COVER_WIDTH $COVER_HEIGHT" style="width: 100%; height: 100%">
  <title>Cover</title>
  <desc>A blue cover</desc>
  <image xlink:href="../images/cover.png" width="$COVER_WIDTH" height="$COVER_HEIGHT"/>
</svg></body></html>""".toByteArray(),
                )
            }
            entry(
                "c1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title></head>
<body><h1>One</h1><p>The only chapter of the second book.</p></body></html>""".toByteArray(),
            )
        }
        return file
    }

    private companion object {
        const val COVER_WIDTH = 30
        const val COVER_HEIGHT = 40
        const val CALIBRE_SERIES = """    <meta name="calibre:series" content="Long Saga"/>
    <meta name="calibre:series_index" content="2"/>"""
    }
}
