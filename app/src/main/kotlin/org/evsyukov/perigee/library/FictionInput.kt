package org.evsyukov.perigee.library

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException

/**
 * Extracts readable plain text for an FB2, zipped FB2 (`fb2.zip`) or FB3 book.
 *
 * The result contains text only: no XML/HTML tags, entities, attributes, links, pictures, styles
 * or binary payloads, and no active content or external references. Logical blocks (headings,
 * paragraphs, poem lines, list items and table rows) are separated by `\n`; whitespace inside a
 * block is collapsed to single spaces. Characters illegal in XML 1.0 are dropped. The caller
 * wraps the text as an EPUB and escapes it there. Input and output are bounded; malformed,
 * oversized, unsafe or unsupported input throws [IOException].
 *
 * @param file a regular FB2 document, a zip holding exactly one `.fb2` file, or an FB3 package.
 * @param format `fb2`, `fb2.zip` or `fb3` (case-insensitive); any other value is rejected.
 * @return plain text of at most [FictionInput.MAX_OUTPUT_CHARS] characters.
 * @throws IOException when the format is unsupported, the file is unreadable, empty or too large,
 * the archive or XML is malformed or unsafe, or the book has no readable text or grows past the
 * output bound.
 */
internal fun fictionText(file: File, format: String): String = FictionInput.text(file, format)

internal object FictionInput {
    /** Largest input file accepted, matching the trial import copy cap. */
    const val MAX_FILE_BYTES = 32L * 1024 * 1024

    /** Largest FB2 document or FB3 body XML parsed (bytes). */
    const val MAX_XML_BYTES = 8L * 1024 * 1024

    /** Largest relationship XML parsed from an FB3 package (bytes). */
    const val MAX_RELS_BYTES = 1L * 1024 * 1024

    /** Largest plain text returned (UTF-16 code units). */
    const val MAX_OUTPUT_CHARS = 4 * 1024 * 1024

    const val MAX_ARCHIVE_ENTRIES = 4096
    const val MAX_ARCHIVE_ENTRY_BYTES = 32L * 1024 * 1024
    const val MAX_ARCHIVE_TOTAL_BYTES = 128L * 1024 * 1024
    const val MAX_COMPRESSION_RATIO = 200L
    const val MAX_NAME_LENGTH = 512
    const val MAX_DEPTH = 256

    fun text(file: File, format: String): String {
        val kind = format.trim().lowercase(Locale.ROOT).removePrefix(".")
        if (kind != "fb2" && kind != "fb2.zip" && kind != "fb3") {
            throw IOException("unsupported fiction format: $format")
        }
        if (!file.isFile) throw IOException("not a regular file")
        val length = file.length()
        if (length <= 0 || length > MAX_FILE_BYTES) {
            throw IOException("file size is outside the allowed bounds")
        }
        val document = when (kind) {
            "fb2" -> parseXml("FB2 book", readFileBounded(file, MAX_XML_BYTES, "FB2 document is too large"))
            "fb2.zip" -> parseXml("FB2 book", readFb2Archive(file))
            else -> readFb3Document(file)
        }
        val root = document.documentElement ?: throw IOException("$kind document has no root")
        val expectedRoot = if (kind == "fb3") "fb3-body" else "fictionbook"
        if (tagOf(root) != expectedRoot) throw IOException("$kind document has the wrong root element")
        val output = Output()
        FictionWriter(output).write(root)
        if (!output.hasText) throw IOException("fiction book has no readable text")
        return output.toString()
    }

    private fun readFileBounded(file: File, limit: Long, what: String): ByteArray {
        if (file.length() > limit) throw IOException(what)
        file.inputStream().use { input ->
            val out = ByteArrayOutputStream(minOf(file.length(), limit).toInt().coerceAtLeast(0))
            val buffer = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > limit) throw IOException(what)
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun readFb2Archive(file: File): ByteArray {
        val zip = openZip(file, "FB2")
        return zip.use { archive ->
            val entries = readArchiveEntries(archive)
            var target: ArchiveEntry? = null
            for (entry in entries) {
                if (entry.directory) continue
                if (target != null || !entry.name.endsWith(".fb2", ignoreCase = true)) {
                    throw IOException("FB2 archive does not hold exactly one FB2 file")
                }
                target = entry
            }
            val fb2 = target ?: throw IOException("FB2 archive does not hold exactly one FB2 file")
            readEntryStrict(archive, fb2, MAX_XML_BYTES, "FB2 document is too large")
        }
    }

    private fun readFb3Document(file: File): Document {
        val zip = openZip(file, "FB3")
        return zip.use { archive ->
            val entries = readArchiveEntries(archive)
            val body = findFb3Body(archive, entries)
            val bytes = readEntryStrict(archive, body, MAX_XML_BYTES, "FB3 body document is too large")
            parseXml("FB3 body", bytes)
        }
    }

    private fun openZip(file: File, what: String): ZipFile = try {
        ZipFile(file)
    } catch (e: ZipException) {
        throw IOException("not a readable $what archive", e)
    } catch (e: IOException) {
        throw IOException("cannot open the $what archive", e)
    }

    private class ArchiveEntry(val entry: ZipEntry, val name: String, val directory: Boolean)

    private fun readArchiveEntries(zip: ZipFile): List<ArchiveEntry> {
        val entries = ArrayList<ArchiveEntry>()
        val names = HashSet<String>()
        var total = 0L
        val enumeration = zip.entries()
        while (enumeration.hasMoreElements()) {
            val entry = enumeration.nextElement()
            if (entries.size >= MAX_ARCHIVE_ENTRIES) throw IOException("too many archive entries")
            val name = entry.name ?: throw IOException("archive entry has no name")
            validateArchiveName(name)
            val directory = entry.isDirectory || name.endsWith('/')
            if (directory && entry.size > 0) throw IOException("directory entry carries data")
            if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
                throw IOException("unsupported compression method")
            }
            val size = entry.size
            val compressed = entry.compressedSize
            if (size < 0) throw IOException("archive entry has no size")
            if (compressed < 0) throw IOException("archive entry has no compressed size")
            if (size > MAX_ARCHIVE_ENTRY_BYTES) throw IOException("archive entry is too large")
            if (size > 0) {
                if (compressed == 0L) throw IOException("archive entry has an invalid compressed size")
                val allowed = if (compressed > Long.MAX_VALUE / MAX_COMPRESSION_RATIO) Long.MAX_VALUE
                else compressed * MAX_COMPRESSION_RATIO
                if (size > allowed) throw IOException("archive entry expands too far")
            }
            total += size
            if (total > MAX_ARCHIVE_TOTAL_BYTES) throw IOException("archive expands too far")
            if (!names.add(name)) throw IOException("duplicate archive entry")
            entries.add(ArchiveEntry(entry, name, directory))
        }
        if (entries.isEmpty()) throw IOException("empty archive")
        return entries
    }

    private fun validateArchiveName(name: String) {
        if (name.isEmpty() || name.length > MAX_NAME_LENGTH) {
            throw IOException("archive entry name is outside the allowed length")
        }
        if (name.any { it.code < 0x20 || it.code == 0x7f }) {
            throw IOException("archive entry name has control characters")
        }
        if (name.startsWith('/') || name.contains('\\') || name.contains('\u0000')) {
            throw IOException("unsafe archive entry path")
        }
        if (name.contains(':')) throw IOException("unsafe archive entry name")
        val body = name.removeSuffix("/")
        if (body.isEmpty()) throw IOException("unsafe archive entry path")
        for (segment in body.split('/')) {
            if (segment.isEmpty() || segment == "." || segment == ".." || segment.length > 255) {
                throw IOException("unsafe archive entry path")
            }
        }
    }

    private fun readEntryStrict(zip: ZipFile, entry: ArchiveEntry, limit: Long, what: String): ByteArray {
        if (entry.entry.size > limit) throw IOException(what)
        val stream = try {
            zip.getInputStream(entry.entry)
        } catch (e: IOException) {
            throw IOException("cannot read archive entry", e)
        }
        stream.use { input ->
            val out = ByteArrayOutputStream(minOf(entry.entry.size, limit).toInt().coerceAtLeast(0))
            val buffer = ByteArray(32 * 1024)
            val crc = CRC32()
            var total = 0L
            while (true) {
                val n = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    throw IOException("damaged archive entry", e)
                }
                if (n < 0) break
                total += n
                if (total > limit || total > entry.entry.size) {
                    throw IOException("archive entry expands outside the allowed bounds")
                }
                crc.update(buffer, 0, n)
                out.write(buffer, 0, n)
            }
            if (total != entry.entry.size) throw IOException("archive entry size does not match its header")
            if (entry.entry.crc >= 0 && crc.value != entry.entry.crc) {
                throw IOException("archive entry checksum failed")
            }
            return out.toByteArray()
        }
    }

    private class Relationship(val kind: String, val target: String, val external: Boolean)

    private fun findFb3Body(zip: ZipFile, entries: List<ArchiveEntry>): ArchiveEntry {
        val byName = HashMap<String, ArchiveEntry>()
        val byLower = HashMap<String, ArchiveEntry>()
        for (entry in entries) {
            if (entry.directory) continue
            byName[entry.name] = entry
            val lower = entry.name.lowercase(Locale.ROOT)
            if (lower !in byLower) byLower[lower] = entry
        }
        fun lookup(path: String): ArchiveEntry? {
            byName[path]?.let { return it }
            byLower[path.lowercase(Locale.ROOT)]?.let { return it }
            val decoded = percentDecode(path)
            if (decoded != path) {
                byName[decoded]?.let { return it }
                byLower[decoded.lowercase(Locale.ROOT)]?.let { return it }
            }
            return null
        }

        val rootRels = lookup("_rels/.rels")
        if (rootRels != null) {
            val book = readRelationships(zip, rootRels)
                .firstOrNull { it.kind.equals("Book", ignoreCase = true) }
            if (book != null) {
                if (book.external) throw IOException("external FB3 relationship is not allowed")
                val descriptionPath = resolveOpcPath("", book.target)
                val description = lookup(descriptionPath)
                    ?: throw IOException("FB3 description document is missing")
                val descriptionRels = lookup(relsPathFor(description.name))
                if (descriptionRels != null) {
                    val bodyRel = readRelationships(zip, descriptionRels)
                        .firstOrNull { it.kind.equals("body", ignoreCase = true) }
                    if (bodyRel != null) {
                        if (bodyRel.external) throw IOException("external FB3 relationship is not allowed")
                        val base = description.name.substringBeforeLast('/', "")
                        val bodyPath = resolveOpcPath(base, bodyRel.target)
                        return lookup(bodyPath) ?: throw IOException("FB3 body resource is missing")
                    }
                }
            }
        }
        lookup("fb3/body.xml")?.let { return it }
        val candidates = entries.filter {
            !it.directory && (it.name == "body.xml" || it.name.endsWith("/body.xml", ignoreCase = true))
        }
        if (candidates.size == 1) return candidates[0]
        throw IOException("FB3 body document is missing")
    }

    private fun readRelationships(zip: ZipFile, entry: ArchiveEntry): List<Relationship> {
        val bytes = readEntryStrict(zip, entry, MAX_RELS_BYTES, "FB3 relationships are too large")
        val document = parseXml("FB3 relationships", bytes)
        val root = document.documentElement ?: throw IOException("FB3 relationships have no root")
        if (tagOf(root) != "relationships") throw IOException("FB3 relationships have the wrong root element")
        val out = ArrayList<Relationship>()
        for (element in descendantsNamed(root, "relationship")) {
            val type = attributeOf(element, "Type").orEmpty().trim()
            val target = attributeOf(element, "Target").orEmpty().trim()
            val kind = type.substringAfterLast('/')
            if (kind.isEmpty() || target.isEmpty()) continue
            val external = attributeOf(element, "TargetMode")?.trim()?.equals("External", ignoreCase = true) == true
            out.add(Relationship(kind, target, external))
        }
        return out
    }

    private fun relsPathFor(partPath: String): String {
        val dir = partPath.substringBeforeLast('/', "")
        val name = partPath.substringAfterLast('/')
        return if (dir.isEmpty()) "_rels/$name.rels" else "$dir/_rels/$name.rels"
    }

    private fun resolveOpcPath(baseDir: String, targetRaw: String): String {
        val target = targetRaw.trim()
        if (target.isEmpty() || target.any { it.code < 0x20 || it.code == 0x7f } ||
            target.contains('\\') || target.contains('\u0000')
        ) throw IOException("unsafe FB3 relationship target")
        if (target.startsWith("//") || EXTERNAL_SCHEME.containsMatchIn(target) ||
            target.contains('?') || target.contains('#')
        ) throw IOException("external or unsafe FB3 relationship target")
        val out = ArrayList<String>()
        if (!target.startsWith('/')) {
            for (part in baseDir.split('/')) if (part.isNotEmpty()) out.add(part)
        }
        for (part in target.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> {
                    if (out.isEmpty()) throw IOException("unsafe FB3 relationship target")
                    out.removeAt(out.lastIndex)
                }
                else -> {
                    if (part.length > 255 || part.contains(':')) {
                        throw IOException("unsafe FB3 relationship target")
                    }
                    out.add(part)
                }
            }
        }
        if (out.isEmpty()) throw IOException("unsafe FB3 relationship target")
        return out.joinToString("/")
    }

    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val high = hex(value[i + 1])
                val low = hex(value[i + 2])
                if (high >= 0 && low >= 0) {
                    out.write((high shl 4) or low)
                    i += 3
                    continue
                }
            }
            out.write(c.toString().toByteArray(StandardCharsets.UTF_8))
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun parseXml(name: String, bytes: ByteArray): Document {
        if (bytes.isEmpty()) throw IOException("empty XML in $name")
        if (hasEntityDeclaration(bytes)) throw IOException("XML entity declarations are not allowed in $name")
        checkTrialXml(bytes)
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        factory.isValidating = false
        setFeature(factory, "http://xml.org/sax/features/external-general-entities", false)
        setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        setFeature(factory, "http://javax.xml.XMLConstants/feature/secure-processing", true)
        try {
            factory.isXIncludeAware = false
        } catch (_: UnsupportedOperationException) {
        } catch (_: AbstractMethodError) {
        }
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
            throw IOException("XML in $name is nested too deeply", e)
        }
    }

    private fun setFeature(factory: DocumentBuilderFactory, feature: String, value: Boolean) {
        try {
            factory.setFeature(feature, value)
        } catch (_: ParserConfigurationException) {
            // Older platform parsers may not know every feature; the entity pre-scan below
            // and disabling external entities are kept as far as the platform allows.
        } catch (_: AbstractMethodError) {
        }
    }

    private fun hasEntityDeclaration(bytes: ByteArray): Boolean {
        return "<!entity" in xmlText(bytes).lowercase(Locale.ROOT)
    }

    private fun xmlText(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
            }
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
            }
            if (bytes.size >= 4 && bytes[0] == 0x3C.toByte() && bytes[1] == 0.toByte() &&
                bytes[2] == 0x3F.toByte() && bytes[3] == 0.toByte()
            ) return String(bytes, StandardCharsets.UTF_16LE)
            if (bytes.size >= 4 && bytes[0] == 0.toByte() && bytes[1] == 0x3C.toByte() &&
                bytes[2] == 0.toByte() && bytes[3] == 0x3F.toByte()
            ) return String(bytes, StandardCharsets.UTF_16BE)
        }
        return String(bytes, StandardCharsets.ISO_8859_1)
    }

    private val EXTERNAL_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
}

private class Output(private val limit: Int = FictionInput.MAX_OUTPUT_CHARS) {
    private val builder = StringBuilder()
    private var pendingSpace = false
    private var lineHasContent = false
    var hasText = false
        private set

    fun appendText(text: CharSequence) {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val size = Character.charCount(cp)
            i += size
            if (!isXmlChar(cp) || cp == 0xFEFF) continue
            if (Character.isWhitespace(cp)) {
                if (lineHasContent) pendingSpace = true
                continue
            }
            if (pendingSpace) {
                ensure(1)
                builder.append(' ')
                pendingSpace = false
            }
            ensure(size)
            builder.appendCodePoint(cp)
            lineHasContent = true
            hasText = true
        }
    }

    fun requestSpace() {
        if (lineHasContent) pendingSpace = true
    }

    fun endLine() {
        pendingSpace = false
        if (!lineHasContent) return
        ensure(1)
        builder.append('\n')
        lineHasContent = false
    }

    fun appendPre(text: CharSequence) {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val size = Character.charCount(cp)
            i += size
            if (!isXmlChar(cp) || cp == 0xFEFF) continue
            when (cp) {
                '\r'.code -> Unit
                '\n'.code -> endLine()
                ' '.code, '\t'.code -> if (lineHasContent) {
                    ensure(size)
                    builder.appendCodePoint(cp)
                }
                else -> {
                    pendingSpace = false
                    ensure(size)
                    builder.appendCodePoint(cp)
                    lineHasContent = true
                    hasText = true
                }
            }
        }
    }

    private fun ensure(extra: Int) {
        if (builder.length + extra > limit) throw IOException("converted text is too large")
    }

    override fun toString(): String {
        var end = builder.length
        while (end > 0 && builder[end - 1] == '\n') end--
        return builder.substring(0, end)
    }
}

private fun isXmlChar(cp: Int): Boolean =
    cp == 0x9 || cp == 0xA || cp == 0xD ||
        (cp in 0x20..0xD7FF) || (cp in 0xE000..0xFFFD) || (cp in 0x10000..0x10FFFF)

private fun tagOf(element: Element): String =
    (element.localName ?: element.nodeName ?: "").substringAfter(':').lowercase(Locale.ROOT)

private fun attributeOf(element: Element, name: String): String? {
    if (element.hasAttribute(name)) return element.getAttribute(name)
    val attributes = element.attributes
    for (i in 0 until attributes.length) {
        val attr = attributes.item(i)
        val attrName = (attr.localName ?: attr.nodeName ?: "").substringAfter(':')
        if (attrName.equals(name, ignoreCase = true)) return attr.nodeValue
    }
    return null
}

private fun descendantsNamed(root: Element, name: String): List<Element> {
    val out = ArrayList<Element>()
    val stack = ArrayDeque<Node>()
    var child = root.firstChild
    while (child != null) {
        stack.addLast(child)
        child = child.nextSibling
    }
    while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        if (node !is Element) continue
        if (tagOf(node) == name) out.add(node)
        var next = node.firstChild
        while (next != null) {
            stack.addLast(next)
            next = next.nextSibling
        }
    }
    return out
}

private fun containsText(node: Node): Boolean {
    val stack = ArrayDeque<Node>()
    var child = node.firstChild
    while (child != null) {
        stack.addLast(child)
        child = child.nextSibling
    }
    while (stack.isNotEmpty()) {
        val current = stack.removeLast()
        when (current.nodeType) {
            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> if (current.nodeValue.orEmpty().isNotBlank()) return true
            Node.ELEMENT_NODE -> {
                var next = current.firstChild
                while (next != null) {
                    stack.addLast(next)
                    next = next.nextSibling
                }
            }
        }
    }
    return false
}

private class FictionWriter(private val out: Output) {
    private var depth = 0

    fun write(root: Element) {
        writeBlockChildren(root, 0)
    }

    private fun enter() {
        if (depth >= FictionInput.MAX_DEPTH) throw IOException("book is nested too deeply")
        depth++
    }

    private fun leave() {
        depth--
    }

    private fun writeBlockChildren(parent: Node, sectionDepth: Int) {
        var child = parent.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val text = child.nodeValue.orEmpty()
                    if (text.isNotBlank()) {
                        out.appendText(text)
                        out.endLine()
                    }
                }
                Node.ELEMENT_NODE -> writeBlockElement(child as Element, sectionDepth)
            }
            child = child.nextSibling
        }
    }

    private fun writeBlockElement(element: Element, sectionDepth: Int) {
        enter()
        try {
            val tag = tagOf(element)
            if (tag in SKIP_ELEMENTS) return
            when (tag) {
                "section" -> writeSection(element, sectionDepth)
                "body", "div" -> writeBlockChildren(element, sectionDepth)
                "p", "v" -> writeParagraph(element)
                "subtitle" -> if (hasBlockChild(element)) writeBlockChildren(element, sectionDepth)
                else writeParagraph(element)
                "title" -> writeTitleBlock(element, sectionDepth)
                "epigraph", "cite", "annotation", "blockquote" -> writeBlockquote(element, sectionDepth)
                "poem" -> writePoem(element, sectionDepth)
                "stanza" -> writeStanza(element, sectionDepth)
                "text-author", "subscription", "date" -> {
                    if (hasBlockChild(element)) writeBlockChildren(element, sectionDepth)
                    else writeParagraph(element)
                }
                "empty-line", "br" -> out.endLine()
                "table" -> writeTable(element, sectionDepth)
                "tr" -> writeTableRow(element)
                "ol", "ul" -> writeList(element, sectionDepth)
                "li" -> writeListItem(element, sectionDepth)
                "pre" -> writePre(element)
                "notes" -> writeNotes(element, sectionDepth)
                "notebody" -> writeNoteBody(element, sectionDepth + 1)
                "style" -> if (attributeOf(element, "name") != null) writeParagraph(element)
                else -> {
                    if (tag in INLINE_TAGS) writeParagraph(element)
                    else if (hasBlockChild(element)) writeBlockChildren(element, sectionDepth)
                    else writeParagraph(element)
                }
            }
        } finally {
            leave()
        }
    }

    private fun writeSection(element: Element, sectionDepth: Int) {
        writeBlockChildren(element, sectionDepth + 1)
    }

    private fun writeParagraph(element: Element) {
        if (!containsText(element)) return
        writeInlineChildren(element)
        out.endLine()
    }

    private fun writeBlockquote(element: Element, sectionDepth: Int) {
        if (!containsText(element)) return
        var child = element.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val text = child.nodeValue.orEmpty()
                    if (text.isNotBlank()) {
                        out.appendText(text)
                        out.endLine()
                    }
                }
                Node.ELEMENT_NODE -> {
                    val el = child as Element
                    val tag = tagOf(el)
                    if (tag !in SKIP_ELEMENTS) {
                        if (tag == "title") writeTitleBlock(el, sectionDepth)
                        else writeBlockElement(el, sectionDepth)
                    }
                }
            }
            child = child.nextSibling
        }
    }

    private fun writePoem(element: Element, sectionDepth: Int) {
        if (!containsText(element)) return
        writePoemChildren(element, sectionDepth)
    }

    private fun writeStanza(element: Element, sectionDepth: Int) {
        enter()
        try {
            writePoemChildren(element, sectionDepth)
        } finally {
            leave()
        }
    }

    private fun writePoemChildren(element: Element, sectionDepth: Int) {
        var child = element.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val text = child.nodeValue.orEmpty()
                    if (text.isNotBlank()) {
                        out.appendText(text)
                        out.endLine()
                    }
                }
                Node.ELEMENT_NODE -> {
                    val el = child as Element
                    val tag = tagOf(el)
                    if (tag !in SKIP_ELEMENTS) {
                        when (tag) {
                            "title" -> writeTitleBlock(el, sectionDepth)
                            "epigraph" -> writeBlockquote(el, sectionDepth)
                            "stanza" -> writeStanza(el, sectionDepth)
                            "v", "p" -> writeParagraph(el)
                            "br", "empty-line" -> out.endLine()
                            else -> writeBlockElement(el, sectionDepth)
                        }
                    }
                }
            }
            child = child.nextSibling
        }
    }

    private fun writeList(element: Element, sectionDepth: Int) {
        if (!containsText(element)) return
        var child = element.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val text = child.nodeValue.orEmpty()
                    if (text.isNotBlank()) {
                        out.appendText(text)
                        out.endLine()
                    }
                }
                Node.ELEMENT_NODE -> {
                    val el = child as Element
                    val tag = tagOf(el)
                    if (tag !in SKIP_ELEMENTS) {
                        if (tag == "li") writeListItem(el, sectionDepth)
                        else writeBlockElement(el, sectionDepth)
                    }
                }
            }
            child = child.nextSibling
        }
    }

    private fun writeListItem(element: Element, sectionDepth: Int) {
        if (!containsText(element)) return
        if (hasBlockChild(element)) writeBlockChildren(element, sectionDepth)
        else writeInlineChildren(element)
        out.endLine()
    }

    private fun writeNotes(element: Element, sectionDepth: Int) {
        if (!containsText(element)) return
        var child = element.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val text = child.nodeValue.orEmpty()
                    if (text.isNotBlank()) {
                        out.appendText(text)
                        out.endLine()
                    }
                }
                Node.ELEMENT_NODE -> {
                    val el = child as Element
                    val tag = tagOf(el)
                    if (tag !in SKIP_ELEMENTS) {
                        when (tag) {
                            "title" -> writeTitleBlock(el, 0)
                            "notebody" -> writeNoteBody(el, sectionDepth + 1)
                            else -> writeBlockElement(el, sectionDepth)
                        }
                    }
                }
            }
            child = child.nextSibling
        }
    }

    private fun writeNoteBody(element: Element, sectionDepth: Int) {
        writeBlockChildren(element, sectionDepth)
    }

    private fun writeTable(element: Element, sectionDepth: Int) {
        if (!containsText(element)) return
        var child = element.firstChild
        while (child != null) {
            if (child is Element) {
                val el = child
                val tag = tagOf(el)
                when (tag) {
                    "title" -> if (containsText(el)) {
                        writeInlineFlattened(el)
                        out.endLine()
                    }
                    "tr" -> writeTableRow(el)
                    "thead", "tbody", "tfoot" -> writeTableSections(el)
                    else -> if (tag !in SKIP_ELEMENTS) writeBlockElement(el, sectionDepth)
                }
            }
            child = child.nextSibling
        }
    }

    private fun writeTableSections(element: Element) {
        var row = element.firstChild
        while (row != null) {
            if (row is Element && tagOf(row) == "tr") writeTableRow(row)
            row = row.nextSibling
        }
    }

    private fun writeTableRow(element: Element) {
        if (!containsText(element)) return
        var wroteCell = false
        var child = element.firstChild
        while (child != null) {
            if (child is Element) {
                val cell = child
                val tag = tagOf(cell)
                if ((tag == "th" || tag == "td") && containsText(cell)) {
                    if (wroteCell) out.requestSpace()
                    writeInlineFlattened(cell)
                    wroteCell = true
                }
            }
            child = child.nextSibling
        }
        out.endLine()
    }

    private fun writePre(element: Element) {
        if (!containsText(element)) return
        writePreNode(element)
        out.endLine()
    }

    private fun writePreNode(node: Node) {
        enter()
        try {
            var child = node.firstChild
            while (child != null) {
                when (child.nodeType) {
                    Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> out.appendPre(child.nodeValue.orEmpty())
                    Node.ELEMENT_NODE -> {
                        val el = child as Element
                        val tag = tagOf(el)
                        if (tag !in SKIP_ELEMENTS) {
                            when (tag) {
                                "br" -> out.endLine()
                                "p", "title" -> {
                                    writeInlineChildren(el)
                                    out.endLine()
                                }
                                else -> writePreNode(el)
                            }
                        }
                    }
                }
                child = child.nextSibling
            }
        } finally {
            leave()
        }
    }

    private fun writeTitleBlock(element: Element, sectionDepth: Int) {
        if (!containsText(element)) return
        if (titleHasBlockElement(element)) {
            writeBlockChildren(element, sectionDepth)
            return
        }
        writeTitleLines(element)
    }

    private fun writeTitleLines(title: Element) {
        var hasLineChildren = false
        var child = title.firstChild
        while (child != null) {
            if (child is Element && (tagOf(child) == "p" || tagOf(child) == "br")) {
                hasLineChildren = true
                break
            }
            child = child.nextSibling
        }
        if (!hasLineChildren) {
            writeInlineChildren(title)
            out.endLine()
            return
        }
        child = title.firstChild
        while (child != null) {
            when {
                child is Element && tagOf(child) == "p" -> {
                    val el = child
                    if (containsText(el)) {
                        writeInlineChildren(el)
                        out.endLine()
                    }
                }
                child is Element && tagOf(child) == "br" -> out.endLine()
                child is Element -> {
                    val el = child
                    if (tagOf(el) !in SKIP_ELEMENTS) writeInlineElement(el)
                }
                else -> {
                    val text = child.nodeValue.orEmpty()
                    if (text.isNotBlank()) out.appendText(text)
                }
            }
            child = child.nextSibling
        }
        out.endLine()
    }

    private fun writeInlineChildren(parent: Node) {
        var child = parent.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> out.appendText(child.nodeValue.orEmpty())
                Node.ELEMENT_NODE -> writeInlineElement(child as Element)
            }
            child = child.nextSibling
        }
    }

    private fun writeInlineElement(element: Element) {
        enter()
        try {
            val tag = tagOf(element)
            if (tag in SKIP_ELEMENTS) return
            when (tag) {
                "br" -> out.endLine()
                "style" -> if (attributeOf(element, "name") != null) writeInlineChildren(element)
                else -> writeInlineChildren(element)
            }
        } finally {
            leave()
        }
    }

    private fun writeInlineFlattened(node: Node) {
        enter()
        try {
            var child = node.firstChild
            while (child != null) {
                when (child.nodeType) {
                    Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> out.appendText(child.nodeValue.orEmpty())
                    Node.ELEMENT_NODE -> {
                        val el = child as Element
                        val tag = tagOf(el)
                        if (tag !in SKIP_ELEMENTS) {
                            if (tag == "br") out.requestSpace() else writeInlineFlattened(el)
                        }
                    }
                }
                child = child.nextSibling
            }
        } finally {
            leave()
        }
    }

    private fun titleHasBlockElement(title: Element): Boolean {
        var child = title.firstChild
        while (child != null) {
            if (child is Element && tagOf(child) !in TITLE_NONBLOCK) return true
            child = child.nextSibling
        }
        return false
    }

    private fun hasBlockChild(element: Element): Boolean {
        var child = element.firstChild
        while (child != null) {
            if (child is Element && tagOf(child) in BLOCK_TAGS) return true
            child = child.nextSibling
        }
        return false
    }
}

private val SKIP_ELEMENTS = setOf(
    "script", "iframe", "frame", "frameset", "object", "embed", "applet", "handler", "base", "link",
    "meta", "noscript", "template", "binary", "description", "stylesheet", "image", "img", "marker",
    "paper-page-break", "clipped",
)

private val TITLE_NONBLOCK = setOf(
    "p", "br", "strong", "em", "emphasis", "strikethrough", "sub", "sup", "code", "span",
    "smallcaps", "spacing", "underline", "a", "style", "note", "img", "image",
)

private val INLINE_TAGS = setOf(
    "strong", "em", "emphasis", "strikethrough", "sub", "sup", "code", "a", "span", "note",
    "underline", "spacing", "smallcaps", "style",
)

private val BLOCK_TAGS = setOf(
    "body", "section", "div", "p", "title", "subtitle", "epigraph", "cite", "annotation", "poem",
    "stanza", "v", "text-author", "subscription", "date", "table", "tr", "td", "th", "ol", "ul", "li",
    "pre", "blockquote", "notes", "notebody", "empty-line",
)
