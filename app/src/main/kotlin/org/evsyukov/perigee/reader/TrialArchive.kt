package org.evsyukov.perigee.reader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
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
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException

/** An EPUB the trial reader will not open: malformed, oversized or carrying active content. */
class InvalidEpubException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Bounded structural validation of a local EPUB before it is indexed or shown in the trial WebView.
 *
 * This is deliberately not an EPUB validator: it checks the container, package manifest, spine,
 * archive bounds and the absence of active content (scripts in manifest items, XHTML or SVG and
 * event-handler attributes). It never extracts entries and never follows external references.
 */
object TrialArchive {
    /** Largest archive file read by the trial. Copies are capped lower by the import layer. */
    const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 128L * 1024 * 1024
    const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
    const val MAX_ENTRIES = 4096
    const val MAX_NAME_LENGTH = 512
    const val MAX_XML_BYTES = 4L * 1024 * 1024
    const val MAX_COMPRESSION_RATIO = 200L

    private const val MIMETYPE = "application/epub+zip"
    private const val CONTAINER = "META-INF/container.xml"
    private const val OPF_MEDIA_TYPE = "application/oebps-package+xml"

    /** Bounds used by tests and by the public [validate]. */
    internal data class Limits(
        val maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        val maxTotalUncompressedBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        val maxEntryBytes: Long = MAX_ENTRY_BYTES,
        val maxEntries: Int = MAX_ENTRIES,
        val maxNameLength: Int = MAX_NAME_LENGTH,
        val maxXmlBytes: Long = MAX_XML_BYTES,
        val maxCompressionRatio: Long = MAX_COMPRESSION_RATIO,
    )

    internal val DEFAULT_LIMITS = Limits()

    private class Entry(val entry: ZipEntry, val name: String, val directory: Boolean, val size: Long)

    private class ManifestItem(val path: String, val mediaType: String)

    /**
     * Validates [file] as an EPUB the trial can safely pass to foliate-js.
     *
     * @throws InvalidEpubException when the archive is unreadable, outside the bounds, malformed or
     * contains scripts or other active content.
     */
    fun validate(file: File) = validate(file, DEFAULT_LIMITS)

    internal fun validate(file: File, limits: Limits) {
        if (!file.isFile) throw invalid("not a regular file")
        val length = file.length()
        if (length <= 0 || length > limits.maxArchiveBytes) {
            throw invalid("archive size is outside the allowed bounds")
        }
        val zip = try {
            ZipFile(file)
        } catch (e: ZipException) {
            throw invalid("not a readable EPUB archive", e)
        } catch (e: IOException) {
            throw invalid("cannot open the EPUB archive", e)
        }
        try {
            zip.use { open -> validateZip(open, limits) }
        } catch (e: InvalidEpubException) {
            throw e
        } catch (e: IOException) {
            throw invalid("cannot read the EPUB archive", e)
        }
        checkRawMimetype(file)
    }

    private fun validateZip(zip: ZipFile, limits: Limits) {
        val entries = ArrayList<Entry>()
        val byName = HashMap<String, Entry>()
        var totalDeclared = 0L
        val enumeration = zip.entries()
        while (enumeration.hasMoreElements()) {
            val entry = enumeration.nextElement()
            if (entries.size >= limits.maxEntries) throw invalid("too many archive entries")
            val name = entry.name ?: throw invalid("archive entry has no name")
            validateName(name, limits)
            if (name.contains(':')) throw invalid("unsafe archive entry name")
            if (extension(name) in SCRIPT_EXTENSIONS) throw invalid("script resource in archive")
            val directory = entry.isDirectory || name.endsWith('/')
            if (directory && entry.size > 0) throw invalid("directory entry carries data")
            if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
                throw invalid("unsupported compression method")
            }
            val size = entry.size
            if (size < 0) throw invalid("archive entry has no size")
            val compressed = entry.compressedSize
            if (compressed < 0) throw invalid("archive entry has no compressed size")
            if (size > limits.maxEntryBytes) throw invalid("archive entry is too large")
            if (entry.crc < 0) throw invalid("archive entry has no checksum")
            totalDeclared += size
            if (totalDeclared > limits.maxTotalUncompressedBytes) throw invalid("archive expands too far")
            if (size > 0) {
                if (compressed == 0L) throw invalid("archive entry has an invalid compressed size")
                val allowed = if (compressed > Long.MAX_VALUE / limits.maxCompressionRatio) Long.MAX_VALUE
                else compressed * limits.maxCompressionRatio
                if (size > allowed) throw invalid("archive entry expands too far")
            }
            val info = Entry(entry, name, directory, size)
            val wasExtra = entry.extra
            if (info.name == "mimetype" && wasExtra != null && wasExtra.isNotEmpty()) {
                throw invalid("mimetype entry must not carry an extra field")
            }
            if (byName.put(name, info) != null) throw invalid("duplicate archive entry")
            entries.add(info)
        }
        if (entries.isEmpty()) throw invalid("empty archive")

        val first = entries.first()
        if (first.name != "mimetype" || first.directory) throw invalid("mimetype is not the first entry")
        if (first.entry.method != ZipEntry.STORED || first.size != MIMETYPE.length.toLong() ||
            first.entry.compressedSize != first.size
        ) throw invalid("mimetype entry is not stored as EPUB requires")

        var totalRead = 0L
        var mimetype: ByteArray? = null
        for (info in entries) {
            if (info.directory) continue
            val bytes = readEntry(zip, info, limits, totalRead, if (info.name == "mimetype") MIMETYPE.length.toLong() else null)
            if (info.name == "mimetype") mimetype = bytes
            totalRead += info.size
        }
        if (mimetype == null || !mimetype.contentEquals(MIMETYPE.toByteArray(StandardCharsets.US_ASCII))) {
            throw invalid("mimetype content is not application/epub+zip")
        }

        val container = byName[CONTAINER] ?: throw invalid("missing META-INF/container.xml")
        if (container.directory) throw invalid("container.xml is not a file")
        val containerDoc = parseXml(CONTAINER, readNamed(zip, container, limits.maxXmlBytes))
        scanActiveContent(containerDoc, CONTAINER)
        val rootfile = descendants(containerDoc.documentElement, "rootfile").singleOrNull()
            ?: throw invalid("expected a single package document")
        if (rootfile.namespaceURI != "urn:oasis:names:tc:opendocument:xmlns:container" ||
            rootfile.getAttribute("media-type") != OPF_MEDIA_TYPE
        ) throw invalid("invalid package declaration")
        val opfPath = archivePath(rootfile.getAttribute("full-path"))
        val opf = byName[opfPath] ?: throw invalid("package document is missing")
        if (opf.directory) throw invalid("package document is not a file")

        val opfDoc = parseXml(opfPath, readNamed(zip, opf, limits.maxXmlBytes))
        scanActiveContent(opfDoc, opfPath)
        val packageRoot = opfDoc.documentElement ?: throw invalid("package document has no root")
        if (!localName(packageRoot).equals("package", ignoreCase = true)) {
            throw invalid("package document has the wrong root")
        }
        val manifest = childElements(packageRoot, "manifest").firstOrNull()
            ?: throw invalid("package document has no manifest")
        val items = HashMap<String, ManifestItem>()
        val manifestEls = childElements(manifest, "item")
        if (manifestEls.isEmpty()) throw invalid("manifest is empty")
        for (item in manifestEls) {
            val id = attribute(item, "id")?.trim().orEmpty()
            val href = attribute(item, "href")?.trim().orEmpty()
            val media = attribute(item, "media-type")?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val properties = attribute(item, "properties").orEmpty()
            if (id.isEmpty() || href.isEmpty() || media.isEmpty()) throw invalid("manifest item is incomplete")
            if (id in items) throw invalid("duplicate manifest id")
            if (isScriptMediaType(media)) throw invalid("script manifest item")
            if (properties.split(Regex("\\s+")).any { it.equals("scripted", true) || it.equals("remote-resources", true) }) {
                throw invalid("active or remote manifest item")
            }
            val path = resolveHref(opfPath, href)
            val entry = byName[path] ?: throw invalid("manifest resource is missing")
            if (entry.directory) throw invalid("manifest resource is a directory")
            items[id] = ManifestItem(path, media)
        }

        val spine = childElements(packageRoot, "spine").firstOrNull()
            ?: throw invalid("package document has no spine")
        val refs = childElements(spine, "itemref")
        if (refs.isEmpty()) throw invalid("spine is empty")
        for (ref in refs) {
            val idref = attribute(ref, "idref")?.trim().orEmpty()
            val item = items[idref] ?: throw invalid("spine points at an unknown manifest item")
            if (isScriptMediaType(item.mediaType)) throw invalid("script spine item")
        }

        val documents = LinkedHashSet<String>()
        val styles = LinkedHashSet<String>()
        for (info in entries) {
            if (info.directory || info.name == "mimetype") continue
            when (extension(info.name)) {
                "xhtml", "xht", "html", "htm", "svg", "xml", "opf", "ncx", "smil" -> documents.add(info.name)
                "css" -> styles.add(info.name)
            }
        }
        for (item in items.values) {
            if (item.mediaType in DOCUMENT_MEDIA_TYPES) documents.add(item.path)
            if (item.mediaType == "text/css") styles.add(item.path)
        }
        for (name in documents) {
            val info = byName[name] ?: continue
            if (info.directory) continue
            if (info.size > limits.maxXmlBytes) throw invalid("XML document is too large: $name")
            val doc = parseXml(name, readNamed(zip, info, limits.maxXmlBytes))
            scanActiveContent(doc, name)
        }
        for (name in styles) {
            val info = byName[name] ?: continue
            if (info.directory) continue
            if (info.size > limits.maxXmlBytes) throw invalid("style document is too large: $name")
            val text = decodeText(readNamed(zip, info, limits.maxXmlBytes))
            val normalized = text.filterNot { it.code <= 0x20 || it.code == 0x7f }.lowercase(Locale.ROOT)
            if ("javascript:" in normalized || "vbscript:" in normalized ||
                "expression(" in normalized || "-moz-binding" in normalized
            ) throw invalid("active style content")
        }
    }

    private fun checkRawMimetype(file: File) {
        val header = ByteArray(30 + 8 + MIMETYPE.length)
        var read = 0
        file.inputStream().use { input ->
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n < 0) break
                read += n
            }
        }
        if (read != header.size || u32(header, 0) != 0x04034b50L) throw invalid("archive does not start with a local file header")
        val flags = u16(header, 6)
        if (flags and 0x09 != 0 || u16(header, 8) != 0 ||
            u32(header, 18) != MIMETYPE.length.toLong() || u32(header, 22) != MIMETYPE.length.toLong() ||
            u16(header, 26) != 8 || u16(header, 28) != 0 ||
            !header.copyOfRange(30, 38).contentEquals("mimetype".toByteArray(StandardCharsets.US_ASCII)) ||
            !header.copyOfRange(38, header.size).contentEquals(MIMETYPE.toByteArray(StandardCharsets.US_ASCII))
        ) throw invalid("mimetype entry is not the first stored entry")
    }

    private fun readEntry(zip: ZipFile, info: Entry, limits: Limits, alreadyRead: Long, keepLimit: Long?): ByteArray? {
        val input = try {
            zip.getInputStream(info.entry)
        } catch (e: IOException) {
            throw invalid("cannot read archive entry", e)
        }
        input.use { stream ->
            val buffer = ByteArray(32 * 1024)
            val crc = CRC32()
            val out = if (keepLimit != null) ByteArrayOutputStream() else null
            var count = 0L
            while (true) {
                val n = try {
                    stream.read(buffer)
                } catch (e: IOException) {
                    throw invalid("damaged archive entry", e)
                }
                if (n < 0) break
                count += n
                if (count > info.size || count > limits.maxEntryBytes || alreadyRead + count > limits.maxTotalUncompressedBytes) {
                    throw invalid("archive entry expands outside the allowed bounds")
                }
                crc.update(buffer, 0, n)
                if (out != null) {
                    if (count > keepLimit!!) throw invalid("archive document is too large")
                    out.write(buffer, 0, n)
                }
            }
            if (count != info.size) throw invalid("archive entry size does not match its header")
            if (info.entry.crc >= 0 && crc.value != info.entry.crc) throw invalid("archive entry checksum failed")
            return out?.toByteArray()
        }
    }

    private fun readNamed(zip: ZipFile, info: Entry, limit: Long): ByteArray {
        if (info.size > limit) throw invalid("archive document is too large")
        return try {
            zip.getInputStream(info.entry).use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw invalid("archive document is too large")
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: IOException) {
            if (e is InvalidEpubException) throw e
            throw invalid("cannot read archive entry", e)
        }
    }

    private fun validateName(name: String, limits: Limits) {
        if (name.isEmpty() || name.length > limits.maxNameLength) throw invalid("archive entry name is outside the allowed length")
        if (name.any { it.code < 0x20 || it.code == 0x7f }) throw invalid("archive entry name has control characters")
        if (name.startsWith('/') || name.contains('\\') || name.contains('\u0000')) throw invalid("unsafe archive entry path")
        val body = name.removeSuffix("/")
        if (body.isEmpty()) throw invalid("unsafe archive entry path")
        for (segment in body.split('/')) {
            if (segment.isEmpty() || segment == "." || segment == ".." || segment.length > 255) {
                throw invalid("unsafe archive entry path")
            }
        }
    }

    private fun archivePath(value: String): String {
        val path = value.trim()
        if (path.isEmpty() || path.startsWith('/') || path.contains('\\') || path.contains('\u0000') || path.contains(':')) {
            throw invalid("unsafe package document path")
        }
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) throw invalid("unsafe package document path")
        return path
    }

    private fun resolveHref(opfPath: String, href: String): String {
        if (href.isEmpty() || href.contains('?') || href.contains('#')) throw invalid("unsafe manifest href")
        if (EXTERNAL_SCHEME.containsMatchIn(href) || href.startsWith("//") || href.startsWith('/') || href.contains('\\')) {
            throw invalid("external manifest resource")
        }
        val decoded = percentDecode(href)
        if (decoded.isEmpty() || decoded.startsWith('/') || decoded.contains('\\') || decoded.contains('\u0000')) {
            throw invalid("unsafe manifest href")
        }
        val base = opfPath.substringBeforeLast('/', "")
        val joined = if (base.isEmpty()) decoded else "$base/$decoded"
        val out = ArrayList<String>()
        for (part in joined.split('/')) {
            when (part) {
                ".", "" -> Unit
                ".." -> {
                    if (out.isEmpty()) throw invalid("manifest href escapes the archive")
                    out.removeAt(out.lastIndex)
                }
                else -> {
                    if (part.contains(':')) throw invalid("unsafe manifest href")
                    out.add(part)
                }
            }
        }
        if (out.isEmpty()) throw invalid("empty manifest href")
        return out.joinToString("/")
    }

    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%') {
                if (i + 2 >= value.length) throw invalid("bad percent escape in manifest href")
                val high = hex(value[i + 1])
                val low = hex(value[i + 2])
                if (high < 0 || low < 0) throw invalid("bad percent escape in manifest href")
                out.write((high shl 4) or low)
                i += 3
            } else {
                out.write(c.toString().toByteArray(StandardCharsets.UTF_8))
                i++
            }
        }
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (e: IOException) {
            throw invalid("bad UTF-8 in manifest href", e)
        }
    }

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun extension(name: String): String {
        val slash = name.lastIndexOf('/')
        val dot = name.lastIndexOf('.')
        return if (dot <= slash + 1 || dot == name.lastIndex) "" else name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    private fun isScriptMediaType(media: String): Boolean =
        media.contains("javascript") || media.contains("ecmascript") || media == "application/wasm"

    private fun parseXml(name: String, bytes: ByteArray): Document {
        if (hasEntityDeclaration(bytes)) throw invalid("XML entity declarations are not allowed in $name")
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        setFeature(factory, "http://xml.org/sax/features/external-general-entities", false)
        setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val builder = try {
            factory.newDocumentBuilder()
        } catch (e: ParserConfigurationException) {
            throw invalid("cannot configure XML parser", e)
        }
        builder.setErrorHandler(object : ErrorHandler {
            override fun warning(e: SAXParseException) = Unit
            override fun error(e: SAXParseException) = throw e
            override fun fatalError(e: SAXParseException) = throw e
        })
        return try {
            builder.parse(ByteArrayInputStream(bytes))
        } catch (e: SAXException) {
            throw invalid("malformed XML in $name", e)
        } catch (e: IOException) {
            throw invalid("cannot read XML in $name", e)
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
        val text = xmlText(bytes).lowercase(Locale.ROOT)
        return "<!entity" in text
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

    private fun decodeText(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        else -> String(bytes, StandardCharsets.UTF_8)
    }

    private fun scanActiveContent(doc: Document, name: String) {
        val root = doc.documentElement ?: throw invalid("XML document has no root")
        val stack = ArrayDeque<Node>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            if (node !is Element) continue
            val local = localName(node).lowercase(Locale.ROOT)
            if (local in ACTIVE_ELEMENTS) throw invalid("active <$local> element in $name")
            if (local == "meta") {
                val httpEquiv = attribute(node, "http-equiv")
                if (httpEquiv?.trim()?.equals("refresh", ignoreCase = true) == true) {
                    throw invalid("meta refresh is not allowed in $name")
                }
            }
            val attrs = node.attributes
            for (i in 0 until attrs.length) {
                val attr = attrs.item(i)
                val attrName = (attr.localName ?: attr.nodeName ?: "").substringAfter(':').lowercase(Locale.ROOT)
                if (attrName.startsWith("on")) throw invalid("event handler attribute in $name")
                if (hasActiveScheme(attr.nodeValue.orEmpty())) throw invalid("active URL in $name")
            }
            var child = node.firstChild
            while (child != null) {
                if (child is Element) stack.addLast(child)
                child = child.nextSibling
            }
        }
    }

    private fun hasActiveScheme(value: String): Boolean {
        val normalized = buildString(value.length) {
            for (c in value) if (c.code > 0x20 && c.code != 0x7f) append(c.lowercaseChar())
        }
        return "javascript:" in normalized || "vbscript:" in normalized || "data:text/html" in normalized
    }

    private fun localName(node: Node): String =
        (node.localName ?: node.nodeName ?: "").substringAfter(':')

    private fun attribute(element: Element, name: String): String? {
        if (element.hasAttribute(name)) return element.getAttribute(name)
        val attrs = element.attributes
        for (i in 0 until attrs.length) {
            val attr = attrs.item(i)
            if ((attr.localName ?: attr.nodeName ?: "").substringAfter(':').equals(name, ignoreCase = true)) {
                return attr.nodeValue
            }
        }
        return null
    }

    private fun childElements(parent: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        var child = parent.firstChild
        while (child != null) {
            if (child is Element && localName(child).equals(name, ignoreCase = true)) out.add(child)
            child = child.nextSibling
        }
        return out
    }

    private fun descendants(root: Element?, name: String): List<Element> {
        if (root == null) return emptyList()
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
            if (localName(node).equals(name, ignoreCase = true)) out.add(node)
            var next = node.firstChild
            while (next != null) {
                stack.addLast(next)
                next = next.nextSibling
            }
        }
        return out
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private fun invalid(message: String, cause: Throwable? = null): InvalidEpubException =
        InvalidEpubException(message, cause)

    private val EXTERNAL_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val SCRIPT_EXTENSIONS = setOf("js", "mjs", "cjs", "wasm")
    private val ACTIVE_ELEMENTS = setOf(
        "script", "iframe", "frame", "frameset", "object", "embed", "applet", "handler", "base",
    )
    private val DOCUMENT_MEDIA_TYPES = setOf(
        "application/xhtml+xml", "text/html", "image/svg+xml", "application/xml", "text/xml",
        "application/oebps-package+xml", "application/x-dtbncx+xml", "application/smil+xml",
    )
}
