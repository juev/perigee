package org.evsyukov.perigee.library

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PalmInputTest {
    @Test fun generatedReadingCopiesPreservePassages() {
        for (ext in listOf("mobi", "prc", "pdb")) {
            val lines = passages(ext)
            val source = if (ext == "pdb") palmDocBook(lines.joinToString("\n").toByteArray())
            else mobiBook(lines.joinToString("") { "<p>$it</p>" }.toByteArray(), name = "test.$ext")
            checkReadingCopy(source, ext)
        }
    }

    @get:Rule
    val folder = TemporaryFolder()

    private fun u16(value: Int): ByteArray = byteArrayOf((value ushr 8).toByte(), value.toByte())

    private fun u32(value: Long): ByteArray = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte(),
    )

    private fun put(target: ByteArray, offset: Int, source: ByteArray) {
        source.copyInto(target, offset)
    }

    private fun pdb(type: String, creator: String, records: List<ByteArray>, gap: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteArray(78)
        type.toByteArray(StandardCharsets.US_ASCII).copyInto(header, 60)
        creator.toByteArray(StandardCharsets.US_ASCII).copyInto(header, 64)
        put(header, 76, u16(records.size))
        out.write(header)
        val tableEnd = 78 + records.size * 8 + if (gap) 2 else 0
        var offset = tableEnd
        for ((index, record) in records.withIndex()) {
            out.write(u32(offset.toLong()))
            out.write(byteArrayOf(0, 0, 0, (index + 1).toByte()))
            offset += record.size
        }
        if (gap) out.write(byteArrayOf(0, 0))
        for (record in records) out.write(record)
        return out.toByteArray()
    }

    private fun palmdocHeader(
        compression: Int,
        textLength: Int,
        recordCount: Int,
        encryption: Int = 0,
        recordSize: Int = 4096,
    ): ByteArray {
        val header = ByteArray(16)
        put(header, 0, u16(compression))
        put(header, 4, u32(textLength.toLong()))
        put(header, 8, u16(recordCount))
        put(header, 10, u16(recordSize))
        put(header, 12, u16(encryption))
        return header
    }

    private fun mobiHeader(
        compression: Int,
        textLength: Int,
        recordCount: Int,
        encoding: Long = 65001L,
        version: Long = 6L,
        extraFlags: Int = 0,
        encryption: Int = 0,
        firstNonBook: Int = recordCount + 1,
        mobiType: Long = 2L,
        headerLength: Int = 232,
        drmOffset: Long = 0xFFFFFFFFL,
        drmCount: Long = 0xFFFFFFFFL,
    ): ByteArray {
        val header = ByteArray(16 + headerLength)
        put(header, 0, palmdocHeader(compression, textLength, recordCount, encryption))
        put(header, 16, "MOBI".toByteArray(StandardCharsets.US_ASCII))
        put(header, 20, u32(headerLength.toLong()))
        put(header, 24, u32(mobiType))
        put(header, 28, u32(encoding))
        put(header, 32, u32(42L))
        put(header, 36, u32(version))
        put(header, 80, u32(firstNonBook.toLong()))
        put(header, 164, u32(drmOffset))
        put(header, 168, u32(drmCount))
        if (headerLength >= 228 && header.size >= 244) put(header, 242, u16(extraFlags))
        if (headerLength >= 232 && header.size >= 248) put(header, 244, u32(0xFFFFFFFFL))
        return header
    }

    /** Encodes ASCII bytes as valid PalmDOC literals (no back-references). */
    private fun palmDocLiterals(text: String): ByteArray {
        val bytes = text.toByteArray(StandardCharsets.ISO_8859_1)
        val out = ByteArrayOutputStream()
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            when {
                value == 0 -> out.write(0)
                value <= 8 -> {
                    out.write(1)
                    out.write(value)
                }
                else -> out.write(value)
            }
        }
        return out.toByteArray()
    }

    private fun chunksOf(bytes: ByteArray, size: Int): List<ByteArray> =
        if (bytes.isEmpty()) listOf(ByteArray(0))
        else (0 until bytes.size step size).map { start ->
            bytes.copyOfRange(start, minOf(start + size, bytes.size))
        }

    private fun zlib(bytes: ByteArray): ByteArray {
        val deflater = Deflater()
        val out = ByteArrayOutputStream()
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val buffer = ByteArray(1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                out.write(buffer, 0, count)
            }
        } finally {
            deflater.end()
        }
        return out.toByteArray()
    }

    private fun write(name: String, bytes: ByteArray): File = File(folder.root, name).apply { writeBytes(bytes) }

    private fun palmDocBook(text: ByteArray, compression: Int = 1, split: Int = 4096, name: String = "book.pdb"): File {
        val chunks = chunksOf(text, split)
        val records = ArrayList<ByteArray>()
        records.add(palmdocHeader(compression, text.size, chunks.size))
        val encode = when (compression) {
            1 -> { chunk: ByteArray -> chunk }
            2 -> { chunk: ByteArray -> palmDocLiterals(String(chunk, StandardCharsets.ISO_8859_1)) }
            10 -> { chunk: ByteArray -> zlib(chunk) }
            else -> { chunk: ByteArray -> chunk }
        }
        for (chunk in chunks) records.add(encode(chunk))
        return write(name, pdb("TEXt", "REAd", records))
    }

    private fun mobiBook(
        content: ByteArray,
        compression: Int = 1,
        encoding: Long = 65001L,
        extraFlags: Int = 0,
        trailers: (Int) -> ByteArray = { ByteArray(0) },
        name: String = "book.mobi",
        version: Long = 6L,
        headerLength: Int = 232,
        encryption: Int = 0,
        drmOffset: Long = 0xFFFFFFFFL,
        drmCount: Long = 0xFFFFFFFFL,
        mobiType: Long = 2L,
    ): File {
        val chunks = chunksOf(content, 4096)
        val records = ArrayList<ByteArray>()
        records.add(
            mobiHeader(
                compression, content.size, chunks.size, encoding, version, extraFlags, encryption,
                headerLength = headerLength, drmOffset = drmOffset, drmCount = drmCount, mobiType = mobiType,
            ),
        )
        val encode = when (compression) {
            1 -> { chunk: ByteArray -> chunk }
            2 -> { chunk: ByteArray -> palmDocLiterals(String(chunk, StandardCharsets.ISO_8859_1)) }
            10 -> { chunk: ByteArray -> zlib(chunk) }
            else -> { chunk: ByteArray -> chunk }
        }
        for ((index, chunk) in chunks.withIndex()) {
            val body = encode(chunk)
            val trailer = trailers(index)
            records.add(body + trailer)
        }
        return write(name, pdb("BOOK", "MOBI", records))
    }

    @Test
    fun uncompressedPalmDocIsReadAsLinesInCp1252() {
        val text = "Café\r\nSecond line".toByteArray(Charset.forName("windows-1252"))
        assertEquals("Café\nSecond line", palmText(palmDocBook(text), "pdb"))
    }

    @Test
    fun plainPalmDocKeepsLiteralTextAndLineBreaks() {
        val text = "One line\nAnother line".toByteArray(StandardCharsets.US_ASCII)
        assertEquals("One line\nAnother line", palmText(palmDocBook(text), "pdb"))
    }

    @Test
    fun palmDocCompressionHandlesLiteralsRunsBackReferencesAndSpacePairs() {
        // "Hello " + copy 6 bytes back 6 ("Hello ") + literal run "ABC" + space pair " X".
        val compressed = ByteArrayOutputStream().apply {
            write("Hello ".toByteArray(StandardCharsets.US_ASCII))
            write(byteArrayOf(0x80.toByte(), 0x33))
            write(byteArrayOf(3))
            write("ABC".toByteArray(StandardCharsets.US_ASCII))
            write(byteArrayOf((0xC0 or 'X'.code).toByte()))
        }.toByteArray()
        val record0 = palmdocHeader(2, "Hello Hello ABC X".length, 1)
        val expected = "Hello Hello ABC X"
        val file = write("compressed.pdb", pdb("TEXt", "REAd", listOf(record0, compressed)))
        assertEquals(expected, palmText(file, "pdb"))
    }

    @Test
    fun mobiUtf8HtmlBecomesSafeTextWithoutHeadScriptsOrResources() {
        val html = """
            <html><head><title>Hidden Title</title><style>p { color: red }</style></head>
            <body>
              <h1>Heading</h1>
              <p>Hello &amp; welcome &mdash; 2 &lt; 3.</p>
              <script>alert('bad')</script>
              <p>External <a href="http://example.com/page">link</a> and
                 <img src="http://example.com/a.png" alt="pic"/>.</p>
              <!-- a comment -->
            </body></html>
        """.trimIndent()
        val file = mobiBook(html.toByteArray(StandardCharsets.UTF_8))
        val text = palmText(file, "mobi")
        assertEquals(
            "Heading\nHello & welcome — 2 < 3.\nExternal link and pic.",
            text,
        )
        assertFalse(text.contains("http"))
        assertFalse(text.contains("script"))
        assertFalse(text.contains("Hidden Title"))
    }

    @Test
    fun mobiCp1252AndSplitTextRecordsAreDecoded() {
        val html = "<p>Café first</p><p>second part</p>"
        val bytes = html.toByteArray(Charset.forName("windows-1252"))
        val file = mobiBook(bytes, encoding = 1252L, name = "cp1252.mobi")
        assertEquals("Café first\nsecond part", palmText(file, "mobi"))
    }

    @Test
    fun mobiZlibCompressionSupportsFormatPrc() {
        val text = "<p>Zlib compressed MOBI text.</p>"
        val file = mobiBook(
            text.toByteArray(StandardCharsets.UTF_8), compression = 10, name = "zlib.prc",
        )
        assertEquals("Zlib compressed MOBI text.", palmText(file, "prc"))
    }

    @Test
    fun extraTrailingDataEntriesAndMultibyteOverlapAreRemovedBeforeDecompression() {
        val text = "<p>Trailing entries removed</p>"
        val payload = palmDocLiterals(text)
        val file = mobiBook(
            text.toByteArray(StandardCharsets.UTF_8),
            compression = 2,
            extraFlags = 0x0001 or 0x0002 or 0x0004,
            trailers = { index ->
                val out = ByteArrayOutputStream()
                // Bit 0 (multibyte overlap) is closest to the text: two terminal bytes
                // and a count byte whose low bits are 2. Regular trailing entries sit
                // outside it and are stripped from the record end first.
                out.write(byteArrayOf(0x80.toByte(), 0x81.toByte(), 0x02))
                // One regular trailing entry with a large backward-varint size (131 bytes).
                val large = ByteArray(129) { (0x41 + index).toByte() }
                out.write(large)
                val total = large.size + 2
                out.write(0x80 or (total ushr 7))
                out.write(total and 0x7f)
                // Another regular trailing entry: one data byte plus its size byte (2).
                out.write(byteArrayOf('z'.code.toByte(), 0x82.toByte()))
                out.toByteArray()
            },
        )
        // The fixture above appends trailers after the compressed text, in bit order.
        assertEquals("Trailing entries removed", palmText(file, "mobi"))
        // Sanity check that the payload itself is the expected compressed text.
        assertTrue(payload.isNotEmpty())
    }

    @Test
    fun ereaderDatabaseContributesItsTextRecords() {
        val record0 = ByteArray(132)
        put(record0, 0, u16(1))
        put(record0, 6, u16(0x6240))
        put(record0, 12, u16(2))
        val file = write("ereader.pdb", pdb("PNRd", "PPrs", listOf(record0, "Reader text".toByteArray())))
        assertEquals("Reader text", palmText(file, "pdb"))
    }

    @Test(timeout = 10_000)
    fun entitySemicolonSearchIsBoundedOnLongAmpersandRuns() {
        val text = "&".repeat(1_000_000)
        val file = palmDocBook(text.toByteArray(StandardCharsets.US_ASCII), name = "ampersands.pdb")
        assertEquals(text, palmText(file, "pdb"))
    }

    @Test(timeout = 5_000)
    fun manyBlankLinesAreNormalizedIncrementally() {
        val text = "first" + "\n".repeat(PALM_MAX_TEXT_CHARS - 9) + "last"
        assertEquals(PALM_MAX_TEXT_CHARS, text.length)
        repeat(60) { assertEquals("first\nlast", normalizedLines(text)) }
    }

    @Test
    fun voidAndSelfClosingSkippedTagsDoNotHideFollowingText() {
        val html = """
            <html><body>
              <p>One</p><embed src="a.swf"><p>Two</p>
              <frame src="b.html"><p>Three</p>
              <object data="c"/><p>Four</p>
              <iframe src="d"/><p>Five</p>
              <svg/><p>Six</p>
            </body></html>
        """.trimIndent()
        val file = mobiBook(html.toByteArray(StandardCharsets.UTF_8), name = "skipped-tags.mobi")
        assertEquals("One\nTwo\nThree\nFour\nFive\nSix", palmText(file, "mobi"))
    }

    @Test
    fun mobiHeaderLengthMustFitWithinRecordZeroAfterOffset16() {
        val html = "<p>Header bound</p>".toByteArray(StandardCharsets.UTF_8)
        val header = mobiHeader(1, html.size, 1, headerLength = 232)
        assertEquals(16 + 232, header.size)
        put(header, 20, u32(240L))
        val file = write("long-header.mobi", pdb("BOOK", "MOBI", listOf(header, html)))
        assertThrows(IOException::class.java) { palmText(file, "mobi") }
    }

    @Test
    fun formatNamesAreCaseInsensitiveAndPrcAcceptsPalmDocContainer() {
        val file = palmDocBook("<p>PRC text</p>".toByteArray(), name = "old.prc")
        assertEquals("PRC text", palmText(file, "PRC"))
        assertEquals("PRC text", palmText(file, "mobi"))
    }

    @Test
    fun invalidAndUnsupportedFilesThrowIOException() {
        val valid = palmDocBook("Hello".toByteArray())
        assertThrows(IOException::class.java) { palmText(File(folder.root, "missing.pdb"), "pdb") }
        assertThrows(IOException::class.java) { palmText(valid, "epub") }
        assertThrows(IOException::class.java) { palmText(write("empty.pdb", ByteArray(0)), "pdb") }
        assertThrows(IOException::class.java) { palmText(write("short.pdb", ByteArray(20)), "pdb") }
        assertThrows(IOException::class.java) { palmText(write("not-palm.pdb", ByteArray(200) { 'x'.code.toByte() }), "pdb") }

        val zeroRecords = pdb("TEXt", "REAd", listOf(palmdocHeader(1, 0, 0))).also {
            // pdb() itself would write one record; force the record count to zero.
            put(it, 76, u16(0))
        }
        assertThrows(IOException::class.java) { palmText(write("zero.pdb", zeroRecords), "pdb") }

        val encrypted = write(
            "encrypted.mobi",
            pdb("BOOK", "MOBI", listOf(mobiHeader(1, 5, 1, encryption = 2), "Hello".toByteArray())),
        )
        assertThrows(IOException::class.java) { palmText(encrypted, "mobi") }

        val drm = mobiBook("Hello".toByteArray(), drmOffset = 100L, drmCount = 1L, name = "drm.mobi")
        assertThrows(IOException::class.java) { palmText(drm, "mobi") }

        val badCompression = write(
            "bad-compression.pdb",
            pdb("TEXt", "REAd", listOf(palmdocHeader(3, 5, 1), "Hello".toByteArray())),
        )
        assertThrows(IOException::class.java) { palmText(badCompression, "pdb") }

        val huff = write(
            "huff.mobi",
            pdb("BOOK", "MOBI", listOf(mobiHeader(17480, 5, 1), "Hello".toByteArray())),
        )
        assertThrows(IOException::class.java) { palmText(huff, "mobi") }

        val badEncoding = mobiBook("Hello".toByteArray(), encoding = 999L, name = "bad-encoding.mobi")
        assertThrows(IOException::class.java) { palmText(badEncoding, "mobi") }

        val kf8 = mobiBook("<p>Hello</p>".toByteArray(), version = 8L, name = "kf8.mobi")
        assertThrows(IOException::class.java) { palmText(kf8, "mobi") }

        val badType = mobiBook("Hello".toByteArray(), mobiType = 4L, name = "bad-type.mobi")
        assertThrows(IOException::class.java) { palmText(badType, "mobi") }

        val badHeader = write(
            "bad-header.mobi",
            pdb("BOOK", "MOBI", listOf(mobiHeader(1, 5, 1, headerLength = 232).also { put(it, 20, u32(4000L)) }, "Hello".toByteArray())),
        )
        assertThrows(IOException::class.java) { palmText(badHeader, "mobi") }

        val truncated = write(
            "truncated.pdb",
            pdb("TEXt", "REAd", listOf(palmdocHeader(1, 50, 1), "short".toByteArray())),
        )
        assertThrows(IOException::class.java) { palmText(truncated, "pdb") }

        val badBackReference = write(
            "bad-ref.pdb",
            pdb("TEXt", "REAd", listOf(palmdocHeader(2, 3, 1), byteArrayOf(0x80.toByte(), 0x00))),
        )
        assertThrows(IOException::class.java) { palmText(badBackReference, "pdb") }

        val truncatedRun = write(
            "bad-run.pdb",
            pdb("TEXt", "REAd", listOf(palmdocHeader(2, 3, 1), byteArrayOf(5, 'a'.code.toByte()))),
        )
        assertThrows(IOException::class.java) { palmText(truncatedRun, "pdb") }

        val tooLargeDeclared = write(
            "too-large.pdb",
            pdb("TEXt", "REAd", listOf(palmdocHeader(1, 4 * PALM_MAX_TEXT_CHARS + 1, 1), "Hello".toByteArray())),
        )
        assertThrows(IOException::class.java) { palmText(tooLargeDeclared, "pdb") }

        val noText = write(
            "no-text.pdb",
            pdb("TEXt", "REAd", listOf(palmdocHeader(1, 0, 1), ByteArray(0))),
        )
        assertThrows(IOException::class.java) { palmText(noText, "pdb") }

        val markupOnly = mobiBook("<html><head><title>T</title></head><body>  </body></html>".toByteArray(), name = "markup-only.mobi")
        assertThrows(IOException::class.java) { palmText(markupOnly, "mobi") }
    }

    @Test
    fun outputIsBoundedToFourMiCharacters() {
        val text = "a".repeat(PALM_MAX_TEXT_CHARS + 1).toByteArray(StandardCharsets.US_ASCII)
        val file = palmDocBook(text, name = "too-many-chars.pdb")
        assertThrows(IOException::class.java) { palmText(file, "pdb") }
    }
}
