package org.evsyukov.perigee.library

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException

/** Largest office file (DOC, DOCX or ODT) accepted for local text extraction. */
internal const val MAX_OFFICE_INPUT_BYTES = 4L * 1024 * 1024

/** Largest plain text returned by [officeText], in UTF-16 code units. */
internal const val MAX_OFFICE_OUTPUT_CHARS = 4 * 1024 * 1024

private const val MAX_OFFICE_XML_BYTES = 16L * 1024 * 1024
private const val MAX_OFFICE_TOTAL_BYTES = 32L * 1024 * 1024
private const val MAX_OFFICE_ENTRIES = 4096
private const val MAX_OFFICE_NAME_LENGTH = 512
private const val MAX_XML_DEPTH = 256

private const val ODT_MIMETYPE = "application/vnd.oasis.opendocument.text"
private const val CFB_SIGNATURE = "d0cf11e0a1b11ae1"
private const val CFB_FREESECT = -1
private const val CFB_ENDOFCHAIN = -2
private const val CFB_FATSECT = -3

private val CP1252: Charset = try {
    Charset.forName("windows-1252")
} catch (_: Exception) {
    StandardCharsets.ISO_8859_1
}

/**
 * Extracts readable plain text from a local office file without crengine, network access or any
 * external resource:
 *
 * - `docx`: WordprocessingML main document (paragraphs, tables, runs, tabs, breaks),
 * - `odt`: OpenDocument text `content.xml` (paragraphs, headings, lists, tables),
 * - `doc`: legacy Word 97-2003 binary document via its OLE2/CFB piece table.
 *
 * The returned text is bounded by [MAX_OFFICE_OUTPUT_CHARS] and the input by
 * [MAX_OFFICE_INPUT_BYTES]. XML external entities, DTDs and external relationships are not
 * followed. Unsupported formats, corrupt files and documents beyond the bounds throw [IOException].
 */
internal fun officeText(file: File, format: String): String {
    if (!file.isFile) throw IOException("not a regular file")
    val length = file.length()
    if (length <= 0L || length > MAX_OFFICE_INPUT_BYTES) {
        throw IOException("office file size is outside the allowed bounds")
    }
    val text = try {
        when (format.trim().lowercase(Locale.ROOT).removePrefix(".")) {
            "docx" -> docxText(file)
            "odt" -> odtText(file)
            "doc" -> docText(file)
            else -> throw IOException("unsupported office format: $format")
        }
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        throw IOException("cannot read $format document", e)
    }
    if (text.isEmpty()) throw IOException("office document has no readable text")
    return text
}

/** Shared extraction work budget; charges characters even when paragraphs or cells are discarded. */
private class OfficeCharBudget(private val limit: Long = MAX_OFFICE_OUTPUT_CHARS.toLong()) {
    private var used = 0L

    fun charge(count: Long) {
        if (count < 0L || count > limit - used) throw IOException("office document text is too large")
        used += count
    }
}

/** Bounded plain-text accumulator: paragraphs become trimmed lines, blank lines are omitted. */
private class OfficeWriter {
    private val out = StringBuilder()
    private val line = StringBuilder()

    fun append(value: String) {
        if (value.isEmpty()) return
        if (out.length.toLong() + line.length.toLong() + value.length > MAX_OFFICE_OUTPUT_CHARS) {
            throw IOException("office document text is too large")
        }
        line.append(value)
    }

    fun newline() = append("\n")

    fun endParagraph() {
        if (line.isEmpty()) return
        val raw = line.toString()
        line.setLength(0)
        val normalized = if ('\r' in raw) raw.replace("\r\n", "\n").replace('\r', '\n') else raw
        var start = 0
        while (start <= normalized.length) {
            val found = normalized.indexOf('\n', start)
            val end = if (found < 0) normalized.length else found
            val part = normalized.substring(start, end).trim()
            if (part.isNotEmpty()) {
                if (out.isNotEmpty()) out.append('\n')
                if (out.length.toLong() + part.length > MAX_OFFICE_OUTPUT_CHARS) {
                    throw IOException("office document text is too large")
                }
                out.append(part)
            }
            if (found < 0) break
            start = found + 1
        }
    }

    fun finish(): String {
        endParagraph()
        return out.toString()
    }
}

/** A bounded, duplicate-free view of a DOCX/ODT zip archive; entries are streamed, never extracted. */
private class OfficeZip(file: File, kind: String) : Closeable {
    private val zip: ZipFile
    private val entries: Map<String, ZipEntry>
    private var totalRead = 0L

    init {
        val opened = try {
            ZipFile(file)
        } catch (e: ZipException) {
            throw IOException("not a readable $kind archive", e)
        } catch (e: IOException) {
            throw IOException("cannot open the $kind archive", e)
        }
        var map: Map<String, ZipEntry>? = null
        try {
            val byName = HashMap<String, ZipEntry>()
            val seen = HashSet<String>()
            var count = 0
            val enumeration = opened.entries()
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                if (++count > MAX_OFFICE_ENTRIES) throw IOException("too many archive entries")
                val name = entry.name ?: throw IOException("archive entry has no name")
                if (name.isEmpty() || name.length > MAX_OFFICE_NAME_LENGTH ||
                    name.any { it.code < 0x20 || it == '\\' } || name.startsWith("/") ||
                    ':' in name || name.split('/').any { it == ".." }
                ) throw IOException("unsafe archive entry name")
                if (!seen.add(name)) throw IOException("duplicate archive entry: $name")
                if (entry.size < 0L) throw IOException("archive entry has no size")
                if (entry.compressedSize < 0L) throw IOException("archive entry has no compressed size")
                if (entry.crc < 0L) throw IOException("archive entry has no checksum")
                if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
                    throw IOException("unsupported compression method in archive entry: $name")
                }
                if (entry.isDirectory || name.endsWith('/')) {
                    if (entry.size > 0L) throw IOException("directory entry carries data")
                    continue
                }
                byName[name] = entry
            }
            map = byName
        } catch (e: IOException) {
            try {
                opened.close()
            } catch (_: IOException) {
            }
            throw e
        } catch (e: RuntimeException) {
            try {
                opened.close()
            } catch (_: IOException) {
            }
            throw IOException("cannot read the $kind archive", e)
        }
        zip = opened
        entries = map
    }

    fun read(name: String, maxBytes: Long): ByteArray? {
        val entry = entries[name] ?: return null
        if (entry.size > maxBytes) throw IOException("archive entry is too large: $name")
        val stream = try {
            zip.getInputStream(entry)
        } catch (e: IOException) {
            throw IOException("cannot read archive entry: $name", e)
        }
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            val crc = CRC32()
            var count = 0L
            while (true) {
                val n = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    throw IOException("damaged archive entry: $name", e)
                }
                if (n < 0) break
                count += n
                if (count > maxBytes) throw IOException("archive entry is too large: $name")
                totalRead += n
                if (totalRead > MAX_OFFICE_TOTAL_BYTES) throw IOException("archive expands too far")
                crc.update(buffer, 0, n)
                out.write(buffer, 0, n)
            }
            if (count != entry.size) throw IOException("damaged archive entry: $name")
            if (crc.value != entry.crc) throw IOException("archive entry checksum failed: $name")
            return out.toByteArray()
        }
    }

    fun require(name: String, maxBytes: Long): ByteArray =
        read(name, maxBytes) ?: throw IOException("missing archive entry: $name")

    override fun close() {
        try {
            zip.close()
        } catch (_: IOException) {
        }
    }
}

private fun hasDoctypeOrEntity(bytes: ByteArray): Boolean {
    val text = xmlPreludeText(bytes).lowercase(Locale.ROOT)
    return "<!doctype" in text || "<!entity" in text
}

private fun xmlPreludeText(bytes: ByteArray): String {
    if (bytes.size >= 2) {
        if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0x3C.toByte() && bytes[1] == 0.toByte()) {
            return String(bytes, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0.toByte() && bytes[1] == 0x3C.toByte()) {
            return String(bytes, StandardCharsets.UTF_16BE)
        }
    }
    return String(bytes, StandardCharsets.ISO_8859_1)
}

private fun parseXml(name: String, bytes: ByteArray): Document {
    checkTrialXml(bytes)
    if (hasDoctypeOrEntity(bytes)) throw IOException("XML DOCTYPE or entity declarations are not allowed in $name")
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    factory.isValidating = false
    factory.isExpandEntityReferences = false
    try {
        factory.isXIncludeAware = false
    } catch (_: UnsupportedOperationException) {
    }
    setFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true)
    setFeature(factory, "http://xml.org/sax/features/external-general-entities", false)
    setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false)
    setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    setFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true)
    val builder = try {
        factory.newDocumentBuilder()
    } catch (e: ParserConfigurationException) {
        throw IOException("cannot configure XML parser", e)
    }
    builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
    builder.setErrorHandler(object : ErrorHandler {
        override fun warning(e: SAXParseException) = Unit
        override fun error(e: SAXParseException) = throw e
        override fun fatalError(e: SAXParseException) = throw e
    })
    return try {
        builder.parse(ByteArrayInputStream(bytes))
    } catch (e: SAXException) {
        throw IOException("malformed XML in $name", e)
    } catch (e: IOException) {
        throw IOException("cannot read XML in $name", e)
    } catch (e: StackOverflowError) {
        throw IOException("XML nesting is too deep in $name", e)
    }
}

private fun setFeature(factory: DocumentBuilderFactory, feature: String, value: Boolean) {
    try {
        factory.setFeature(feature, value)
    } catch (_: ParserConfigurationException) {
    } catch (_: AbstractMethodError) {
    }
}

private fun localName(node: Node): String {
    val local = node.localName
    if (local != null) return local
    val name = node.nodeName ?: ""
    val colon = name.lastIndexOf(':')
    return if (colon >= 0) name.substring(colon + 1) else name
}

private fun attribute(element: Element, name: String): String? {
    val attrs = element.attributes
    for (i in 0 until attrs.length) {
        val attr = attrs.item(i) ?: continue
        if (attr.localName == name || attr.nodeName == name) return attr.nodeValue
    }
    return null
}

private fun elementChildren(node: Node): List<Element> {
    val children = ArrayList<Element>()
    var child = node.firstChild
    while (child != null) {
        if (child.nodeType == Node.ELEMENT_NODE) children.add(child as Element)
        child = child.nextSibling
    }
    return children
}

private fun firstDescendant(root: Node, name: String, depth: Int = 0): Element? {
    if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
    for (child in elementChildren(root)) {
        if (localName(child) == name) return child
        val nested = firstDescendant(child, name, depth + 1)
        if (nested != null) return nested
    }
    return null
}

private fun packagePath(baseDir: String, rawTarget: String): String {
    val target = rawTarget.trim().substringBefore('#').replace('\\', '/')
    if (target.isEmpty()) throw IOException("empty office document target")
    if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(target)) {
        throw IOException("external office document target: $rawTarget")
    }
    val parts = ArrayList<String>()
    if (!target.startsWith("/")) {
        for (part in baseDir.split('/')) if (part.isNotEmpty() && part != ".") parts.add(part)
    }
    for (part in target.split('/')) {
        when (part) {
            "", "." -> {}
            ".." -> {
                if (parts.isEmpty()) throw IOException("unsafe office document target: $rawTarget")
                parts.removeAt(parts.size - 1)
            }
            else -> parts.add(part)
        }
    }
    if (parts.isEmpty()) throw IOException("unsafe office document target: $rawTarget")
    return parts.joinToString("/")
}

// ---------------------------------------------------------------------------------------------
// DOCX (WordprocessingML)

private fun docxText(file: File): String {
    OfficeZip(file, "DOCX").use { zip ->
        val mainPath = docxMainPath(zip)
        val bytes = zip.require(mainPath, MAX_OFFICE_XML_BYTES)
        val doc = parseXml(mainPath, bytes)
        val root = doc.documentElement ?: throw IOException("DOCX document has no root")
        if (localName(root) != "document") throw IOException("not a WordprocessingML document")
        val body = elementChildren(root).firstOrNull { localName(it) == "body" }
            ?: firstDescendant(root, "body")
            ?: throw IOException("DOCX document has no body")
        val writer = OfficeWriter()
        docxBlocks(body, writer)
        return writer.finish()
    }
}

private fun docxMainPath(zip: OfficeZip): String {
    val rels = zip.read("_rels/.rels", 1024L * 1024) ?: return "word/document.xml"
    val doc = parseXml("_rels/.rels", rels)
    val root = doc.documentElement ?: return "word/document.xml"
    var target: String? = null
    fun visit(node: Node, depth: Int) {
        if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
        for (el in elementChildren(node)) {
            if (target != null) return
            if (localName(el) == "Relationship") {
                val type = attribute(el, "Type").orEmpty()
                if (type.endsWith("/officeDocument")) {
                    if (attribute(el, "TargetMode").orEmpty().equals("External", ignoreCase = true)) {
                        throw IOException("external office document relationship")
                    }
                    val value = attribute(el, "Target")
                    if (!value.isNullOrBlank()) {
                        target = value
                        return
                    }
                }
            }
            visit(el, depth + 1)
        }
    }
    visit(root, 0)
    val chosen = target ?: return "word/document.xml"
    return packagePath("", chosen)
}

private fun docxBlocks(node: Node, writer: OfficeWriter, depth: Int = 0) {
    if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
    for (el in elementChildren(node)) {
        when (localName(el)) {
            "p" -> {
                docxInline(el, writer, depth + 1)
                writer.endParagraph()
            }
            "tbl" -> docxTable(el, writer, depth + 1)
            "sdt" -> elementChildren(el).firstOrNull { localName(it) == "sdtContent" }?.let { docxBlocks(it, writer, depth + 1) }
            "body", "customXml", "ins", "moveTo", "moveFrom" -> if (localName(el) != "moveFrom") docxBlocks(el, writer, depth + 1)
            "sectPr", "altChunk", "bookmarkStart", "bookmarkEnd", "proofErr",
            "commentRangeStart", "commentRangeEnd", "permStart", "permEnd" -> {}
            else -> docxBlocks(el, writer, depth + 1)
        }
    }
}

private fun docxInline(node: Node, writer: OfficeWriter, depth: Int = 0) {
    if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
    var child = node.firstChild
    while (child != null) {
        when (child.nodeType) {
            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> writer.append(child.nodeValue ?: "")
            Node.ELEMENT_NODE -> {
                val el = child as Element
                when (localName(el)) {
                    "pPr", "rPr", "tblPr", "trPr", "tcPr", "sectPr", "sdtPr", "customXmlPr",
                    "smartTagPr", "tblGrid", "bookmarkStart", "bookmarkEnd", "proofErr",
                    "commentRangeStart", "commentRangeEnd", "permStart", "permEnd",
                    "lastRenderedPageBreak", "del", "moveFrom", "instrText", "delText",
                    "drawing", "pict", "object", "footnoteReference", "endnoteReference",
                    "commentReference", "annotationRef", "rPrChange", "pPrChange", "fldChar",
                    "separator", "continuationSeparator", "rubyPr", "rt" -> {}
                    "t" -> writer.append(el.textContent ?: "")
                    "tab" -> writer.append("\t")
                    "br", "cr" -> writer.newline()
                    "noBreakHyphen" -> writer.append("-")
                    "softHyphen" -> {}
                    "sym" -> docxSymbol(el, writer)
                    "alternateContent" -> elementChildren(el).firstOrNull()?.let { docxInline(it, writer, depth + 1) }
                    else -> docxInline(el, writer, depth + 1)
                }
            }
        }
        child = child.nextSibling
    }
}

private fun docxSymbol(el: Element, writer: OfficeWriter) {
    val raw = attribute(el, "char")?.trim()?.removePrefix("0x")?.removePrefix("0X") ?: return
    val code = raw.toIntOrNull(16) ?: return
    if (code < 0x20 || code in 0xD800..0xDFFF || code in 0xE000..0xF8FF || code > 0xFFFF) return
    if (Character.isISOControl(code)) return
    writer.append(code.toChar().toString())
}

private fun docxTable(table: Element, writer: OfficeWriter, depth: Int = 0) {
    val rows = ArrayList<Element>()
    collectElements(table, setOf("tr"), rows, depth)
    for (row in rows) {
        val cells = ArrayList<String>()
        for (child in elementChildren(row)) {
            val cell = if (localName(child) == "tc") child else firstDescendant(child, "tc")
            if (cell == null) continue
            val cellWriter = OfficeWriter()
            docxBlocks(cell, cellWriter, depth + 1)
            cells.add(cellWriter.finish().replace('\n', ' '))
        }
        val line = cells.joinToString("\t").trim()
        if (line.isNotEmpty()) {
            writer.append(line)
            writer.endParagraph()
        }
    }
}

/** Collects rows/cells, not descending into nested tables. */
private fun collectElements(node: Element, names: Set<String>, out: MutableList<Element>, depth: Int = 0) {
    if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
    for (child in elementChildren(node)) {
        when (localName(child)) {
            in names -> out.add(child)
            "tbl", "p" -> {}
            else -> collectElements(child, names, out, depth + 1)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// ODT (OpenDocument text)

private fun odtText(file: File): String {
    OfficeZip(file, "ODT").use { zip ->
        val mime = zip.require("mimetype", 256)
        if (String(mime, StandardCharsets.UTF_8).trim() != ODT_MIMETYPE) {
            throw IOException("ODT mimetype is not OpenDocument text")
        }
        val bytes = zip.require("content.xml", MAX_OFFICE_XML_BYTES)
        val doc = parseXml("content.xml", bytes)
        val root = doc.documentElement ?: throw IOException("ODT content has no root")
        if (localName(root) != "document-content") throw IOException("not an OpenDocument content document")
        val body = firstDescendant(root, "body") ?: throw IOException("ODT content has no body")
        val text = elementChildren(body).firstOrNull { localName(it) == "text" }
            ?: firstDescendant(body, "text")
            ?: throw IOException("ODT content has no text body")
        val writer = OfficeWriter()
        val budget = OfficeCharBudget()
        odtBlocks(text, writer, budget)
        return writer.finish()
    }
}

private fun odtAppend(writer: OfficeWriter, value: String, budget: OfficeCharBudget) {
    if (value.isEmpty()) return
    budget.charge(value.length.toLong())
    writer.append(value)
}

private fun odtNewline(writer: OfficeWriter, budget: OfficeCharBudget) {
    budget.charge(1L)
    writer.newline()
}

private fun odtBlocks(node: Node, writer: OfficeWriter, budget: OfficeCharBudget, depth: Int = 0) {
    if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
    for (el in elementChildren(node)) {
        when (localName(el)) {
            "p", "h" -> {
                odtInline(el, writer, budget, depth + 1)
                writer.endParagraph()
            }
            "table" -> odtTable(el, writer, budget, depth + 1)
            "tracked-changes", "sequence-decls", "variable-decls", "user-field-decls",
            "forms", "note", "annotation", "bookmark" -> {}
            else -> odtBlocks(el, writer, budget, depth + 1)
        }
    }
}

private fun odtCollectRows(node: Element, rows: MutableList<Element>, depth: Int = 0) {
    if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
    for (child in elementChildren(node)) {
        when (localName(child)) {
            "table-row" -> rows.add(child)
            "table", "table-cell", "covered-table-cell" -> {}
            else -> odtCollectRows(child, rows, depth + 1)
        }
    }
}

private fun odtTable(table: Element, writer: OfficeWriter, budget: OfficeCharBudget, depth: Int = 0) {
    val rows = ArrayList<Element>()
    odtCollectRows(table, rows, depth)
    for (row in rows) {
        val line = StringBuilder()
        var cellIndex = 0
        for (cell in elementChildren(row)) {
            when (localName(cell)) {
                "table-cell" -> {
                    val cellWriter = OfficeWriter()
                    odtBlocks(cell, cellWriter, budget, depth + 1)
                    val text = cellWriter.finish().replace('\n', ' ')
                    odtAppendCell(line, text, cellIndex++, budget)
                }
                "covered-table-cell" -> odtAppendCell(line, "", cellIndex++, budget)
            }
        }
        val trimmed = line.toString().trim()
        if (trimmed.isNotEmpty()) {
            writer.append(trimmed)
            writer.endParagraph()
        }
    }
}

private fun odtAppendCell(
    line: StringBuilder,
    text: String,
    cellIndex: Int,
    budget: OfficeCharBudget,
) {
    if (cellIndex > 0) {
        budget.charge(1L)
        if (line.length.toLong() + 1L > MAX_OFFICE_OUTPUT_CHARS) {
            throw IOException("office document text is too large")
        }
        line.append('\t')
    }
    if (text.isNotEmpty()) {
        if (line.length.toLong() + text.length.toLong() > MAX_OFFICE_OUTPUT_CHARS) {
            throw IOException("office document text is too large")
        }
        line.append(text)
    }
}

private fun odtInline(node: Node, writer: OfficeWriter, budget: OfficeCharBudget, depth: Int = 0) {
    if (depth > MAX_XML_DEPTH) throw IOException("XML nesting is too deep")
    var child = node.firstChild
    while (child != null) {
        when (child.nodeType) {
            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> odtAppend(writer, child.nodeValue ?: "", budget)
            Node.ELEMENT_NODE -> {
                val el = child as Element
                when (localName(el)) {
                    "s" -> {
                        val count = attribute(el, "c")?.trim()?.toIntOrNull() ?: 1
                        val spaces = count.coerceIn(0, 4096)
                        if (spaces > 0) {
                            budget.charge(spaces.toLong())
                            writer.append(" ".repeat(spaces))
                        }
                    }
                    "tab" -> odtAppend(writer, "\t", budget)
                    "line-break" -> odtNewline(writer, budget)
                    "soft-page-break", "note", "annotation", "bookmark", "bookmark-start",
                    "bookmark-end", "reference-mark", "reference-mark-start", "reference-mark-end",
                    "change", "change-start", "change-end" -> {}
                    else -> {
                        val ns = el.namespaceURI.orEmpty()
                        if (!ns.startsWith("urn:oasis:names:tc:opendocument:xmlns:drawing") &&
                            !ns.startsWith("urn:oasis:names:tc:opendocument:xmlns:presentation")
                        ) odtInline(el, writer, budget, depth + 1)
                    }
                }
            }
        }
        child = child.nextSibling
    }
}

// ---------------------------------------------------------------------------------------------
// DOC (Word 97-2003 binary, OLE2 compound file and Word piece table)

private class DirEntry(val name: String, val type: Int, val startSector: Int, val size: Long)

private class Cfb(private val data: ByteArray) {
    private val sectorSize: Int
    private val miniSectorSize: Int
    private val majorVersion: Int
    private val totalSectors: Int
    private val miniCutoff: Long
    private val fat: IntArray
    private val miniFat: IntArray
    private val streams: Map<String, DirEntry>
    private val root: DirEntry?
    private var rootStreamCache: ByteArray? = null

    init {
        if (data.size < 512) throw IOException("not a compound document")
        if (hex(data, 0, 8) != CFB_SIGNATURE) throw IOException("not a legacy Word document")
        if (u16(data, 0x1C) != 0xFFFE) throw IOException("bad compound document byte order")
        majorVersion = u16(data, 0x1A)
        if (majorVersion != 3 && majorVersion != 4) throw IOException("unsupported compound document version")
        val sectorShift = u16(data, 0x1E)
        if (sectorShift !in 9..12) throw IOException("bad compound document sector size")
        sectorSize = 1 shl sectorShift
        val miniShift = u16(data, 0x20)
        if (miniShift != 6) throw IOException("bad compound document mini sector size")
        miniSectorSize = 1 shl miniShift
        if (data.size < sectorSize) throw IOException("truncated compound document")
        totalSectors = (data.size - sectorSize) / sectorSize
        if (totalSectors <= 0) throw IOException("compound document has no sectors")
        val cutoff = u32(data, 0x38)
        miniCutoff = if (cutoff < 0L || cutoff > data.size.toLong()) 4096L else cutoff

        val fatSectorIds = ArrayList<Int>()
        val numFat = u32(data, 0x2C)
        if (numFat < 0L || numFat > totalSectors.toLong() + 1L) throw IOException("bad compound document FAT count")
        for (i in 0 until 109) {
            val sid = i32(data, 0x4C + i * 4)
            if (sid == CFB_FREESECT || sid == CFB_ENDOFCHAIN) continue
            fatSectorIds.add(sid)
        }
        val firstDifat = i32(data, 0x44)
        val numDifat = u32(data, 0x48)
        if (numDifat < 0L || numDifat > totalSectors.toLong() + 1L) throw IOException("bad compound document DIFAT count")
        var difatSector = firstDifat
        var difatSeen = 0
        val perSector = sectorSize / 4
        while (difatSector != CFB_ENDOFCHAIN && difatSector != CFB_FREESECT) {
            if (++difatSeen > totalSectors || difatSeen > numDifat + 1L) {
                throw IOException("compound document DIFAT chain is invalid")
            }
            val offset = sectorOffset(difatSector)
            for (i in 0 until perSector - 1) {
                val sid = i32(data, offset + i * 4)
                if (sid == CFB_FREESECT || sid == CFB_ENDOFCHAIN) continue
                fatSectorIds.add(sid)
            }
            difatSector = i32(data, offset + (perSector - 1) * 4)
        }
        val fatCount = numFat.toInt()
        if (fatCount <= 0 || fatSectorIds.size < fatCount) {
            throw IOException("compound document FAT is missing")
        }
        val fatIds = fatSectorIds.subList(0, fatCount)
        val entries = IntArray(fatCount * perSector)
        for ((index, sid) in fatIds.withIndex()) {
            val offset = sectorOffset(sid)
            for (i in 0 until perSector) entries[index * perSector + i] = i32(data, offset + i * 4)
        }
        fat = entries

        val firstDirSector = i32(data, 0x30)
        val directory = readChain(firstDirSector, null, totalSectors)
        if (directory.isEmpty()) throw IOException("compound document has no directory")
        val parsed = ArrayList<DirEntry>()
        var dirOffset = 0
        while (dirOffset + 128 <= directory.size) {
            val type = directory[dirOffset + 0x42].toInt() and 0xFF
            if (type != 0) {
                val nameLength = u16(directory, dirOffset + 0x40)
                if (nameLength < 2 || nameLength > 64 || nameLength % 2 != 0) {
                    throw IOException("bad compound document directory name")
                }
                val nameChars = nameLength / 2 - 1
                val name = String(directory, dirOffset, nameChars * 2, StandardCharsets.UTF_16LE)
                val start = i32(directory, dirOffset + 0x74)
                val low = u32(directory, dirOffset + 0x78)
                val high = u32(directory, dirOffset + 0x7C)
                // Version 3 writers may leave garbage in the high 32 bits; only streams and the
                // root entry carry a meaningful size (storage entries do not).
                val size = if (type == 2 || type == 5) {
                    if (majorVersion == 3) {
                        low
                    } else {
                        if (high != 0L) throw IOException("compound document stream is too large")
                        low
                    }
                } else {
                    0L
                }
                if (size < 0L || size > data.size.toLong()) throw IOException("compound document stream size is invalid")
                parsed.add(DirEntry(name, type, start, size))
            }
            dirOffset += 128
        }
        root = parsed.firstOrNull { it.type == 5 }
            ?: parsed.firstOrNull { it.name.equals("Root Entry", ignoreCase = true) }
        val byName = HashMap<String, DirEntry>()
        for (entry in parsed) {
            if (entry.type != 2 || entry.name.isEmpty()) continue
            val key = entry.name.lowercase(Locale.ROOT)
            if (byName.containsKey(key)) throw IOException("duplicate compound document stream: ${entry.name}")
            byName[key] = entry
        }
        streams = byName

        val firstMiniFat = i32(data, 0x3C)
        val numMiniFat = u32(data, 0x40)
        if (numMiniFat < 0L || numMiniFat > totalSectors.toLong() + 1L) {
            throw IOException("bad compound document mini FAT count")
        }
        if (numMiniFat == 0L || firstMiniFat == CFB_ENDOFCHAIN || firstMiniFat == CFB_FREESECT) {
            miniFat = IntArray(0)
        } else {
            val miniFatBytes = readChain(firstMiniFat, null, minOf(totalSectors.toLong(), numMiniFat + 1L).toInt())
            val count = miniFatBytes.size / 4
            val parsedMini = IntArray(count)
            for (i in 0 until count) parsedMini[i] = i32(miniFatBytes, i * 4)
            miniFat = parsedMini
        }
    }

    fun stream(name: String): ByteArray? {
        val entry = streams[name.lowercase(Locale.ROOT)] ?: return null
        if (entry.size == 0L) return ByteArray(0)
        if (entry.size > MAX_OFFICE_INPUT_BYTES) throw IOException("compound document stream is too large")
        return if (entry.size < miniCutoff) readMiniStream(entry) else readRegularStream(entry)
    }

    private fun readRegularStream(entry: DirEntry): ByteArray =
        readChain(entry.startSector, entry.size, totalSectors)

    private fun rootStream(): ByteArray {
        rootStreamCache?.let { return it }
        val entry = root ?: throw IOException("compound document has no root entry")
        val bytes = readChain(entry.startSector, entry.size, totalSectors)
        rootStreamCache = bytes
        return bytes
    }

    private fun readMiniStream(entry: DirEntry): ByteArray {
        val rootBytes = rootStream()
        if (entry.size > rootBytes.size.toLong()) throw IOException("truncated compound document mini stream")
        if (miniFat.isEmpty()) throw IOException("compound document mini FAT is missing")
        val out = ByteArrayOutputStream(entry.size.toInt())
        var sid = entry.startSector
        var remaining = entry.size
        var steps = 0
        while (remaining > 0L) {
            if (sid < 0 || sid >= miniFat.size) throw IOException("invalid compound document mini sector")
            if (++steps > miniFat.size || steps > totalSectors * (sectorSize / miniSectorSize) + 1) {
                throw IOException("compound document mini stream chain loops")
            }
            val offset = sid.toLong() * miniSectorSize
            if (offset >= rootBytes.size.toLong()) throw IOException("invalid compound document mini sector")
            val available = minOf(miniSectorSize.toLong(), rootBytes.size.toLong() - offset, remaining).toInt()
            if (available <= 0) throw IOException("truncated compound document mini stream")
            out.write(rootBytes, offset.toInt(), available)
            remaining -= available
            if (remaining > 0L) {
                val next = miniFat[sid]
                if (next == CFB_ENDOFCHAIN || next == CFB_FREESECT) {
                    throw IOException("truncated compound document mini stream chain")
                }
                sid = next
            }
        }
        return out.toByteArray()
    }

    private fun sectorOffset(sid: Int): Int {
        if (sid < 0 || sid >= totalSectors) throw IOException("invalid compound document sector")
        val offset = (sid.toLong() + 1L) * sectorSize
        if (offset + sectorSize > data.size.toLong()) throw IOException("compound document sector is outside the file")
        return offset.toInt()
    }

    private fun readChain(start: Int, needed: Long?, maxSectors: Int): ByteArray {
        if (start == CFB_ENDOFCHAIN || start == CFB_FREESECT) {
            if (needed != null && needed > 0L) throw IOException("truncated compound document stream")
            return ByteArray(0)
        }
        val out = ByteArrayOutputStream()
        var sid = start
        var steps = 0
        while (sid != CFB_ENDOFCHAIN && sid != CFB_FREESECT) {
            if (++steps > maxSectors || steps > totalSectors) throw IOException("compound document sector chain loops")
            val offset = sectorOffset(sid)
            val target = if (needed == null) sectorSize else minOf(sectorSize.toLong(), maxOf(0L, needed - out.size())).toInt()
            out.write(data, offset, if (needed == null) sectorSize else target)
            if (needed != null && out.size() >= needed) break
            if (sid < 0 || sid >= fat.size) throw IOException("compound document FAT entry is missing")
            sid = fat[sid]
        }
        if (needed != null && out.size() < needed) throw IOException("truncated compound document stream")
        return out.toByteArray()
    }

    private fun u16(source: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > source.size) throw IOException("truncated compound document")
        return (source[offset].toInt() and 0xFF) or ((source[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun i32(source: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 4 > source.size) throw IOException("truncated compound document")
        return (source[offset].toInt() and 0xFF) or
            ((source[offset + 1].toInt() and 0xFF) shl 8) or
            ((source[offset + 2].toInt() and 0xFF) shl 16) or
            ((source[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun u32(source: ByteArray, offset: Int): Long = i32(source, offset).toLong() and 0xFFFFFFFFL

    private fun hex(source: ByteArray, offset: Int, length: Int): String {
        if (offset < 0 || offset + length > source.size) return ""
        val sb = StringBuilder(length * 2)
        for (i in offset until offset + length) sb.append("%02x".format(source[i].toInt() and 0xFF))
        return sb.toString()
    }
}

private fun docText(file: File): String {
    val data = file.readBytes()
    val cfb = Cfb(data)
    val word = cfb.stream("WordDocument") ?: throw IOException("legacy Word document has no WordDocument stream")
    if (word.size < 0x1AA) throw IOException("legacy Word document is too short")
    val wIdent = u16At(word, 0x00)
    if (wIdent != 0xA5EC) throw IOException("unsupported legacy Word document version")
    val flags = u16At(word, 0x0A)
    if (flags and 0x0100 != 0) throw IOException("encrypted legacy Word documents are not supported")
    val ansi = wordAnsiCharset(u16At(word, 0x06))
    val ccpText = i32At(word, 0x4C)
    if (ccpText < 0) throw IOException("invalid Word text length")
    val tableName = if (flags and 0x0200 != 0) "1Table" else "0Table"
    val table = cfb.stream(tableName) ?: throw IOException("legacy Word document has no $tableName stream")
    val fcClx = i32At(word, 0x1A2)
    val lcbClx = i32At(word, 0x1A6)
    if (fcClx < 0 || lcbClx < 0 || fcClx.toLong() + lcbClx.toLong() > table.size.toLong()) {
        throw IOException("legacy Word piece table is outside the document")
    }
    val writer = OfficeWriter()
    val budget = OfficeCharBudget()
    if (lcbClx == 0) {
        if (ccpText > 0) {
            val fcMin = i32At(word, 0x18)
            val fcMac = i32At(word, 0x1C)
            if (fcMin < 0 || fcMac < fcMin || fcMac > word.size) throw IOException("legacy Word text range is invalid")
            val raw = word.copyOfRange(fcMin, fcMac)
            val utf16 = raw.size.toLong() >= ccpText.toLong() * 2L && looksUtf16(raw, ccpText)
            val count = if (utf16) ccpText else minOf(ccpText, raw.size)
            budget.charge(count.toLong())
            val text = if (utf16) {
                String(raw, 0, ccpText * 2, StandardCharsets.UTF_16LE)
            } else {
                String(raw, 0, count, ansi)
            }
            decodeWordText(text, writer)
        }
    } else {
        decodePieceTable(table, fcClx, lcbClx, word, ccpText, ansi, writer, budget)
    }
    return writer.finish()
}

/** ANSI code page of a Word 97-2003 compressed text piece, from the document language id. */
private fun wordAnsiCharset(lid: Int): Charset {
    val primary = lid and 0x03FF
    val name = when {
        lid == 0x0C1A -> "windows-1251"
        primary in setOf(0x02, 0x19, 0x22, 0x23) -> "windows-1251"
        primary in setOf(0x05, 0x0E, 0x15, 0x18, 0x1A, 0x1B, 0x1C, 0x24) -> "windows-1250"
        primary == 0x1F -> "windows-1254"
        primary == 0x08 -> "windows-1253"
        primary == 0x0D -> "windows-1255"
        primary == 0x01 || primary == 0x29 -> "windows-1256"
        primary in setOf(0x25, 0x26, 0x27) -> "windows-1257"
        primary == 0x2A -> "windows-1258"
        primary == 0x1E -> "windows-874"
        else -> return CP1252
    }
    return try {
        Charset.forName(name)
    } catch (_: Exception) {
        CP1252
    }
}

private fun looksUtf16(raw: ByteArray, chars: Int): Boolean {
    if (chars <= 0 || raw.size.toLong() < chars.toLong() * 2L) return false
    var ascii = 0
    val sample = minOf(chars, 256)
    for (i in 0 until sample) {
        val low = raw[i * 2].toInt() and 0xFF
        val high = raw[i * 2 + 1].toInt() and 0xFF
        if (high == 0 && low in 0x09..0x7E || low == 0 && high in 0x09..0x7E) ascii++
    }
    return ascii * 2 >= sample
}

private fun decodePieceTable(
    table: ByteArray, fcClx: Int, lcbClx: Int, word: ByteArray, ccpText: Int, ansi: Charset,
    writer: OfficeWriter, budget: OfficeCharBudget,
) {
    var pos = fcClx
    val end = fcClx + lcbClx
    while (pos < end) {
        when (table[pos].toInt() and 0xFF) {
            1 -> {
                if (pos + 3 > end) throw IOException("malformed Word piece table")
                val cb = u16At(table, pos + 1)
                pos += 3 + cb
                if (pos > end) throw IOException("malformed Word piece table")
            }
            2 -> {
                if (pos + 5 > end) throw IOException("malformed Word piece table")
                val lcb = i32At(table, pos + 1)
                val dataStart = pos + 5
                if (lcb < 4 || dataStart.toLong() + lcb.toLong() > end.toLong()) {
                    throw IOException("malformed Word piece table")
                }
                val pieces = (lcb - 4) / 12
                if ((lcb - 4) % 12 != 0) throw IOException("malformed Word piece table")
                if (pieces == 0) {
                    if (ccpText > 0) throw IOException("legacy Word piece table is empty")
                    return
                }
                val cpsStart = dataStart
                val pcdsStart = cpsStart + (pieces + 1) * 4
                var previous = -1
                for (i in 0..pieces) {
                    val cp = i32At(table, cpsStart + i * 4)
                    if (cp < 0 || cp < previous) throw IOException("malformed Word character positions")
                    previous = cp
                }
                val lastCp = i32At(table, cpsStart + pieces * 4)
                if (ccpText > lastCp) throw IOException("legacy Word piece table ends early")
                for (i in 0 until pieces) {
                    val cpStart = i32At(table, cpsStart + i * 4)
                    if (cpStart >= ccpText) break
                    val cpEnd = i32At(table, cpsStart + (i + 1) * 4)
                    if (cpEnd <= cpStart) throw IOException("malformed Word piece length")
                    val clippedEnd = minOf(cpEnd, ccpText)
                    val chars = clippedEnd - cpStart
                    val pcd = pcdsStart + i * 8
                    val fcValue = i32At(table, pcd + 2)
                    val compressed = fcValue and 0x40000000 != 0
                    val fc = fcValue and 0x3FFFFFFF
                    if (compressed) {
                        val byteOffset = fc / 2
                        if (byteOffset.toLong() + chars.toLong() > word.size.toLong()) {
                            throw IOException("Word text piece is outside the document")
                        }
                    } else {
                        val byteOffset = fc
                        if (byteOffset.toLong() + chars.toLong() * 2L > word.size.toLong()) {
                            throw IOException("Word text piece is outside the document")
                        }
                    }
                    budget.charge(chars.toLong())
                    val text = if (compressed) {
                        String(word, fc / 2, chars, ansi)
                    } else {
                        String(word, fc, chars * 2, StandardCharsets.UTF_16LE)
                    }
                    decodeWordText(text, writer)
                }
                return
            }
            else -> throw IOException("malformed Word piece table")
        }
    }
    if (ccpText > 0) throw IOException("legacy Word piece table is missing")
}

private fun decodeWordText(text: String, writer: OfficeWriter) {
    val fields = ArrayList<Int>()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        i++
        when (c) {
            '\u0013' -> if (fields.size < 64) fields.add(0)
            '\u0014' -> if (fields.isNotEmpty()) fields[fields.size - 1] = 1
            '\u0015' -> if (fields.isNotEmpty()) fields.removeAt(fields.size - 1)
            '\r' -> {
                if (fields.none { it == 0 }) writer.endParagraph()
            }
            '\u0007' -> if (fields.none { it == 0 }) writer.append("\t")
            '\t' -> if (fields.none { it == 0 }) writer.append("\t")
            '\u000B', '\u000C' -> if (fields.none { it == 0 }) writer.newline()
            '\u001E' -> if (fields.none { it == 0 }) writer.append("-")
            '\u001F' -> {}
            else -> {
                if (fields.none { it == 0 } && (c.code >= 0x20 && c != '\u007F' || c == '\u00A0')) {
                    writer.append(c.toString())
                }
            }
        }
    }
}

private fun u16At(source: ByteArray, offset: Int): Int {
    if (offset < 0 || offset + 2 > source.size) throw IOException("truncated Word document")
    return (source[offset].toInt() and 0xFF) or ((source[offset + 1].toInt() and 0xFF) shl 8)
}

private fun i32At(source: ByteArray, offset: Int): Int {
    if (offset < 0 || offset + 4 > source.size) throw IOException("truncated Word document")
    return (source[offset].toInt() and 0xFF) or
        ((source[offset + 1].toInt() and 0xFF) shl 8) or
        ((source[offset + 2].toInt() and 0xFF) shl 16) or
        ((source[offset + 3].toInt() and 0xFF) shl 24)
}
