package org.evsyukov.perigee.library

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Standalone JVM tests for [officeText]: DOCX, ODT and legacy binary DOC extraction without
 * crengine, Android classes or external resources. Fixtures are generated in the test.
 */
class OfficeInputTest {
    @Test fun generatedReadingCopiesPreservePassages() {
        val word = passages("docx").joinToString("") { "<w:p><w:r><w:t>$it</w:t></w:r></w:p>" }
        val writer = passages("odt").joinToString("") { "<text:p>$it</text:p>" }
        checkReadingCopy(file("test.doc", doc(listOf(DocPiece(passages("doc").joinToString("\r"))))), "doc")
        checkReadingCopy(file("test.docx", docx("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$word</w:body></w:document>""")), "docx")
        checkReadingCopy(file("test.odt", odt("""<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:text>$writer</office:text></office:body></office:document-content>""")), "odt")
    }

    private val dir: File = File(
        System.getProperty("java.io.tmpdir"),
        "perigee-office-input-${System.nanoTime()}",
    ).apply { mkdirs() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun file(name: String, bytes: ByteArray): File =
        File(dir, name).apply { writeBytes(bytes) }

    private fun textFile(name: String, text: String): File =
        file(name, text.toByteArray(StandardCharsets.UTF_8))

    // -----------------------------------------------------------------------------------------
    // Fixture builders

    private fun writeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun put16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun put32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun zipBytes(
        entries: List<Pair<String, ByteArray>>,
        mimetype: ByteArray? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            if (mimetype != null) {
                val entry = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetype.size.toLong()
                    compressedSize = mimetype.size.toLong()
                    crc = CRC32().apply { update(mimetype) }.value
                }
                zip.putNextEntry(entry)
                zip.write(mimetype)
                zip.closeEntry()
            }
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun docx(
        document: String,
        relTarget: String = "word/document.xml",
        extra: List<Pair<String, ByteArray>> = emptyList(),
    ): ByteArray {
        val contentTypes = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
            </Types>
        """.trimIndent()
        val rels = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="$relTarget"/>
            </Relationships>
        """.trimIndent()
        val documentPath = if (relTarget == "word/document.xml") relTarget else relTarget
        val parts = ArrayList<Pair<String, ByteArray>>()
        parts.add("[Content_Types].xml" to contentTypes.toByteArray())
        parts.add("_rels/.rels" to rels.toByteArray())
        if (relTarget == "word/document.xml") {
            parts.add(relTarget to document.toByteArray())
        } else {
            parts.add(documentPath to document.toByteArray())
        }
        parts.addAll(extra)
        return zipBytes(parts)
    }

    private fun odt(content: String, mimetype: String = "application/vnd.oasis.opendocument.text"): ByteArray =
        zipBytes(
            listOf("content.xml" to content.toByteArray()),
            mimetype = mimetype.toByteArray(StandardCharsets.UTF_8),
        )

    private fun odtDocument(body: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <office:document-content
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">
          <office:body><office:text>$body</office:text></office:body>
        </office:document-content>
    """.trimIndent()

    private fun storedZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    compressedSize = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun findBytes(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private data class DocPiece(
        val text: String,
        val compressed: Boolean = true,
        val charset: Charset? = null,
        val repeats: Int = 1,
    )

    private fun doc(
        pieces: List<DocPiece>,
        tableName: String = "1Table",
        flagsExtra: Int = 0,
        padRegular: Boolean = false,
        lid: Int = 0,
    ): ByteArray {
        val wordData = ByteArrayOutputStream()
        val textStart = 1024
        wordData.write(ByteArray(textStart))
        val cps = ArrayList<Int>()
        cps.add(0)
        val fcValues = ArrayList<Int>()
        var cp = 0
        for (piece in pieces) {
            val bytes = if (piece.compressed) {
                piece.text.toByteArray(piece.charset ?: Charset.forName("windows-1252"))
            } else {
                piece.text.toByteArray(StandardCharsets.UTF_16LE)
            }
            val offset = wordData.size()
            wordData.write(bytes)
            val fcValue = if (piece.compressed) 0x40000000 or (offset * 2) else offset
            repeat(piece.repeats) {
                fcValues.add(fcValue)
                cp += piece.text.length
                cps.add(cp)
            }
        }
        val plcSize = 4 * cps.size + 8 * fcValues.size
        val clx = ByteArrayOutputStream()
        clx.write(2)
        writeInt(clx, plcSize)
        for (c in cps) writeInt(clx, c)
        for (fc in fcValues) {
            clx.write(0)
            clx.write(0)
            writeInt(clx, fc)
            clx.write(0)
            clx.write(0)
        }
        val tableBytes = clx.toByteArray()
        val word = wordData.toByteArray().copyOf()
        put16(word, 0x00, 0xA5EC)
        put16(word, 0x02, 0x00C1)
        put16(word, 0x06, lid)
        put16(word, 0x0A, (if (tableName == "1Table") 0x0200 else 0) or flagsExtra)
        put32(word, 0x18, textStart)
        put32(word, 0x1C, word.size)
        put32(word, 0x4C, cp)
        put32(word, 0x1A2, 0)
        put32(word, 0x1A6, tableBytes.size)
        val wordFinal = if (padRegular) word + ByteArray(4096) else word
        val tableFinal = if (padRegular) tableBytes + ByteArray(4096) else tableBytes
        return buildCfb(linkedMapOf("WordDocument" to wordFinal, tableName to tableFinal))
    }

    private fun buildCfb(streams: Map<String, ByteArray>): ByteArray {
        val sectorSize = 512
        val miniSectorSize = 64
        val sectors = ArrayList<ByteArray>()
        val fat = ArrayList<Int>()
        val end = -2
        val free = -1
        val fatMark = -3

        fun writeChain(bytes: ByteArray): Int {
            if (bytes.isEmpty()) return end
            val count = (bytes.size + sectorSize - 1) / sectorSize
            val start = sectors.size
            for (i in 0 until count) {
                val sector = ByteArray(sectorSize)
                val from = i * sectorSize
                val len = minOf(sectorSize, bytes.size - from)
                if (len > 0) System.arraycopy(bytes, from, sector, 0, len)
                sectors.add(sector)
                fat.add(if (i == count - 1) end else start + i + 1)
            }
            return start
        }

        val miniStream = ByteArrayOutputStream()
        val miniFat = ArrayList<Int>()
        val miniStarts = HashMap<String, Int>()
        val regular = LinkedHashMap<String, ByteArray>()
        val names = streams.keys.toList()
        for (name in names) {
            val bytes = streams.getValue(name)
            if (bytes.size < 4096) {
                if (bytes.isEmpty()) {
                    miniStarts[name] = end
                    continue
                }
                val startMini = miniFat.size
                val count = (bytes.size + miniSectorSize - 1) / miniSectorSize
                for (i in 0 until count) {
                    val block = ByteArray(miniSectorSize)
                    val from = i * miniSectorSize
                    val len = minOf(miniSectorSize, bytes.size - from)
                    System.arraycopy(bytes, from, block, 0, len)
                    miniStream.write(block)
                    miniFat.add(if (i == count - 1) end else startMini + i + 1)
                }
                miniStarts[name] = startMini
            } else {
                regular[name] = bytes
            }
        }
        val rootMiniStart = writeChain(miniStream.toByteArray())
        val regularStarts = HashMap<String, Int>()
        for ((name, bytes) in regular) regularStarts[name] = writeChain(bytes)

        var firstMiniFat = end
        var numMiniFat = 0
        if (miniFat.isNotEmpty()) {
            val miniFatBytes = ByteArray(miniFat.size * 4)
            for ((i, value) in miniFat.withIndex()) put32(miniFatBytes, i * 4, value)
            firstMiniFat = writeChain(miniFatBytes)
            numMiniFat = (miniFatBytes.size + sectorSize - 1) / sectorSize
        }

        val directory = ByteArray((names.size + 1) * 128)
        fun writeDir(
            index: Int,
            name: String,
            type: Int,
            start: Int,
            size: Int,
            child: Int = -1,
            right: Int = -1,
        ) {
            val base = index * 128
            val encoded = name.toByteArray(StandardCharsets.UTF_16LE)
            System.arraycopy(encoded, 0, directory, base, encoded.size)
            put16(directory, base + 0x40, encoded.size + 2)
            directory[base + 0x42] = type.toByte()
            directory[base + 0x43] = 1
            put32(directory, base + 0x44, -1)
            put32(directory, base + 0x48, right)
            put32(directory, base + 0x4C, child)
            put32(directory, base + 0x74, start)
            put32(directory, base + 0x78, size)
            put32(directory, base + 0x7C, 0)
        }
        writeDir(0, "Root Entry", 5, rootMiniStart, miniStream.size(), child = if (names.isEmpty()) -1 else 1)
        for ((i, name) in names.withIndex()) {
            val index = i + 1
            val start = regularStarts[name] ?: miniStarts.getValue(name)
            writeDir(index, name, 2, start, streams.getValue(name).size, right = if (i < names.size - 1) index + 1 else -1)
        }
        val dirStart = writeChain(directory)

        val perFat = sectorSize / 4
        var fatCount = 1
        while ((sectors.size + fatCount + perFat - 1) / perFat > fatCount) fatCount++
        val fatSectorIds = ArrayList<Int>()
        for (i in 0 until fatCount) {
            val id = sectors.size
            sectors.add(ByteArray(sectorSize))
            fat.add(fatMark)
            fatSectorIds.add(id)
        }
        for (j in 0 until fatCount) {
            val target = sectors[fatSectorIds[j]]
            for (k in 0 until perFat) {
                val id = j * perFat + k
                val value = if (id < fat.size) fat[id] else free
                put32(target, k * 4, value)
            }
        }

        val header = ByteArray(512)
        val signature = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
        )
        System.arraycopy(signature, 0, header, 0, signature.size)
        put16(header, 0x18, 0x003E)
        put16(header, 0x1A, 3)
        put16(header, 0x1C, 0xFFFE)
        put16(header, 0x1E, 9)
        put16(header, 0x20, 6)
        put32(header, 0x28, 0)
        put32(header, 0x2C, fatCount)
        put32(header, 0x30, dirStart)
        put32(header, 0x34, 0)
        put32(header, 0x38, 4096)
        put32(header, 0x3C, firstMiniFat)
        put32(header, 0x40, numMiniFat)
        put32(header, 0x44, end)
        put32(header, 0x48, 0)
        for (i in 0 until 109) {
            put32(header, 0x4C + i * 4, if (i < fatSectorIds.size) fatSectorIds[i] else free)
        }
        val out = ByteArrayOutputStream()
        out.write(header)
        for (sector in sectors) out.write(sector)
        return out.toByteArray()
    }

    // -----------------------------------------------------------------------------------------
    // DOCX

    @Test
    fun docxExtractsParagraphsRunsTabsBreaksFieldsTablesAndEntities() {
        val document = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>First </w:t></w:r><w:r><w:t>paragraph</w:t></w:r></w:p>
                <w:p><w:r><w:t>Second</w:t><w:tab/><w:t>tab</w:t><w:br/><w:t>line</w:t></w:r></w:p>
                <w:p><w:r><w:instrText> PAGE </w:instrText></w:r><w:r><w:t>7</w:t></w:r></w:p>
                <w:p><w:del><w:r><w:delText>gone</w:delText></w:r></w:del><w:r><w:t>kept</w:t></w:r></w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>A1</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>B1</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>C1</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>D1</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
                <w:p><w:r><w:t xml:space="preserve">Tom &amp; Jerry</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val file = file("book.docx", docx(document))
        assertEquals(
            "First paragraph\nSecond\ttab\nline\n7\nkept\nA1\tB1\nC1\tD1\nTom & Jerry",
            officeText(file, "docx"),
        )
    }

    @Test
    fun docxFollowsOfficeDocumentRelationshipAndHandlesUnicode() {
        val document = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>Привет, мир!</w:t></w:r></w:p>
                <w:p><w:r><w:t>Second</w:t><w:noBreakHyphen/><w:t>line</w:t><w:softHyphen/><w:t>!</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val file = file("custom.docx", docx(document, relTarget = "word/main.xml"))
        assertEquals("Привет, мир!\nSecond-line!", officeText(file, "DOCX"))
        assertEquals("Привет, мир!\nSecond-line!", officeText(file, ".docx"))
    }

    // -----------------------------------------------------------------------------------------
    // ODT

    @Test
    fun odtExtractsHeadingsParagraphsSpacesTabsBreaksListsTablesAndLinks() {
        val content = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
                xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                xmlns:xlink="http://www.w3.org/1999/xlink"
                office:version="1.3">
              <office:body>
                <office:text>
                  <text:h text:outline-level="1">Heading <text:span>One</text:span></text:h>
                  <text:p>First<text:s text:c="2"/>line<text:tab/>tab<text:line-break/>break</text:p>
                  <text:list>
                    <text:list-item><text:p>Item one</text:p></text:list-item>
                    <text:list-item><text:p>Item two</text:p></text:list-item>
                  </text:list>
                  <table:table>
                    <table:table-row>
                      <table:table-cell><text:p>A</text:p></table:table-cell>
                      <table:table-cell><text:p>B</text:p></table:table-cell>
                    </table:table-row>
                    <table:table-row>
                      <table:table-cell><text:p>C</text:p></table:table-cell>
                      <table:covered-table-cell/>
                      <table:table-cell><text:p>D</text:p></table:table-cell>
                    </table:table-row>
                  </table:table>
                  <text:p><text:note><text:note-citation>1</text:note-citation><text:note-body><text:p>hidden note</text:p></text:note-body></text:note>after link <text:a xlink:href="https://example.invalid/x">here</text:a></text:p>
                </office:text>
              </office:body>
            </office:document-content>
        """.trimIndent()
        val file = file("book.odt", odt(content))
        assertEquals(
            "Heading One\nFirst  line\ttab\nbreak\nItem one\nItem two\nA\tB\nC\t\tD\nafter link here",
            officeText(file, "odt"),
        )
    }

    // -----------------------------------------------------------------------------------------
    // DOC (legacy binary Word)

    @Test
    fun docExtractsCompressedAndUnicodePiecesWithFieldsAndBreaks() {
        val bytes = doc(
            listOf(
                DocPiece("First line\rSecond\tcell\u0007field: \u0013 PAGE \u0014result\u0015 end\r"),
                DocPiece("Third line\r"),
                DocPiece("Привет\u001Eмир\u001F!\r", compressed = false),
            ),
        )
        val file = file("book.doc", bytes)
        assertEquals(
            "First line\nSecond\tcell\tfield: result end\nThird line\nПривет-мир!",
            officeText(file, "doc"),
        )
    }

    @Test
    fun docReadsStreamsFromRegularSectorsAsWellAsTheMiniStream() {
        val text = "Regular stream text.\r"
        val bytes = doc(listOf(DocPiece(text)), tableName = "0Table", padRegular = true)
        val file = file("regular.doc", bytes)
        assertEquals("Regular stream text.", officeText(file, "doc"))
    }

    @Test
    fun docDecodesCompressedLegacyCodepageFromLanguageId() {
        val bytes = doc(
            listOf(DocPiece("Привет, мир!\r", compressed = true, charset = Charset.forName("windows-1251"))),
            lid = 0x0419,
        )
        assertEquals("Привет, мир!", officeText(file("russian.doc", bytes), "doc"))
    }

    @Test
    fun docRejectsEncryptedWrongVersionAndMalformedFiles() {
        val encrypted = file("encrypted.doc", doc(listOf(DocPiece("Secret\r")), flagsExtra = 0x0100))
        assertThrows(IOException::class.java) { officeText(encrypted, "doc") }

        val good = doc(listOf(DocPiece("Text\r")))
        val wrongSignature = good.copyOf().also { it[0] = 0x00 }
        assertThrows(IOException::class.java) { officeText(file("wrong.doc", wrongSignature), "doc") }
        assertThrows(IOException::class.java) {
            officeText(file("missing-stream.doc", buildCfb(linkedMapOf("1Table" to ByteArray(16)))), "doc")
        }
        val truncated = good.copyOfRange(0, 300)
        assertThrows(IOException::class.java) { officeText(file("truncated.doc", truncated), "doc") }
    }

    // -----------------------------------------------------------------------------------------
    // Invalid, hostile and bounded input

    @Test
    fun invalidAndUnsupportedInputsThrowIOException() {
        val goodDocx = file("ok.docx", docx("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>ok</w:t></w:r></w:p></w:body></w:document>"""))
        assertThrows(IOException::class.java) { officeText(goodDocx, "rtf") }
        assertThrows(IOException::class.java) { officeText(File(dir, "missing.docx"), "docx") }
        assertThrows(IOException::class.java) { officeText(textFile("not-a-zip.docx", "not a zip"), "docx") }
        assertThrows(IOException::class.java) {
            officeText(file("no-body.docx", docx("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"/>""")), "docx")
        }
        assertThrows(IOException::class.java) {
            officeText(file("empty.docx", docx("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body/></w:document>""")), "docx")
        }
        assertThrows(IOException::class.java) {
            officeText(file("wrong-mime.odt", odt("<office:document-content xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\"><office:body><office:text/></office:body></office:document-content>", mimetype = "application/zip")), "odt")
        }
        assertThrows(IOException::class.java) {
            officeText(file("not-odt.odt", textFile("x.odt", "plain").readBytes()), "odt")
        }
    }

    @Test
    fun externalEntitiesAndExternalMainRelationshipsAreRejected() {
        val docxEntity = """
            <?xml version="1.0"?>
            <!DOCTYPE w:document [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body>
            </w:document>
        """.trimIndent()
        assertThrows(IOException::class.java) {
            officeText(file("entity.docx", docx(docxEntity)), "docx")
        }
        val docxUtf16Entity = docxEntity.replace("<?xml version=\"1.0\"?>", "<?xml version=\"1.0\" encoding=\"UTF-16\"?>")
        assertThrows(IOException::class.java) {
            val parts = ArrayList<Pair<String, ByteArray>>()
            parts.add("[Content_Types].xml" to "<Types/>".toByteArray())
            parts.add("_rels/.rels" to """
                <?xml version="1.0"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>
            """.trimIndent().toByteArray())
            parts.add("word/document.xml" to byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + docxUtf16Entity.toByteArray(StandardCharsets.UTF_16LE))
            officeText(file("entity-utf16.docx", zipBytes(parts)), "docx")
        }
        val externalRels = """
            <?xml version="1.0"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="https://example.invalid/doc.xml" TargetMode="External"/>
            </Relationships>
        """.trimIndent()
        val docxExternal = zipBytes(
            listOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "_rels/.rels" to externalRels.toByteArray(),
                "word/document.xml" to "<w:document/>".toByteArray(),
            ),
        )
        assertThrows(IOException::class.java) {
            officeText(file("external.docx", docxExternal), "docx")
        }
        val odtEntity = """
            <?xml version="1.0"?>
            <!DOCTYPE office:document-content [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body><office:text><text:p>&xxe;</text:p></office:text></office:body>
            </office:document-content>
        """.trimIndent()
        assertThrows(IOException::class.java) {
            officeText(file("entity.odt", odt(odtEntity)), "odt")
        }
    }

    @Test
    fun oversizedInputAndOutputAreBoundByIOException() {
        val largeInput = File(dir, "large.docx").apply { writeBytes(ByteArray((MAX_OFFICE_INPUT_BYTES + 1).toInt())) }
        assertThrows(IOException::class.java) { officeText(largeInput, "docx") }

        val huge = "a".repeat(MAX_OFFICE_OUTPUT_CHARS + 1)
        val document = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:p><w:r><w:t>$huge</w:t></w:r></w:p></w:body>
            </w:document>
        """.trimIndent()
        val file = file("huge.docx", docx(document))
        assertThrows(IOException::class.java) { officeText(file, "docx") }
    }

    @Test
    fun zipChecksumMismatchIsRejected() {
        val content = odtDocument("<text:p>Checksum</text:p>")
        val mimetype = "application/vnd.oasis.opendocument.text"
        val bytes = storedZip(
            listOf(
                "mimetype" to mimetype.toByteArray(StandardCharsets.UTF_8),
                "content.xml" to content.toByteArray(StandardCharsets.UTF_8),
            ),
        )
        val index = findBytes(bytes, "Checksum".toByteArray(StandardCharsets.UTF_8))
        check(index >= 0) { "stored content marker missing" }
        bytes[index] = 'X'.code.toByte()
        assertThrows(IOException::class.java) {
            officeText(file("bad-crc.odt", bytes), "odt")
        }
    }

    @Test
    fun odtBoundsDiscardedWhitespaceExpansion() {
        val expansion = "<text:s text:c=\"4096\"/>".repeat(100)
        val body = "<text:p>$expansion</text:p>".repeat(11) + "<text:p>kept</text:p>"
        assertThrows(IOException::class.java) {
            officeText(file("whitespace.odt", odt(odtDocument(body))), "odt")
        }
    }

    @Test
    fun odtBoundsTableAggregateAndDiscardedCells() {
        val expansion = "<text:s text:c=\"4096\"/>".repeat(5)
        val cell = "<table:table-cell><text:p>$expansion</text:p></table:table-cell>"
        val row = "<table:table-row>${cell.repeat(10)}</table:table-row>"
        val body = "<table:table>${row.repeat(25)}</table:table><text:p>kept</text:p>"
        assertThrows(IOException::class.java) {
            officeText(file("cells.odt", odt(odtDocument(body))), "odt")
        }
    }

    @Test
    fun docBoundsDecodedCharactersIncludingRepeatedAndDiscardedFieldPieces() {
        val field = "\u0013" + "A".repeat(1023) + "\u0015"
        val bytes = doc(
            listOf(
                DocPiece(field, repeats = 4500),
                DocPiece("Kept\r"),
            ),
        )
        assertThrows(IOException::class.java) {
            officeText(file("field-bomb.doc", bytes), "doc")
        }
    }

    @Test
    fun docxRejectsDeepAndOverNodeXml() {
        val depth = 200
        val deep = "<w:x>".repeat(depth) +
            "<w:p><w:r><w:t>kept</w:t></w:r></w:p>" +
            "</w:x>".repeat(depth)
        val deepDoc = """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>$deep</w:body>
            </w:document>
        """.trimIndent()
        assertThrows(IOException::class.java) {
            officeText(file("deep.docx", docx(deepDoc)), "docx")
        }

        val overNode = "<w:i/>".repeat(100_100) +
            "<w:p><w:r><w:t>kept</w:t></w:r></w:p>"
        val overNodeDoc = """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>$overNode</w:body>
            </w:document>
        """.trimIndent()
        assertThrows(IOException::class.java) {
            officeText(file("over-node.docx", docx(overNodeDoc)), "docx")
        }
    }
}
