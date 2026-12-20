package org.evsyukov.perigee.library

import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkupInputTest {
    @Test fun generatedReadingCopiesPreservePassages() {
        for (ext in listOf("txt", "rtf", "htm", "html")) {
            val lines = passages(ext)
            val source = when (ext) {
                "txt" -> lines.joinToString("\n")
                "rtf" -> lines.joinToString("\\par ", "{\\rtf1\\ansi ", "}")
                else -> lines.joinToString("", "<html><body>", "</body></html>") { "<p>$it</p>" }
            }
            checkReadingCopy(file("test.$ext", source), ext)
        }
    }

    private val dir: File = File(
        System.getProperty("java.io.tmpdir"),
        "perigee-markup-input-${System.nanoTime()}",
    ).apply { mkdirs() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun file(name: String, content: String, charset: Charset = StandardCharsets.UTF_8): File =
        File(dir, name).apply { writeBytes(content.toByteArray(charset)) }

    private fun bytesFile(name: String, content: ByteArray): File =
        File(dir, name).apply { writeBytes(content) }

    @Test
    fun txtPreservesTextAndNormalizesLineEndings() {
        val file = bytesFile(
            "book.txt",
            "\uFEFFFirst line.\r\n\r\nSecond paragraph.\rThird line.".toByteArray(StandardCharsets.UTF_8),
        )
        assertEquals("First line.\n\nSecond paragraph.\nThird line.", markupText(file, "txt"))
    }

    @Test
    fun txtSupportsBomEncodingsAndWindows1251Fallback() {
        val utf16 = bytesFile(
            "utf16.txt",
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Привет, мир".toByteArray(StandardCharsets.UTF_16LE),
        )
        assertEquals("Привет, мир", markupText(utf16, "txt"))

        val cp1251 = bytesFile(
            "cp1251.txt",
            "Старая книга".toByteArray(Charset.forName("windows-1251")),
        )
        assertEquals("Старая книга", markupText(cp1251, "txt"))

        val utf16be = bytesFile(
            "utf16be.txt",
            byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Hello".toByteArray(StandardCharsets.UTF_16BE),
        )
        assertEquals("Hello", markupText(utf16be, "txt"))
    }

    @Test
    fun txtRejectsEmptyBinaryAndOversizedInput() {
        assertThrows(IOException::class.java) { markupText(file("empty.txt", " \n\t "), "txt") }
        assertThrows(IOException::class.java) {
            markupText(bytesFile("binary.txt", byteArrayOf(0, 1, 2, 0)), "txt")
        }
        val large = bytesFile("large.txt", ByteArray(4 * 1024 * 1024 + 1) { 'a'.code.toByte() })
        assertThrows(IOException::class.java) { markupText(large, "txt") }
    }

    @Test
    fun htmlExtractsVisibleTextInReadingOrder() {
        val html = file(
            "book.html",
            """
            <!DOCTYPE html>
            <html><head><title>Hidden title</title>
            <meta charset="utf-8"><link rel="stylesheet" href="https://example.invalid/x.css">
            <style>p { color: red; }</style><script>alert("no")</script>
            </head><body>
            <h1>Heading</h1>
            <!-- a comment with <b>markup</b> -->
            <p data-x="a>b">First &amp; <b>second</b>,&#32;&#x41;&nbsp;line<br/>line two.</p>
            <div>Second block <i>here</i>.</div>
            </body></html>
            """.trimIndent(),
        )
        assertEquals(
            "Heading\n\nFirst & second, A line\nline two.\n\nSecond block here.",
            markupText(html, "html"),
        )
    }

    @Test
    fun htmUsesTheSameHtmlExtraction() {
        val htm = file("book.htm", "<html><body><p>Fixture HTML text.</p></body></html>")
        assertEquals("Fixture HTML text.", markupText(htm, "htm"))
    }

    @Test
    fun htmlDecodesDeclaredLegacyCharsetAndUnclosedMarkup() {
        val bytes = "<html><head><meta charset=\"windows-1251\"></head><body><p>Привет</p>".toByteArray(
            Charset.forName("windows-1251"),
        )
        assertEquals("Привет", markupText(bytesFile("legacy.html", bytes), "html"))

        val malformed = file("malformed.html", "<P>One<P>Two<br>Three")
        assertEquals("One\n\nTwo\nThree", markupText(malformed, "html"))
    }

    @Test
    fun htmlDropsActiveAndExternalContentWithoutTouchingResources() {
        val html = file(
            "active.html",
            """
            <html><head><title>Secret title</title></head><body>
            <p>Safe &lt;text&gt;</p>
            <script src="file:///etc/passwd">document.write("hidden")</script>
            <style>@import url(https://example.invalid/a.css);</style>
            <iframe src="https://example.invalid/frame">frame fallback</iframe>
            <noscript>not shown</noscript>
            <img src="file:///etc/passwd" alt="not fetched">
            <p>Tail &amp;lt; literal.</p>
            </body></html>
            """.trimIndent(),
        )
        val text = markupText(html, "html")
        assertEquals("Safe <text>\n\nTail &lt; literal.", text)
        assertFalse(text.contains("hidden"))
        assertFalse(text.contains("passwd"))
        assertFalse(text.contains("Secret title"))
    }

    @Test
    fun htmlDecodesNumericUnicodeAndKeepsUnknownEntities() {
        val html = file("entities.html", "<p>&#x1F600; &unknown; &amp</p>")
        assertEquals("😀 &unknown; &amp", markupText(html, "html"))
    }

    @Test
    fun htmlPrePreservesWhitespaceAndEntities() {
        val html = file(
            "pre.html",
            "<html><body><pre>  line  one\nline &lt;two&gt;</pre><p>after</p></body></html>",
        )
        assertEquals("  line  one\nline <two>\n\nafter", markupText(html, "html"))
    }

    @Test
    fun htmlBoundsSkipNestingAndRepeatedCloses() {
        val depth = 64
        val nested = "<p>Before</p>" +
            "<head>".repeat(depth) + "</nope>".repeat(2000) + "</head>".repeat(depth) +
            "<p>After</p>"
        assertEquals("Before\n\nAfter", markupText(file("nested.html", nested), "html"))

        val deep = "<p>Keep</p>" + "<head>".repeat(300)
        val error = assertThrows(IOException::class.java) { markupText(file("deep.html", deep), "html") }
        assertTrue(error.message!!.contains("deep"))
    }

    @Test
    fun htmlRejectsEmptyBinaryAndUnsupportedInput() {
        assertThrows(IOException::class.java) { markupText(file("empty.html", " \n "), "html") }
        assertThrows(IOException::class.java) {
            markupText(bytesFile("nul.html", "<p>a</p>\u0000".toByteArray()), "html")
        }
        assertThrows(IOException::class.java) { markupText(file("book.html", "<p>x</p>"), "epub") }
        assertThrows(IOException::class.java) { markupText(file("book.html", "<p>x</p>"), "fb2") }
    }

    @Test
    fun rtfExtractsBodyAndSkipsMetadataAndPictures() {
        val rtf = file(
            "book.rtf",
            """
            {\rtf1\ansi\ansicpg1252\deff0
            {\fonttbl{\f0\fswiss Helvetica;}}
            {\colortbl;\red255\green0\blue0;}
            {\info{\title Hidden RTF title}{\author Hidden author}}
            {\*\generator Hidden generator;}
            \pard\f0\fs24 Fixture RTF text.\par
            {\pict\pngblip 89504e470d0a1a0a}
            Second\line paragraph with \tab tab and \{braces\}\\\par
            Last \emdash  line.
            }
            """.trimIndent(),
        )
        assertEquals(
            "Fixture RTF text.\n\nSecond\nparagraph with \ttab and {braces}\\\n\nLast — line.",
            markupText(rtf, "rtf"),
        )
    }

    @Test
    fun rtfDecodesHexCodepageUnicodeAndBin() {
        val cp1251 = file(
            "cp1251.rtf",
            "{\\rtf1\\ansi\\ansicpg1251 \\'cf\\'f0\\'e8\\'e2\\'e5\\'f2\\par}",
        )
        assertEquals("Привет", markupText(cp1251, "rtf"))

        val unicode = file(
            "unicode.rtf",
            "{\\rtf1\\ansi\\uc1 \\u1055?\\u1088?\\u1080?\\u1074?\\u1077?\\u1090?\\par}",
        )
        assertEquals("Привет", markupText(unicode, "rtf"))

        val unicodeHexFallback = file(
            "unicode-hex.rtf",
            "{\\rtf1\\ansi\\uc1 \\u1046\\'3fX\\par}",
        )
        assertEquals("ЖX", markupText(unicodeHexFallback, "rtf"))

        val bin = file("bin.rtf", "{\\rtf1\\ansi A\\bin4 abcdB\\par}")
        assertEquals("AB", markupText(bin, "rtf"))

        val cp1252 = file("cp1252.rtf", "{\\rtf1\\ansi\\ansicpg1252 caf\\'e9\\par}")
        assertEquals("café", markupText(cp1252, "rtf"))

        val utf8 = file("utf8.rtf", "{\\rtf1\\ansi\\ansicpg65001 \\'d0\\'b9\\par}")
        assertEquals("й", markupText(utf8, "rtf"))
    }

    @Test
    fun rtfSupportsNestedGroupsEscapedNewlinesAndNegativeUnicode() {
        val rtf = file(
            "nested.rtf",
            "{\\rtf1\\ansi Before {\\b bold} after.\\par{\\footnote A note.}\\\n\\uc0\\u1046}",
        )
        // U+0416 is the negative RTF form -64490 in UTF-16 signed representation.
        val negative = file(
            "negative.rtf",
            "{\\rtf1\\ansi\\uc0\\u-64490\\par}",
        )
        assertEquals("Before bold after.\n\nA note.\n\nЖ", markupText(rtf, "rtf"))
        assertEquals("Ж", markupText(negative, "rtf"))
    }

    @Test
    fun rtfBoundsGroupNesting() {
        val depth = 64
        val nested = "{\\rtf1 " + "{".repeat(depth) + "Nested" + "}".repeat(depth) + "}"
        assertEquals("Nested", markupText(file("nested.rtf", nested), "rtf"))

        val deep = "{\\rtf1 " + "{".repeat(300) + "Deep" + "}".repeat(300) + "}"
        val error = assertThrows(IOException::class.java) { markupText(file("deep.rtf", deep), "rtf") }
        assertTrue(error.message!!.contains("deep"))
    }

    @Test
    fun rtfRejectsInvalidAndEmptyDocuments() {
        assertThrows(IOException::class.java) { markupText(file("plain.rtf", "not rtf"), "rtf") }
        assertThrows(IOException::class.java) { markupText(file("open.rtf", "{\\rtf1\\ansi text"), "rtf") }
        assertThrows(IOException::class.java) { markupText(file("close.rtf", "{\\rtf1 text}}"), "rtf") }
        assertThrows(IOException::class.java) { markupText(file("hex.rtf", "{\\rtf1 \\'zz}"), "rtf") }
        assertThrows(IOException::class.java) { markupText(file("empty.rtf", "{\\rtf1\\ansi}"), "rtf") }
        assertThrows(IOException::class.java) {
            markupText(file("trailing.rtf", "{\\rtf1 text} extra"), "rtf")
        }
        val large = bytesFile(
            "large.rtf",
            ("{\\rtf1 " + "a".repeat(4 * 1024 * 1024) + "}").toByteArray(StandardCharsets.US_ASCII),
        )
        assertThrows(IOException::class.java) { markupText(large, "rtf") }
    }

    @Test
    fun formatNamesAreCaseInsensitiveAndMissingFilesThrowIOException() {
        val txt = file("book.txt", "Text")
        assertEquals("Text", markupText(txt, "TXT"))
        assertEquals("Text", markupText(txt, ".txt"))
        assertThrows(IOException::class.java) { markupText(File(dir, "missing.txt"), "txt") }
        assertThrows(IOException::class.java) { markupText(dir, "txt") }
        assertThrows(IOException::class.java) { markupText(txt, "") }
        assertThrows(IOException::class.java) { markupText(txt, "docx") }
    }
}
