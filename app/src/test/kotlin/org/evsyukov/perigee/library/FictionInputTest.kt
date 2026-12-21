package org.evsyukov.perigee.library

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FictionInputTest {
    @Test fun generatedReadingCopiesPreservePassages() {
        for (ext in listOf("fb2", "fb2.zip", "fb3")) {
            val body = passages(ext).joinToString("", "<section>", "</section>") { "<p>$it</p>" }
            val bytes = fb2("<body>$body</body>")
            val source = when (ext) {
                "fb2" -> writeFile("test.fb2", bytes)
                "fb2.zip" -> zip("test.fb2.zip", listOf("test.fb2" to bytes))
                else -> fb3Package("test.fb3", fb3Body(body))
            }
            checkReadingCopy(source, ext)
        }
    }

    @get:Rule
    val folder = TemporaryFolder()

    private val fb2Namespace = "http://www.gribuser.ru/xml/fictionbook/2.0"

    private fun fb2(
        body: String,
        description: String = "<description><title-info><book-title>Test</book-title></title-info></description>",
        extra: String = "",
    ): ByteArray = (
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<FictionBook xmlns=\"$fb2Namespace\" xmlns:l=\"http://www.w3.org/1999/xlink\">" +
            description + body + extra + "</FictionBook>\n"
        ).toByteArray(Charsets.UTF_8)

    private fun writeFile(name: String, bytes: ByteArray): File =
        File(folder.root, name).apply { writeBytes(bytes) }

    private fun zip(name: String, entries: List<Pair<String, ByteArray>>): File {
        val file = File(folder.root, name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((entryName, bytes) in entries) {
                val entry = ZipEntry(entryName)
                out.putNextEntry(entry)
                if (bytes.isNotEmpty()) out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun fb3Body(inner: String): ByteArray = (
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<fb3-body xmlns=\"http://www.fictionbook.org/FictionBook3/body\" " +
            "xmlns:xlink=\"http://www.w3.org/1999/xlink\" id=\"11111111-1111-1111-1111-111111111111\">" +
            inner + "</fb3-body>\n"
        ).toByteArray(Charsets.UTF_8)

    private val rootRels = (
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://www.fictionbook.org/FictionBook3/relationships/Book\" " +
            "Target=\"fb3/description.xml\"/></Relationships>"
        ).toByteArray(Charsets.UTF_8)

    private val description = (
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<fb3-description xmlns=\"http://www.fictionbook.org/FictionBook3/description\" " +
            "id=\"22222222-2222-2222-2222-222222222222\" version=\"1.0\">" +
            "<title><main>FB3 Fixture</main></title></fb3-description>"
        ).toByteArray(Charsets.UTF_8)

    private val descriptionRels = (
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://www.fictionbook.org/FictionBook3/relationships/body\" " +
            "Target=\"body.xml\"/></Relationships>"
        ).toByteArray(Charsets.UTF_8)

    private fun fb3Package(name: String, body: ByteArray): File = zip(
        name,
        listOf(
            "_rels/.rels" to rootRels,
            "fb3/description.xml" to description,
            "fb3/_rels/description.xml.rels" to descriptionRels,
            "fb3/body.xml" to body,
        ),
    )

    private fun rejected(file: File, format: String): IOException =
        assertThrows(IOException::class.java) { fictionText(file, format) }

    @Test
    fun convertsFb2StructureAndFormattingToPlainText() {
        val body = """
            <body>
              <title><p>Sample &amp; &lt;Book&gt;</p><p>Line two</p></title>
              <epigraph><p>Epigraph text</p><text-author>Epigraph author</text-author></epigraph>
              <section>
                <title><p>Chapter 1</p></title>
                <p>First <emphasis>italic</emphasis> and <strong>bold</strong>, <sub>low</sub><sup>high</sup>, <code>code</code>, <strikethrough>gone</strikethrough>.</p>
                <p>Link <a l:href="https://example.invalid/page" type="note">7</a> and inline <a l:href="#x">plain</a>.</p>
                <subtitle>Sub title</subtitle>
                <empty-line/>
                <poem>
                  <title><p>Poem title</p></title>
                  <stanza><v>Line one</v><v>Line two</v></stanza>
                  <text-author>Poet</text-author>
                </poem>
                <cite><p>Quoted</p><text-author>Source</text-author></cite>
                <table><tr><th>Head</th><td>Cell</td></tr><tr><td>Second</td><td>A &amp; B</td></tr></table>
                <image l:href="#pic"/>
                <section><title><p>Nested</p></title><p>Nested text.</p></section>
              </section>
              <section><title><p>Chapter 2</p></title><p>Second section.</p></section>
            </body>
            <body name="notes">
              <title><p>Notes</p></title>
              <section id="n1"><title><p>1</p></title><p>Note text.</p></section>
            </body>
        """.trimIndent()
        val bytes = fb2(
            body,
            description = "<description><title-info><book-title>Test</book-title>" +
                "<annotation><p>Description only marker</p></annotation></title-info></description>",
            extra = "<binary id=\"pic\" content-type=\"image/png\">SECRETBINARY</binary>",
        )
        val result = fictionText(writeFile("structure.fb2", bytes), "fb2")
        val lines = result.lines()

        assertEquals(
            listOf(
                "Sample & <Book>",
                "Line two",
                "Epigraph text",
                "Epigraph author",
                "Chapter 1",
                "First italic and bold, lowhigh, code, gone.",
                "Link 7 and inline plain.",
                "Sub title",
                "Poem title",
                "Line one",
                "Line two",
                "Poet",
                "Quoted",
                "Source",
                "Head Cell",
                "Second A & B",
                "Nested",
                "Nested text.",
                "Chapter 2",
                "Second section.",
                "Notes",
                "1",
                "Note text.",
            ),
            lines,
        )
        assertFalse(result.contains("<p>"))
        assertFalse(result.contains("</p>"))
        assertFalse(result.contains("&amp;"))
        assertFalse(result.contains("&lt;"))
        assertFalse(result.contains("example.invalid"))
        assertFalse(result.contains("href"))
        assertFalse(result.contains("pic"))
        assertFalse(result.contains("SECRETBINARY"))
        assertFalse(result.contains("Description only marker"))
    }

    @Test
    fun extractsTextAndDropsActiveContentInFb2() {
        val body = """
            <body>
              <section>
                <title><p>Safe &amp; Sound</p></title>
                <p>a &lt; b &amp; c &gt; d</p>
                <p><script>alert(1)</script>safe <iframe src="https://evil.invalid/x"/>after</p>
                <p onclick="alert(2)" style="background:url(javascript:alert(3))">Event text</p>
                <p><a l:href="javascript:alert(4)">link</a> and <style name="x">styled</style></p>
                <p><![CDATA[<=> & raw]]></p>
              </section>
            </body>
        """.trimIndent()
        val result = fictionText(writeFile("active.fb2", fb2(body)), "fb2")
        assertEquals(
            listOf(
                "Safe & Sound",
                "a < b & c > d",
                "safe after",
                "Event text",
                "link and styled",
                "<=> & raw",
            ),
            result.lines(),
        )
        assertFalse(result.contains("alert"))
        assertFalse(result.contains("javascript:"))
        assertFalse(result.contains("evil.invalid"))
        assertFalse(result.contains("onclick"))
        assertFalse(result.contains("style="))
        assertFalse(result.contains("<script"))
        assertFalse(result.contains("<iframe"))
        assertFalse(result.contains("<p>"))
        assertFalse(result.contains("&lt;"))
    }

    @Test
    fun readsWindows1251Fb2() {
        val xml = "<?xml version=\"1.0\" encoding=\"windows-1251\"?>\n" +
            "<FictionBook xmlns=\"$fb2Namespace\"><body><section><title><p>Глава</p></title>" +
            "<p>Привет мир</p></section></body></FictionBook>"
        val file = writeFile("cp1251.fb2", xml.toByteArray(Charset.forName("windows-1251")))
        val result = fictionText(file, "fb2")
        assertEquals(listOf("Глава", "Привет мир"), result.lines())
    }

    @Test
    fun rejectsInvalidFb2AndUnsupportedInputs() {
        val valid = fb2("<body><section><p>ok</p></section></body>")
        val empty = rejected(writeFile("a.txt", ByteArray(0)), "fb2")
        assertTrue(empty.message!!.contains("size"))
        assertThrows(IOException::class.java) { fictionText(File(folder.root, "missing.fb2"), "fb2") }
        assertThrows(IOException::class.java) { fictionText(folder.root, "fb2") }
        assertThrows(IOException::class.java) { fictionText(writeFile("valid.fb2", valid), "epub") }
        assertThrows(IOException::class.java) { fictionText(writeFile("valid.fb2", valid), "") }

        val xxe = (
            "<?xml version=\"1.0\"?>\n" +
                "<!DOCTYPE FictionBook [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n" +
                "<FictionBook xmlns=\"$fb2Namespace\"><body><p>&xxe;</p></body></FictionBook>"
            ).toByteArray(Charsets.UTF_8)
        val xxeError = rejected(writeFile("xxe.fb2", xxe), "fb2")
        assertTrue(xxeError.message!!.contains("entity"))

        val externalDoctype = (
            "<?xml version=\"1.0\"?>\n" +
                "<!DOCTYPE FictionBook SYSTEM \"file:///etc/passwd\">\n" +
                "<FictionBook xmlns=\"$fb2Namespace\"><body><p>Safe text</p></body></FictionBook>"
            ).toByteArray(Charsets.UTF_8)
        val doctypeResult = fictionText(writeFile("doctype.fb2", externalDoctype), "fb2")
        assertEquals("Safe text", doctypeResult)

        assertThrows(IOException::class.java) {
            fictionText(writeFile("malformed.fb2", "<FictionBook><body><p>unclosed</FictionBook>".toByteArray()), "fb2")
        }
        assertThrows(IOException::class.java) {
            fictionText(writeFile("wrong-root.fb2", "<html><body><p>no</p></body></html>".toByteArray()), "fb2")
        }
        val emptyError = rejected(
            writeFile("empty.fb2", fb2("<description/>", description = "")),
            "fb2",
        )
        assertTrue(emptyError.message!!.contains("no readable text"))
        assertThrows(IOException::class.java) {
            fictionText(writeFile("nobody.fb2", fb2("", description = "<description/>")), "fb2")
        }
        val deep = buildString {
            append("<body>")
            repeat(FictionInput.MAX_DEPTH + 20) { append("<section>") }
            append("<p>deep</p>")
            repeat(FictionInput.MAX_DEPTH + 20) { append("</section>") }
            append("</body>")
        }
        val deepError = rejected(writeFile("deep.fb2", fb2(deep)), "fb2")
        assertTrue(deepError.message!!.contains("nested"))
    }

    @Test fun rejectOverdeepStanzasAndOversizedNodeSetsBeforeDomAllocation() {
        val nested = "<body><poem>" + "<stanza>".repeat(130) + "<v>verse</v>" +
            "</stanza>".repeat(130) + "</poem></body>"
        rejected(writeFile("stanzas.fb2", fb2(nested)), "fb2")
        val wide = "<body><p>text</p>" + "<empty-line/>".repeat(100001) + "</body>"
        rejected(writeFile("wide.fb2", fb2(wide)), "fb2")
    }

    @Test
    fun boundsInputAndOutputSizes() {
        val sparse = File(folder.root, "too-big.fb2")
        RandomAccessFile(sparse, "rw").use { it.setLength(FictionInput.MAX_XML_BYTES + 1) }
        val inputError = rejected(sparse, "fb2")
        assertTrue(inputError.message!!.contains("too large"))

        val hugeSparse = File(folder.root, "too-big.fb3")
        RandomAccessFile(hugeSparse, "rw").use { it.setLength(FictionInput.MAX_FILE_BYTES + 1) }
        val fileError = rejected(hugeSparse, "fb3")
        assertTrue(fileError.message!!.contains("size"))

        val overOutput = ">".repeat(FictionInput.MAX_OUTPUT_CHARS + 32)
        val outputError = rejected(
            writeFile("over-output.fb2", fb2("<body><section><p>$overOutput</p></section></body>")),
            "fb2",
        )
        assertTrue(outputError.message!!.contains("too large"))
    }

    @Test
    fun convertsFb2ZipWithOneFb2AndRejectsOtherArchives() {
        val valid = fb2("<body><section><title><p>Zipped</p></title><p>From archive.</p></section></body>")
        val ok = zip("book.fb2.zip", listOf("books/" to ByteArray(0), "books/story.fb2" to valid))
        val result = fictionText(ok, "fb2.zip")
        assertEquals(listOf("Zipped", "From archive."), result.lines())

        val upper = zip("upper.fb2.zip", listOf("STORY.FB2" to valid))
        assertTrue(fictionText(upper, "FB2.ZIP").contains("From archive."))

        val two = zip(
            "two.fb2.zip",
            listOf("one.fb2" to valid, "two.fb2" to valid),
        )
        assertThrows(IOException::class.java) { fictionText(two, "fb2.zip") }
        val extra = zip(
            "extra.fb2.zip",
            listOf("one.fb2" to valid, "readme.txt" to "hello".toByteArray()),
        )
        assertThrows(IOException::class.java) { fictionText(extra, "fb2.zip") }
        val wrong = zip("wrong.fb2.zip", listOf("one.txt" to "hello".toByteArray()))
        assertThrows(IOException::class.java) { fictionText(wrong, "fb2.zip") }
        val plain = writeFile("notzip.fb2.zip", "not a zip".toByteArray())
        assertThrows(IOException::class.java) { fictionText(plain, "fb2.zip") }
        val traversal = zip("traversal.fb2.zip", listOf("../evil.fb2" to valid))
        assertThrows(IOException::class.java) { fictionText(traversal, "fb2.zip") }
        val xxe = zip(
            "xxe.fb2.zip",
            listOf(
                "book.fb2" to (
                    "<?xml version=\"1.0\"?><!DOCTYPE FictionBook [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" +
                        "<FictionBook><body><p>&x;</p></body></FictionBook>"
                    ).toByteArray(),
            ),
        )
        assertThrows(IOException::class.java) { fictionText(xxe, "fb2.zip") }
        val bomb = zip(
            "bomb.fb2.zip",
            listOf("book.fb2" to ByteArray(1024 * 1024)),
        )
        val bombError = rejected(bomb, "fb2.zip")
        assertTrue(bombError.message!!.contains("expands too far"))
    }

    @Test
    fun convertsFb3PackageToPlainText() {
        val body = fb3Body(
            """
            <title><p>FB3 Title</p></title>
            <section id="s1">
              <title><p>Section 1</p></title>
              <p>Hello <strong>bold</strong> <em>italic</em> <strikethrough>strike</strikethrough> <sub>sub</sub> <sup>sup</sup> <code>mono</code> <span class="x">span</span>.</p>
              <epigraph><poem><title><p>Verse</p></title><stanza><p>Line 1</p><p>Line 2</p></stanza></poem></epigraph>
              <blockquote><p>Quote</p><subscription><p>Who</p></subscription></blockquote>
              <ol><li>One</li><li>Two</li></ol>
              <ul><li>Bullet</li></ul>
              <table><title><p>Table title</p></title><tr><th>H</th><td>D</td></tr></table>
              <pre>code line</pre>
              <div><p>In div</p></div>
              <p><a xlink:href="https://example.invalid/x">External</a> <note href="n1">1</note> <img src="img1"/></p>
              <br/>
              <section id="s2"><title><p>Nested section</p></title><p>Nested FB3.</p></section>
            </section>
            <notes show="0">
              <title><p>Notes</p></title>
              <notebody id="n1"><title><p>1</p></title><p>Note body.</p></notebody>
            </notes>
            """.trimIndent(),
        )
        val file = zip(
            "book.fb3",
            listOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "_rels/.rels" to rootRels,
                "fb3/description.xml" to description,
                "fb3/_rels/description.xml.rels" to descriptionRels,
                "fb3/body.xml" to body,
                "fb3/img/pic.png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
            ),
        )
        val result = fictionText(file, "fb3")
        assertEquals(
            listOf(
                "FB3 Title",
                "Section 1",
                "Hello bold italic strike sub sup mono span.",
                "Verse",
                "Line 1",
                "Line 2",
                "Quote",
                "Who",
                "One",
                "Two",
                "Bullet",
                "Table title",
                "H D",
                "code line",
                "In div",
                "External 1",
                "Nested section",
                "Nested FB3.",
                "Notes",
                "1",
                "Note body.",
            ),
            result.lines(),
        )
        assertFalse(result.contains("<"))
        assertFalse(result.contains("</"))
        assertFalse(result.contains("example.invalid"))
        assertFalse(result.contains("img1"))
        assertFalse(result.contains("href"))
        assertFalse(result.contains("class="))
        assertFalse(result.contains("&lt;"))
    }

    @Test
    fun resolvesFb3BodyThroughRelationshipsAndFallbacks() {
        val relocatedBody = fb3Body("<section><title><p>Relocated</p></title><p>Moved body.</p></section>")
        val relocated = zip(
            "relocated.fb3",
            listOf(
                "_rels/.rels" to (
                    "<?xml version=\"1.0\"?>" +
                        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                        "<Relationship Id=\"r1\" Type=\"http://www.fictionbook.org/FictionBook3/relationships/Book\" " +
                        "Target=\"content/description.xml\"/></Relationships>"
                    ).toByteArray(),
                "content/description.xml" to description,
                "content/_rels/description.xml.rels" to (
                    "<?xml version=\"1.0\"?>" +
                        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                        "<Relationship Id=\"r1\" Type=\"http://www.fictionbook.org/FictionBook3/relationships/body\" " +
                        "Target=\"../book/text.xml\"/></Relationships>"
                    ).toByteArray(),
                "book/text.xml" to relocatedBody,
            ),
        )
        val relocatedResult = fictionText(relocated, "fb3")
        assertEquals(listOf("Relocated", "Moved body."), relocatedResult.lines())

        val standardOnly = zip("standard.fb3", listOf("fb3/body.xml" to relocatedBody))
        assertEquals(listOf("Relocated", "Moved body."), fictionText(standardOnly, "fb3").lines())

        val encodedEntryName = "книга.xml"
        val encodedTarget = "%D0%BA%D0%BD%D0%B8%D0%B3%D0%B0.xml"
        val encoded = zip(
            "encoded.fb3",
            listOf(
                "_rels/.rels" to rootRels,
                "fb3/description.xml" to description,
                "fb3/_rels/description.xml.rels" to (
                    "<?xml version=\"1.0\"?>" +
                        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                        "<Relationship Id=\"r1\" Type=\"http://www.fictionbook.org/FictionBook3/relationships/body\" " +
                        "Target=\"../$encodedTarget\"/></Relationships>"
                    ).toByteArray(),
                encodedEntryName to relocatedBody,
            ),
        )
        assertEquals(listOf("Relocated", "Moved body."), fictionText(encoded, "fb3").lines())
    }

    @Test
    fun rejectsInvalidAndHostileFb3() {
        val body = fb3Body("<section><p>ok</p></section>")
        val raw = writeFile("raw.fb3", "<fb3-body><section><p>not a package</p></section></fb3-body>".toByteArray())
        assertThrows(IOException::class.java) { fictionText(raw, "fb3") }
        val empty = zip("empty.fb3", listOf())
        assertThrows(IOException::class.java) { fictionText(empty, "fb3") }
        val missing = zip(
            "missing.fb3",
            listOf("_rels/.rels" to rootRels, "fb3/description.xml" to description),
        )
        assertThrows(IOException::class.java) { fictionText(missing, "fb3") }
        val wrongRoot = fb3Package("wrong-root.fb3", "<FictionBook><body><p>no</p></body></FictionBook>".toByteArray())
        assertThrows(IOException::class.java) { fictionText(wrongRoot, "fb3") }
        val xxe = fb3Package(
            "xxe.fb3",
            (
                "<?xml version=\"1.0\"?><!DOCTYPE fb3-body [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" +
                    "<fb3-body xmlns=\"http://www.fictionbook.org/FictionBook3/body\"><section><p>&x;</p></section></fb3-body>"
                ).toByteArray(),
        )
        val xxeError = rejected(xxe, "fb3")
        assertTrue(xxeError.message!!.contains("entity"))
        val unsafeEntry = zip(
            "unsafe-entry.fb3",
            listOf("../evil.xml" to body, "fb3/body.xml" to body),
        )
        assertThrows(IOException::class.java) { fictionText(unsafeEntry, "fb3") }
        val externalBook = zip(
            "external.fb3",
            listOf(
                "_rels/.rels" to (
                    "<?xml version=\"1.0\"?>" +
                        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                        "<Relationship Id=\"r1\" Type=\"http://www.fictionbook.org/FictionBook3/relationships/Book\" " +
                        "Target=\"https://example.invalid/description.xml\"/></Relationships>"
                    ).toByteArray(),
                "fb3/body.xml" to body,
            ),
        )
        assertThrows(IOException::class.java) { fictionText(externalBook, "fb3") }
        val escapingBody = zip(
            "escape.fb3",
            listOf(
                "_rels/.rels" to rootRels,
                "fb3/description.xml" to description,
                "fb3/_rels/description.xml.rels" to (
                    "<?xml version=\"1.0\"?>" +
                        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                        "<Relationship Id=\"r1\" Type=\"http://www.fictionbook.org/FictionBook3/relationships/body\" " +
                        "Target=\"../../../etc/passwd\"/></Relationships>"
                    ).toByteArray(),
                "fb3/body.xml" to body,
            ),
        )
        assertThrows(IOException::class.java) { fictionText(escapingBody, "fb3") }

        val hostileBody = fb3Body(
            """
            <section>
              <title><p>Safe FB3</p></title>
              <p><script>alert(1)</script>safe <iframe src="https://evil.invalid/"/>after</p>
              <p><a xlink:href="javascript:alert(2)">link</a></p>
              <p><![CDATA[<=> & raw]]></p>
            </section>
            """.trimIndent(),
        )
        val hostile = fictionText(fb3Package("hostile.fb3", hostileBody), "fb3")
        assertEquals(
            listOf("Safe FB3", "safe after", "link", "<=> & raw"),
            hostile.lines(),
        )
        assertFalse(hostile.contains("alert"))
        assertFalse(hostile.contains("javascript:"))
        assertFalse(hostile.contains("evil.invalid"))
        assertFalse(hostile.contains("<p>"))
        assertFalse(hostile.contains("&lt;"))
    }
}
