package org.evsyukov.perigee.library

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChmInputTest {
    @Test fun generatedReadingCopiesPreservePassages() {
        val html = passages("chm").joinToString("") { "<p>$it</p>" }.toByteArray()
        val (data, entries) = dataAndEntries(listOf("/book.html" to html))
        checkReadingCopy(tempFile("book.chm", buildChm(data, entries)), "chm")
    }

    private data class Entry(val name: String, val space: Int, val start: Long, val length: Long)

    private fun tempFile(name: String, bytes: ByteArray): File {
        val directory = File(System.getProperty("java.io.tmpdir"), "perigee-chm-test-${System.nanoTime()}")
        directory.mkdirs()
        val file = File(directory, name)
        file.writeBytes(bytes)
        file.deleteOnExit()
        directory.deleteOnExit()
        return file
    }

    private fun le32(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xff).toInt())
        out.write(((value ushr 8) and 0xff).toInt())
        out.write(((value ushr 16) and 0xff).toInt())
        out.write(((value ushr 24) and 0xff).toInt())
    }

    private fun le32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = (value and 0xff).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xff).toByte()
        buffer[offset + 2] = ((value ushr 16) and 0xff).toByte()
        buffer[offset + 3] = ((value ushr 24) and 0xff).toByte()
    }

    private fun le64(buffer: ByteArray, offset: Int, value: Long) {
        le32(buffer, offset, value and 0xffffffffL)
        le32(buffer, offset + 4, (value ushr 32) and 0xffffffffL)
    }

    private fun cword(value: Long): ByteArray {
        require(value >= 0)
        val groups = ArrayList<Int>()
        var rest = value
        do {
            groups.add((rest and 0x7f).toInt())
            rest = rest ushr 7
        } while (rest > 0)
        groups.reverse()
        return ByteArray(groups.size) { index ->
            (groups[index] or (if (index < groups.size - 1) 0x80 else 0)).toByte()
        }
    }

    private fun buildChm(dataSection: ByteArray, entries: List<Entry>): ByteArray {
        val blockLength = 4096
        val dirOffset = 0x60
        val body = ByteArrayOutputStream()
        for (entry in entries.sortedBy { it.name.lowercase() }) {
            val name = entry.name.toByteArray(StandardCharsets.UTF_8)
            body.write(cword(name.size.toLong()))
            body.write(name)
            body.write(cword(entry.space.toLong()))
            body.write(cword(entry.start))
            body.write(cword(entry.length))
        }
        val entryBytes = body.toByteArray()
        val freeSpace = blockLength - 0x14 - entryBytes.size
        require(freeSpace >= 0) { "test directory does not fit in one block" }
        val block = ByteArray(blockLength)
        "PMGL".toByteArray(StandardCharsets.US_ASCII).copyInto(block, 0)
        le32(block, 4, freeSpace.toLong())
        le32(block, 8, 0)
        le32(block, 0x0c, -1)
        le32(block, 0x10, -1)
        entryBytes.copyInto(block, 0x14)

        val itsp = ByteArray(0x54)
        "ITSP".toByteArray(StandardCharsets.US_ASCII).copyInto(itsp, 0)
        le32(itsp, 4, 1)
        le32(itsp, 8, 0x54)
        le32(itsp, 0x10, blockLength.toLong())
        le32(itsp, 0x1c, -1)
        le32(itsp, 0x20, 0)
        le32(itsp, 0x28, 1)

        val dirLength = itsp.size + block.size
        val dataOffset = dirOffset + dirLength
        val file = ByteArray(dataOffset + dataSection.size)
        "ITSF".toByteArray(StandardCharsets.US_ASCII).copyInto(file, 0)
        le32(file, 4, 3)
        le32(file, 8, 0x60)
        le32(file, 0x0c, 1)
        le64(file, 0x48, dirOffset.toLong())
        le64(file, 0x50, dirLength.toLong())
        le64(file, 0x58, dataOffset.toLong())
        itsp.copyInto(file, dirOffset)
        block.copyInto(file, dirOffset + itsp.size)
        dataSection.copyInto(file, dataOffset)
        return file
    }

    private fun dataAndEntries(items: List<Pair<String, ByteArray>>, space: Int = 0): Pair<ByteArray, List<Entry>> {
        val out = ByteArrayOutputStream()
        val entries = ArrayList<Entry>()
        for ((name, bytes) in items) {
            val start = out.size().toLong()
            out.write(bytes)
            entries.add(Entry(name, space, start, bytes.size.toLong()))
        }
        return out.toByteArray() to entries
    }

    @Test
    fun uncompressedBookIsReadInTocOrderWithHtmlReducedToText() {
        val first = (
            "<html><head><title>Site title</title><style>body { color: red; }</style>" +
                "<script>alert('not text')</script></head><body>" +
                "<h1>First chapter</h1><p>Alpha &amp; beta &mdash; 4 &lt; 5.</p>" +
                "<p>Second line<br>with break.</p>" +
                "<a href=\"https://example.invalid/page\">Link text</a></body></html>"
            ).toByteArray(StandardCharsets.UTF_8)
        val second = (
            "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1252\">" +
                "</head><body><p>Caf\u00e9 na\u00efve.</p></body></html>"
            ).toByteArray(Charset.forName("windows-1252"))
        val toc = """
            <html><body><ul>
            <li><object type="text/sitemap">
              <param name="Name" value="Second chapter">
              <param name="Local" value="ch2.html">
            </object>
            <li><object type="text/sitemap">
              <param name="Name" value="First chapter">
              <param name="Local" value="ch1.html">
            </object>
            <li><object type="text/sitemap">
              <param name="Name" value="Remote">
              <param name="Local" value="https://example.invalid/remote.html">
            </object>
            </ul></body></html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val (data, entries) = dataAndEntries(
            listOf(
                "ch1.html" to first,
                "ch2.html" to second,
                "toc.hhc" to toc,
                "style.css" to "body { color: red; }".toByteArray(),
                "image.png" to ByteArray(16) { 0x55 },
            ),
        )
        // Entry names in real CHM directories start with a slash; our reader accepts both forms.
        val rooted = entries.map { it.copy(name = "/${it.name.trimStart('/')}") }
        val file = tempFile("plain.chm", buildChm(data, rooted))

        val text = chmText(file)

        assertEquals(
            "Second chapter\n\nCaf\u00e9 na\u00efve.\n\nFirst chapter\n\n" +
                "Alpha & beta \u2014 4 < 5.\n\nSecond line\nwith break.\nLink text",
            text,
        )
        assertFalse(text.contains("not text"))
        assertFalse(text.contains("color: red"))
        assertFalse(text.contains("example.invalid"))
        assertFalse(text.contains("Site title"))
    }

    @Test
    fun neverReturnAPartialBookAtTheOutputLimit() {
        val data = "a".repeat(1024 * 1024).toByteArray()
        val entries = (1..5).map { Entry("/chapter$it.html", 0, 0, data.size.toLong()) }
        assertIOException { chmText(tempFile("too-long.chm", buildChm(data, entries))) }
    }

    @Test
    fun htmlWithoutTocFallsBackToNaturalPathOrder() {
        val page = { title: String -> "<html><body><p>$title</p></body></html>".toByteArray() }
        val (data, entries) = dataAndEntries(
            listOf(
                "/chapter10.html" to page("Ten"),
                "/chapter2.html" to page("Two"),
            ),
        )
        val file = tempFile("natural.chm", buildChm(data, entries))

        assertEquals("Two\n\nTen", chmText(file))
    }

    @Test
    fun lzxCompressedTopicIsDecompressedOffline() {
        val compressedContent = Base64.getDecoder().decode(
            LZX_CONTENT_BASE64.filterNot { it.isWhitespace() }
        )
        assertEquals(2230, compressedContent.size)

        val resetTable = ByteArray(48)
        le32(resetTable, 0, 2)
        le32(resetTable, 4, 1)
        le32(resetTable, 8, 8)
        le32(resetTable, 0x0c, 40)
        le64(resetTable, 0x10, 15180)
        le64(resetTable, 0x18, 2230)
        le64(resetTable, 0x20, 32768)
        le64(resetTable, 0x28, 0)

        val control = ByteArray(28)
        le32(control, 0, 28)
        "LZXC".toByteArray(StandardCharsets.US_ASCII).copyInto(control, 4)
        le32(control, 8, 2)
        le32(control, 0x0c, 2)
        le32(control, 0x10, 2)
        le32(control, 0x14, 1)

        val data = ByteArray(resetTable.size + control.size + compressedContent.size)
        resetTable.copyInto(data, 0)
        control.copyInto(data, resetTable.size)
        compressedContent.copyInto(data, resetTable.size + control.size)
        val entries = listOf(
            Entry("::DataSpace/Storage/MSCompressed/Transform/{7FC28940-9D31-11D0-9B27-00A0C91E9C7C}/InstanceData/ResetTable", 0, 0, resetTable.size.toLong()),
            Entry("::DataSpace/Storage/MSCompressed/ControlData", 0, resetTable.size.toLong(), control.size.toLong()),
            Entry("::DataSpace/Storage/MSCompressed/Content", 0, (resetTable.size + control.size).toLong(), compressedContent.size.toLong()),
            Entry("/toc-generated.hhc", 1, 0, 271),
            Entry("/start.htm", 1, 542, 446),
        )
        val file = tempFile("lzx.chm", buildChm(data, entries))

        val text = chmText(file)

        assertEquals(
            "Help content\n\nThis is a broken link. It will generate a warning message",
            text,
        )
    }

    @Test
    fun malformedAndUnsupportedFilesThrowIOException() {
        assertIOException { chmText(tempFile("not.chm", "not a chm".toByteArray())) }

        val (data, entries) = dataAndEntries(listOf("/page.html" to "<p>Hi</p>".toByteArray()))
        val valid = buildChm(data, entries)
        val broken = valid.copyOf()
        "NOPE".toByteArray(StandardCharsets.US_ASCII).copyInto(broken, 0)
        assertIOException { chmText(tempFile("broken.chm", broken)) }

        val truncated = valid.copyOf(valid.size - 5)
        assertIOException { chmText(tempFile("truncated.chm", truncated)) }

        val noTopics = buildChm(
            ByteArray(4),
            listOf(Entry("/readme.txt", 0, 0, 2), Entry("/style.css", 0, 2, 2)),
        )
        assertIOException { chmText(tempFile("notopics.chm", noTopics)) }

        val oversized = File(File(requireNotNull(System.getProperty("java.io.tmpdir"))), "perigee-chm-oversized-${System.nanoTime()}.chm")
        try {
            RandomAccessFile(oversized, "rw").use { it.setLength(4L * 1024 * 1024 + 1) }
            assertIOException { chmText(oversized) }
        } finally {
            oversized.delete()
        }
    }

    private fun assertIOException(block: () -> Unit) {
        try {
            block()
        } catch (_: IOException) {
            return
        }
        throw AssertionError("expected IOException")
    }

    @Test
    fun entityLookupScansBoundedMarkup() {
        val repeated = "&".repeat(800_000)
        val html = "<html><body><p>$repeated;</p></body></html>".toByteArray()
        val (data, entries) = dataAndEntries(listOf("/page.html" to html))
        val file = tempFile("entity-scan.chm", buildChm(data, entries))
        val start = System.nanoTime()
        val text = chmText(file)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("entity scan took ${elapsedMs}ms", elapsedMs < 2_000)
        assertTrue(text.length >= 800_000)
    }

    @Test
    fun unmatchedObjectTocMarkupIsLinear() {
        val toc = "<object>".repeat(5_000).toByteArray()
        val (data, entries) = dataAndEntries(
            listOf("/page.html" to "<p>Body</p>".toByteArray(), "/toc.hhc" to toc),
        )
        val file = tempFile("open-object-toc.chm", buildChm(data, entries))
        val start = System.nanoTime()
        val text = chmText(file)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals("Body", text)
        assertTrue("unmatched object TOC took ${elapsedMs}ms", elapsedMs < 1_000)
    }

    @Test
    fun unmatchedParamTocMarkupIsLinear() {
        val toc = ("<object>" + "<param ".repeat(20_000) + "</object>").toByteArray()
        val (data, entries) = dataAndEntries(
            listOf("/page.html" to "<p>Body</p>".toByteArray(), "/toc.hhc" to toc),
        )
        val file = tempFile("open-param-toc.chm", buildChm(data, entries))
        val start = System.nanoTime()
        val text = chmText(file)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals("Body", text)
        assertTrue("unmatched param TOC took ${elapsedMs}ms", elapsedMs < 1_000)
    }

    @Test
    fun cumulativeTocReadsAreBounded() {
        val data = ByteArray(3_000_000)
        "<p>Body</p>".toByteArray().copyInto(data)
        val entries = ArrayList<Entry>()
        for (i in 0 until 24) entries.add(Entry("/toc$i.hhc", 0, 0, data.size.toLong()))
        entries.add(Entry("/page.html", 0, 0, 11))
        val file = tempFile("toc-budget.chm", buildChm(data, entries))
        assertIOException { chmText(file) }
    }

    @Test
    fun unreadableTocIsNotSilentlySkipped() {
        val (data, entries) = dataAndEntries(listOf("/page.html" to "<p>Body</p>".toByteArray()))
        val file = tempFile("bad-toc.chm", buildChm(data, entries + Entry("/toc.hhc", 0, 999_999, 10)))
        assertIOException { chmText(file) }
    }

    @Test
    fun manyLinesAreNormalizedWithoutPerLineRegex() {
        val lines = 800_000
        val html = buildString {
            append("<html><body>")
            repeat(lines) { append("a<br>") }
            append("</body></html>")
        }
        val (data, entries) = dataAndEntries(listOf("/page.html" to html.toByteArray()))
        val file = tempFile("many-lines.chm", buildChm(data, entries))
        val start = System.nanoTime()
        val text = chmText(file)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals(1_599_999, text.length)
        assertTrue("line normalization took ${elapsedMs}ms", elapsedMs < 1_500)
    }

    @Test
    fun lzxMatchCannotReferenceHistoryBeforeReset() {
        val bits = LzxBits()
        emitLzxHeader(bits, type = 1, length = 2, includeStreamHeader = true)
        val mainLow = IntArray(256)
        val mainHigh = IntArray(240).also { it[0] = 1 } // symbol 256: match length 2, slot 0
        emitTrees(bits, mainLow, mainHigh, IntArray(249))
        bits.value(0, 1)
        val compressed = bits.bytes()
        val file = compressedChmFile(
            compressed,
            resetTable(1, 2, compressed.size.toLong(), 2, longArrayOf(0)),
            control(1, 1, 1),
            listOf(Entry("/page.html", 1, 0, 2)),
            "history.chm",
        )
        assertIOException { chmText(file) }
    }

    @Test
    fun lzxMatchCannotExtendPastCurrentRun() {
        val bits = LzxBits()
        emitLzxHeader(bits, type = 1, length = 8, includeStreamHeader = true)
        val mainLow = IntArray(256).also { it[65] = 1 } // literal 'A'
        val mainHigh = IntArray(240).also { it[3] = 1 } // symbol 259: match length 5, slot 0
        emitTrees(bits, mainLow, mainHigh, IntArray(249))
        bits.value(0, 1) // 'A' (code 0)
        bits.value(1, 1) // match (code 1)
        val compressed = bits.bytes()
        val file = compressedChmFile(
            compressed,
            resetTable(1, 4, compressed.size.toLong(), 4, longArrayOf(0)),
            control(1, 1, 1),
            listOf(Entry("/page.html", 1, 0, 4)),
            "match-run.chm",
        )
        assertIOException { chmText(file) }
    }

    @Test
    fun lzxRejectsCompressedStreamThatConsumesEofZeroPadding() {
        val bits = LzxBits()
        emitLzxHeader(bits, type = 1, length = 4, includeStreamHeader = true)
        val mainLow = IntArray(256).also { it[65] = 1 } // literal 'A'
        emitTrees(bits, mainLow, IntArray(240), IntArray(249))
        val treeBits = bits.count
        repeat(4) { bits.value(0, 1) }
        val full = bits.bytes()
        val keepBytes = (((treeBits + 15) / 16) * 2).toInt()
        assertTrue(bits.count > keepBytes * 8L)
        val truncated = full.copyOf(keepBytes)
        val file = compressedChmFile(
            compressed = truncated,
            reset = resetTable(1, 4, truncated.size.toLong(), 4, longArrayOf(0)),
            control = control(1, 1, 1),
            topics = listOf(Entry("/page.html", 1, 0, 4)),
            name = "eof-padding.chm",
        )
        assertIOException { chmText(file) }
    }

    @Test
    fun repeatedBlockDecompressionIsBounded() {
        val blockLength = 32_768
        val blockCount = 120
        val tocCount = 162
        val uncompressed = ByteArray(blockCount * blockLength)
        "<p>Body</p>".toByteArray().copyInto(uncompressed)
        val compressed = ByteArray(blockCount * (16 + blockLength))
        val offsets = LongArray(blockCount)
        for (block in 0 until blockCount) {
            offsets[block] = (block * (16 + blockLength)).toLong()
            val blockBytes = type3Block(
                includeStreamHeader = block == 0,
                length = blockLength,
                raw = uncompressed.copyOfRange(block * blockLength, (block + 1) * blockLength),
            )
            assertEquals(16 + blockLength, blockBytes.size)
            blockBytes.copyInto(compressed, block * (16 + blockLength))
        }
        val topics = ArrayList<Entry>()
        topics.add(Entry("/page.html", 1, 0, 11))
        for (i in 0 until tocCount) {
            val slot = i % 9
            val block = if (slot == 0) blockCount - 1 else slot - 1
            topics.add(Entry("/t${i.toString().padStart(3, '0')}.hhc", 1, (block * blockLength).toLong(), 1))
        }
        val file = compressedChmFile(
            compressed,
            resetTable(
                blockCount,
                uncompressed.size.toLong(),
                compressed.size.toLong(),
                blockLength,
                offsets,
            ),
            control(rawReset = 128, rawWindow = 2, windowsPerReset = 1),
            topics,
            "repeat-decompress.chm",
        )
        assertIOException { chmText(file) }
    }

    private fun compressedChmFile(
        compressed: ByteArray,
        reset: ByteArray,
        control: ByteArray,
        topics: List<Entry>,
        name: String,
    ): File {
        val data = ByteArray(reset.size + control.size + compressed.size)
        reset.copyInto(data, 0)
        control.copyInto(data, reset.size)
        compressed.copyInto(data, reset.size + control.size)
        val entries = ArrayList<Entry>()
        entries.add(
            Entry(
                "::DataSpace/Storage/MSCompressed/Transform/{7FC28940-9D31-11D0-9B27-00A0C91E9C7C}/InstanceData/ResetTable",
                0,
                0,
                reset.size.toLong(),
            ),
        )
        entries.add(Entry("::DataSpace/Storage/MSCompressed/ControlData", 0, reset.size.toLong(), control.size.toLong()))
        entries.add(
            Entry(
                "::DataSpace/Storage/MSCompressed/Content",
                0,
                (reset.size + control.size).toLong(),
                compressed.size.toLong(),
            ),
        )
        entries.addAll(topics)
        return tempFile(name, buildChm(data, entries))
    }

    private fun resetTable(
        blockCount: Int,
        uncompressedLength: Long,
        compressedLength: Long,
        blockSize: Int,
        offsets: LongArray,
    ): ByteArray {
        val table = ByteArray(0x28 + blockCount * 8)
        le32(table, 0, 2)
        le32(table, 4, blockCount.toLong())
        le32(table, 8, 8)
        le32(table, 0x0c, 0x28)
        le64(table, 0x10, uncompressedLength)
        le64(table, 0x18, compressedLength)
        le64(table, 0x20, blockSize.toLong())
        for (i in 0 until blockCount) le64(table, 0x28 + i * 8, offsets[i])
        return table
    }

    private fun control(rawReset: Long, rawWindow: Long, windowsPerReset: Long): ByteArray {
        val control = ByteArray(28)
        le32(control, 0, 28)
        "LZXC".toByteArray(StandardCharsets.US_ASCII).copyInto(control, 4)
        le32(control, 8, 2)
        le32(control, 0x0c, rawReset)
        le32(control, 0x10, rawWindow)
        le32(control, 0x14, windowsPerReset)
        return control
    }

    private class LzxBits {
        private val words = ArrayList<Int>()
        private var current = 0
        private var filled = 0
        var count = 0L
            private set

        fun bit(value: Int) {
            current = (current shl 1) or (value and 1)
            filled++
            count++
            if (filled == 16) {
                words.add(current)
                current = 0
                filled = 0
            }
        }

        fun value(value: Long, bits: Int) {
            for (shift in bits - 1 downTo 0) bit(((value ushr shift) and 1L).toInt())
        }

        fun bytes(): ByteArray {
            if (filled > 0) {
                words.add(current shl (16 - filled))
                current = 0
                filled = 0
            }
            val out = ByteArray(words.size * 2)
            for (index in words.indices) {
                val word = words[index]
                out[index * 2] = (word and 0xff).toByte()
                out[index * 2 + 1] = ((word ushr 8) and 0xff).toByte()
            }
            return out
        }
    }

    private fun emitLzxHeader(bits: LzxBits, type: Int, length: Int, includeStreamHeader: Boolean) {
        if (includeStreamHeader) bits.bit(0)
        bits.value(type.toLong(), 3)
        bits.value((length ushr 8).toLong(), 16)
        bits.value((length and 0xff).toLong(), 8)
    }

    private fun emitTrees(bits: LzxBits, mainLow: IntArray, mainHigh: IntArray, lengthTree: IntArray) {
        emitLengths(bits, mainLow)
        emitLengths(bits, mainHigh)
        emitLengths(bits, lengthTree)
    }

    private fun emitPreTree(bits: LzxBits) {
        val lengths = IntArray(20)
        lengths[0] = 2
        lengths[16] = 2
        lengths[17] = 2
        lengths[18] = 2
        for (value in lengths) bits.value(value.toLong(), 4)
    }

    private fun emitLengths(bits: LzxBits, values: IntArray) {
        emitPreTree(bits)
        var i = 0
        while (i < values.size) {
            if (values[i] == 0) {
                var end = i
                while (end < values.size && values[end] == 0) end++
                var remaining = end - i
                while (remaining > 0) {
                    when {
                        remaining >= 20 -> {
                            val run = minOf(remaining, 51)
                            bits.value(3, 2) // symbol 18
                            bits.value((run - 20).toLong(), 5)
                            remaining -= run
                        }
                        remaining >= 4 -> {
                            val run = minOf(remaining, 19)
                            bits.value(2, 2) // symbol 17
                            bits.value((run - 4).toLong(), 4)
                            remaining -= run
                        }
                        else -> {
                            bits.value(0, 2) // symbol 0
                            remaining--
                        }
                    }
                }
                i = end
            } else {
                val code = (17 - values[i]) % 17
                require(code == 16) { "only length 1 is encoded in tests" }
                bits.value(1, 2) // symbol 16
                i++
            }
        }
    }

    private fun type3Block(includeStreamHeader: Boolean, length: Int, raw: ByteArray): ByteArray {
        val bits = LzxBits()
        emitLzxHeader(bits, type = 3, length = length, includeStreamHeader = includeStreamHeader)
        val header = bits.bytes()
        assertEquals(4, header.size)
        val out = ByteArray(16 + raw.size)
        header.copyInto(out, 0)
        for (index in 0 until 3) le32(out, 4 + index * 4, 1)
        raw.copyInto(out, 16)
        return out
    }

    private companion object {
        // MSCompressed/Content from the public chmProcessor WarningBrokenLink.chm fixture
        // (a real LZX-compressed CHM). Its /start.htm lives at uncompressed offset 542, length 446.
        val LZX_CONTENT_BASE64 = """
CCAFAHEUAMADADUxAGYAAP9P79sae1JhiaW2JK15rJJvl4tdNNM2t0ZBykpLEjdmq41dmxjv25JcN1w33TCBLNpqIiV6i6JU13Ut
CrrpEApaVAAgIwBWMwBYhwXl3D/fd9/Fpejdzla3IBI+Cc+AZNaWytQxsE1QjRZK0lqXTGKhxiTJS2EUYqTMfM0IJA8CQ4AEeRY/
RHhiBASQQEBEfFj/ACAAAAQAAIqBqD3rMXhBTJpBv2u1sHzXV7Zdf8n2e2PdjInKcD85UZ5yFM/oT9Mt1MlD3UI7M5UHp8Ypb9hv
chP8OG6ZT2Tbrcyfm5zDFjrS9YbGFIVlB56K3hw11PM0Isp4M/wpbGxxbqJvgx465I0zG6pbHG6n1hFZqHtONlWLZzXllWKhcQwc
Pqpjq5vbm+OHwqudbMXB+9QZHFPp3Y57qXI43ne0mKdDthv44wke1TgrxRAia2N5qkuNx2r0H54Z8cnmqufOp7adU39MzxhYq/HG
vlJov+lFpLwMzmvcUfN5uz9SMN86jNZiV8fiprl93trvZV8vzZRPLpUaXW+arQk/Xmv3zkKxBdGlp2Mjmednm7ZEtdvsu8pTjf4+
IzSKkxgfc6rcdGccAtHIyFR36dtOyr8i73rHf45D+D+Rd8L51my6ItPxqtWESvLs9Oit+qmhn6+Oa5onhRZFXdotFZnL/zkaGC01
VkfumDRXlcUQIozlz9hpXsvvJwKSVqp5r2eRfvPQpx+9Ge3S6duc8efVyVrZsY+yjBaNqJRQwMDuKX1EpWLp14d+Z984CtBSvML6
zHukTXio+OAS513yXo3+M+8xZizivBQDh5KXL2mLco340dU2GeESpGZl2hfzlOp728tJJPqukdMTKp64oMRxVAk9S+QfItkMWdQ2
+wDMAAB+AI+Yx9+5jnmb2zcYhCuN01vBMvi+aA4ul43isDgxY5gykB7XV7Mbq/5W8Vo/c8RQ6jJoSqF4GbBexxrLs/InqzXFzl4O
NHbnjYcs0RuYXJGbODyg0UPIIcnPy0glZcUhhqL99EZmfOQh5dCT5yelSpUoi8VIIeV5iEZKtS8hhlT5VYyLAv7NaPvzcsnyvhgY
3pWHYqSI+x9ipNz7YmKo3R9ipPDyP8SRMO+LiSHVwy8EKTILYRMtCjkS0a0YEHKzmHsRFdJesJH49PLmInnIYMQ/Ly5E0XDP8u/F
+8kXbSfAiiS5KB/Sjqb8RV2T0gS7T4RdnKR+mBw6N/FOJ1GDsQqyBqsXXELVQpeQtZA59BbyhM6FwCG3ITFobohMylsyE3B5KfIO
oVOsHlPEm/OCQvUYmwH1mzalil9UhQSLrCeg66hBh6HPcksQZjejXSQUSrp5ZUXoTJHehHmcyisSalrhRM4iUhMSfqJFdaaknJRX
086LpE1QztMs0moCRFdukZ0Jief2FuKZkXppcWeeFskzCYrT1kV7JqSfOlmjfqThdFad70UaJ5hAV7NI67SSHEovl55IQYmvnelF
IieqoX1YJPQUGtq4RaenElH9Lcg/paJFHl94hxAXgDHFwuzG+K49qzOA/7bFw0PhFpAhct/Cx8FtCR9yiKYYyCGYYiGHYoqGHIgp
GHIhpmLIh5iKIRxiKYZyiKYYyCGYYiGHYoqGHI8pF3IxyaJuSOrAW6K69hasLr6F5Qu3ED/Rfj83/FPh++nbDqWJMUMumFUIjhoA
Awy7lSozS12ZFYunTsGDyK5tMNdSLmtVUK5aLFsuu7UqQVpgKVeF5qtes0qpb8SxO78/MuVskOnROCs5fCJ1Vq2jtypUb91qdFzF
Qq6Cd9eu6HUFa69ecWNTq4Vrr1+x41PLO6CDBYsXyVodJcOGxowcLXacFSvatou1HJUGBBInjrU7Vo8dihUuPyU70pPOCi074Zb9
cIExaoSaHZXNo8rEZxdiR0y0aExCaYfBtLf6rLZIloOtr7VAP7M+v6yXXw84mOWx88P8xB3Ldk9muSeGHBfCqVuDaFu3eaOO0m/f
J4qPo+utDntzwfqo5eUbePYKoZ0HX/XXHPjnCsXR/Uu9/PtIxR6hoTx1G3dgjKgWlTtXy1yrO/7NnUuDH11ezRBbLvuHyyOwXboW
NrChM1a2p+cPLy87XNm1hYSPuOyz+fLXdd1B+u5q3bjrF+/+jYfevHm99uuq2PgFVy6CcQR6E6MwXr1Gt3co3Ls8Jst39uUi+335
YcJvIczZN+Le/B5tC9tHhfwAj/ynz//TUmL89iRNcGUKNYyEC4aePcGFatSzO0HoI0HOhHbnXViKFg0Xz5+w7A36OAIOjUaGEvdZ
wwwZSlWOpEsv3aXNmI0ebhxIkzuOhg0fR6lTc/EekyFDnhjIJR3IlZFqyRs1uLNp08mR9Onl6JUqXEj/rpBbe+6zk5Z61Z3fviPI
Vi1sq/WyqlqKOV29yxz6+6o5YcXdHLNmhshACi6ktXJHWlw7I66tntHW18+oayvo5NU2dAILKjp9/R0dwoaSjmLFeoTC7rA0CBCs
6USW9nQaO4s6lS2jH7NmqSOBgUhdqxaPVaPHvqsRXy3vhBaWdTp7Sj9p01tHtWreI0/C7xDouxI/susYOd0+VM0/FFa6sq6q9AfP
9XNmqiBSv1i+tHL/S7idf5Rsr6He3ckUI/318F//3pQvo2GRnqRNAm/9uex1aiWzsq1sgfT62AwAgHP2a2um5spP2Tm+hClozWxl
+tsKYiifE+/uViBBJp9/Iya1WJLj1wvB/I+Nye+/KKHXkLfE33XCBPakCAhPJ8Z7ZZNhsXVnDTcFVVQf/8G5yTuv7/v1l3V1ya9j
rI+R3/C/SgAITf2ATIAliIIQANoAAAAAAAAAANwOmrn2BMu1/yzsuuK67Qse2/l/oL0AAG0AAAAAAD4Ax//YziQnk9lcP/7+d6v2
01Ni9hIZZrEFAAAAAAAAAAC0AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAeAAAIA==
        """.trimIndent()
    }
}
