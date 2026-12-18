package org.evsyukov.perigee.engine

import android.content.Context
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A book drawn in a face of its own is not changed by the face picked in the settings, and the face a
 * book carries is drawn in every pick. Compared by the page drawn, as `FaceOverBookCssTest` compares it.
 *
 * The face a book carries is PT Serif from the test assets (OFL, `assets/fonts/OFL.txt`) under a
 * family name only that book has, so the font manager reaches it only through the document.
 */
@RunWith(AndroidJUnit4::class)
class BookFaceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir: File = File(context.cacheDir, "books").apply { mkdirs() }

    /** A book that names a face in a stylesheet of its own. */
    private val named: File by lazy {
        epub("letters-named-face.epub", """p { font-family: "PT Serif"; }""", carry = false)
    }

    /** A book that carries its face, declared with `@font-face` and listed in the package. */
    private val carried: File by lazy {
        epub(
            "letters-carried-face.epub",
            """@font-face { font-family: "$CARRIED_FAMILY"; src: url(fonts/$CARRIED_FONT); }
body { font-family: "$CARRIED_FAMILY", serif; }""",
            carry = true,
        )
    }

    @Test
    fun theFacePickedChangesNothingForABookDrawnInItsOwn() {
        val pages = PICKS.associateWith { page(named, it) }
        assertEquals("the page with the book's face is the same for every pick: $pages", 1, pages.values.toSet().size)
    }

    @Test
    fun aBookThatCarriesItsFaceDrawsOnePageWhateverIsPicked() {
        val literata = page(carried, "Literata")
        assertEquals("the page with Roboto picked is the page with Literata picked", literata, page(carried, "Roboto"))
        // The engine names a font a book carries by the family its @font-face gives, not by the one in the file.
        val drawn = EngineDocument.open(context, carried, WIDTH, HEIGHT, ownFace("Literata"), DENSITY_DPI).use { it.drawnFace }
        assertEquals("and it is the book's face that is drawn", CARRIED_FAMILY, drawn)
    }

    @Test
    fun bookAndReaderSizesFollowTheFaceActuallyDrawn() {
        for (book in listOf(named, carried)) {
            val settings = ownFace("Roboto")
            val override = settings.copy(overrideBookFont = true)
            val readerEm = EngineDocument.open(context, book, WIDTH, HEIGHT, override, DENSITY_DPI).use { it.engineFontSize }
            EngineDocument.open(context, book, WIDTH, HEIGHT, settings, DENSITY_DPI).use { doc ->
                assertEquals(67, doc.engineFontSize)
                doc.apply(override)
                assertEquals("Roboto", doc.drawnFace)
                assertEquals(readerEm, doc.engineFontSize)
                doc.apply(settings)
                assertEquals(67, doc.engineFontSize)
            }
        }
    }

    @Test
    fun aFaceChangedOnTheOpenBookChangesNoPixel() = EngineDocument.open(
        context, named, WIDTH, HEIGHT,
        EngineSettings(fontFace = "Literata", fontSize = SIZE, overrideBookFont = false), DENSITY_DPI,
    ).use { doc ->
        val before = hash(doc)
        doc.apply(EngineSettings(fontFace = "Roboto", fontSize = SIZE, overrideBookFont = false))
        assertEquals("the page after Roboto is picked on the open book", before, hash(doc))
    }

    /** [face] picked with the override off: the book keeps a face of its own. */
    private fun ownFace(face: String) = EngineSettings(fontFace = face, fontSize = SIZE, overrideBookFont = false)

    /** The first page, with the override off, as the book draws it. */
    private fun page(book: File, face: String): Int =
        EngineDocument.open(context, book, WIDTH, HEIGHT, ownFace(face), DENSITY_DPI).use(::hash)

    private fun hash(doc: EngineDocument): Int {
        val page = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        doc.renderPage(page)
        return ByteBuffer.allocate(page.byteCount).also { page.copyPixelsToBuffer(it) }.array().contentHashCode()
    }

    /** An EPUB of the letter x whose chapter takes [css] from a stylesheet of its own; [carry] puts the font in it. */
    private fun epub(name: String, css: String, carry: Boolean): File {
        val file = File(dir, name)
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

            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            val font = if (!carry) "" else
                """  <item id="font" href="fonts/$CARRIED_FONT" media-type="application/x-font-truetype"/>"""
            entry(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""",
            )
            entry(
                "content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>Font Size Of Drawn Face</dc:title>
    <dc:creator>Test Author</dc:creator>
    <dc:language>en</dc:language>
    <dc:identifier id="id">perigee-$name</dc:identifier>
  </metadata>
  <manifest>
  <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
  <item id="css" href="style.css" media-type="text/css"/>
$font
  </manifest>
  <spine><itemref idref="c1"/></spine>
</package>""",
            )
            entry("style.css", css)
            if (carry) {
                zip.putNextEntry(ZipEntry("fonts/$CARRIED_FONT"))
                InstrumentationRegistry.getInstrumentation().context.assets.open("fonts/$CARRIED_FONT").use { it.copyTo(zip) }
                zip.closeEntry()
            }
            entry(
                "c1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>x</title><link rel="stylesheet" type="text/css" href="style.css"/></head>
<body><p>${"xxxxxxxx ".repeat(800)}</p></body></html>""",
            )
        }
        return file
    }

    private companion object {
        val PICKS = listOf("Literata", "PT Serif", "Roboto")
        const val CARRIED_FONT = "PT_Serif-Web-Regular.ttf"

        /** The family the book declares its font under; the file itself names PT Serif, which the app ships too. */
        const val CARRIED_FAMILY = "Book Serif"

        // As in FaceMetricsTest: 18 dp on the owner's 560 dpi phone, whose render DPI is 336.
        const val SIZE = 63
        const val DENSITY_DPI = 560
        const val WIDTH = 1080
        const val HEIGHT = 2000
    }
}
