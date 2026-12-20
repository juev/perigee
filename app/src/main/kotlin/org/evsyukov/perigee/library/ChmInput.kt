package org.evsyukov.perigee.library

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale

/** Largest CHM read here. The file is read into memory once, so this also bounds that copy. */
private const val CHM_MAX_INPUT_BYTES = 4L * 1024 * 1024

/** Largest text returned for one CHM. */
private const val CHM_MAX_OUTPUT_CHARS = 4 * 1024 * 1024

/** Bound on the decompressed MSCompressed content (input is already capped at 4 MiB). */
private const val CHM_MAX_CONTENT_BYTES = 64L * 1024 * 1024

/** Bound on one extracted content object. Larger topics are skipped rather than inflating memory. */
private const val CHM_MAX_ENTRY_BYTES = 8L * 1024 * 1024

private const val CHM_MAX_METADATA_BYTES = 4L * 1024 * 1024
private const val CHM_MAX_ENTRIES = 100_000
private const val CHM_MAX_PATH_BYTES = 1024
private const val CHM_MAX_PAGES = 65_536
private const val CHM_MAX_TOPICS = 8_192

/** Cumulative bytes returned by entry reads, including TOC files and repeated path aliases. */
private const val CHM_MAX_TOTAL_READ_BYTES = 64L * 1024 * 1024

/** Cumulative decompressed bytes, including repeated decoding of the same blocks. */
private const val CHM_MAX_DECOMPRESSED_BYTES = 64L * 1024 * 1024

private fun chmInvalid(reason: String): Nothing = throw IOException("Invalid CHM: $reason")

private fun chmUnsupported(reason: String): Nothing = throw IOException("Unsupported CHM: $reason")

/**
 * Extracts readable text from a Microsoft Compiled HTML Help (.chm) book without native code,
 * network access or external resources.
 *
 * The archive is parsed directly: ITSF/ITSP headers, the PMGL directory, uncompressed entries and
 * MSCompressed content (LZX with the CHM reset table and Intel E8 transform). HTML topics are
 * decoded locally and reduced to plain text in table-of-contents order when a .hhc file gives one,
 * otherwise in path order. Scripts, styles, images, media and external URLs are never fetched.
 *
 * @throws IOException when [file] is missing, not a CHM, damaged, exceeds the bounds or uses
 * compression this reader cannot decode.
 */
internal fun chmText(file: File): String {
    if (!file.isFile) throw IOException("Invalid CHM: not a regular file")
    val length = file.length()
    if (length <= 0L || length > CHM_MAX_INPUT_BYTES) {
        throw IOException("Invalid CHM: file size is outside the allowed bounds")
    }
    val bytes = readChmFile(file)
    val book = ChmBook(bytes)
    val candidates = book.topicEntries()
    if (candidates.isEmpty()) throw IOException("Unsupported CHM: no HTML topics")
    if (candidates.size > CHM_MAX_TOPICS) throw IOException("Too many topics")
    val ordered = orderTopics(book, candidates)
    val out = StringBuilder()
    var lastKey: String? = null
    for ((entry, title) in ordered) {
        if (entry.key == lastKey) continue
        lastKey = entry.key
        if (entry.entry.length !in 1..CHM_MAX_ENTRY_BYTES.toLong()) throw IOException("CHM topic size")
        val raw = book.read(entry.entry)
        val html = decodeChmHtml(raw)
        val body = chmHtmlText(html)
        if (body.isEmpty()) continue
        var section = if (title.isNotBlank() && !startsWithTitle(body, title)) {
            val firstLine = title.trim()
            if (firstLine.isEmpty()) body else "$firstLine\n\n$body"
        } else body
        // Keep a blank line between topics without letting an oversized book grow past the cap.
        if (out.isNotEmpty()) section = "\n\n$section"
        if (section.length > CHM_MAX_OUTPUT_CHARS - out.length) throw IOException("CHM text too long")
        out.append(section)
    }
    val text = out.toString().trim()
    if (text.isEmpty()) throw IOException("Unsupported CHM: no readable text")
    return text
}

private fun readChmFile(file: File): ByteArray {
    try {
        FileInputStream(file).use { input ->
            val length = file.length()
            if (length <= 0L || length > CHM_MAX_INPUT_BYTES) {
                throw IOException("Invalid CHM: file size is outside the allowed bounds")
            }
            val data = ByteArray(length.toInt())
            var position = 0
            while (position < data.size) {
                val n = input.read(data, position, data.size - position)
                if (n < 0) throw IOException("Invalid CHM: truncated file")
                position += n
            }
            if (input.read() >= 0) throw IOException("Invalid CHM: file changed while reading")
            return data
        }
    } catch (e: IOException) {
        throw e
    } catch (e: SecurityException) {
        throw IOException("Invalid CHM: cannot read file", e)
    }
}

private fun startsWithTitle(body: String, title: String): Boolean {
    val first = body.lineSequence().firstOrNull()?.trim().orEmpty()
    val wanted = title.trim()
    return first.equals(wanted, ignoreCase = true)
}

private data class ChmEntry(
    val key: String,
    val path: String,
    val space: Int,
    val start: Long,
    val length: Long,
)

private class ChmBook(private val data: ByteArray) {
    private val size = data.size
    private var dirOffset = 0L
    private var dirLength = 0L
    private var dataOffset = 0L
    private var blockLength = 0
    private var indexRoot = -1
    private var indexHead = -1
    private val entries = LinkedHashMap<String, ChmEntry>()
    private var totalReadBytes = 0L
    private var compressed: ChmCompression? = null
    private var compressionFailure: IOException? = null

    init {
        parseHeaders()
        readDirectory()
        openCompression()
    }

    private fun u8(off: Long): Int {
        if (off < 0 || off >= size) chmInvalid("truncated")
        return data[off.toInt()].toInt() and 0xff
    }

    private fun u16(off: Long): Int = u8(off) or (u8(off + 1) shl 8)

    private fun u32(off: Long): Long =
        u8(off).toLong() or (u8(off + 1).toLong() shl 8) or
            (u8(off + 2).toLong() shl 16) or (u8(off + 3).toLong() shl 24)

    private fun i32(off: Long): Int = u32(off).toInt()

    private fun u64(off: Long): Long {
        val lo = u32(off)
        val hi = u32(off + 4)
        if (hi and 0x80000000L != 0L) chmInvalid("offset out of range")
        return lo or (hi shl 32)
    }

    private fun signature(off: Long): String {
        if (off < 0 || off + 4 > size) chmInvalid("truncated header")
        val chars = CharArray(4)
        for (i in 0 until 4) chars[i] = (u8(off + i).toChar())
        return String(chars)
    }

    private fun slice(off: Long, len: Long): ByteArray {
        if (off < 0 || len < 0 || off > size || len > size - off) chmInvalid("entry outside file")
        if (len > Int.MAX_VALUE) chmUnsupported("entry too large")
        return data.copyOfRange(off.toInt(), (off + len).toInt())
    }

    private fun parseHeaders() {
        if (size < 0x58) chmInvalid("file is too short")
        if (signature(0) != "ITSF") chmInvalid("missing ITSF signature")
        val version = i32(4)
        if (version != 2 && version != 3) chmUnsupported("ITSF version $version")
        val headerLength = u32(8)
        if (headerLength < (if (version == 3) 0x60L else 0x58L)) chmInvalid("short ITSF header")
        dirOffset = u64(0x48)
        dirLength = u64(0x50)
        dataOffset = if (version == 3) u64(0x58) else dirOffset + dirLength
        if (dirLength < 0x54 || dirOffset > size || dirLength > size - dirOffset) {
            chmInvalid("directory outside file")
        }
        if (dataOffset < 0 || dataOffset > size) chmInvalid("data section outside file")
        if (signature(dirOffset) != "ITSP") chmInvalid("missing ITSP directory header")
        if (i32(dirOffset + 4) != 1) chmUnsupported("ITSP directory version")
        val itspLength = i32(dirOffset + 8)
        if (itspLength != 0x54) chmInvalid("bad ITSP header length")
        val rawBlockLength = u32(dirOffset + 0x10)
        if (rawBlockLength < 0x100L || rawBlockLength > 0x10000L) chmInvalid("bad directory block size")
        blockLength = rawBlockLength.toInt()
        indexRoot = i32(dirOffset + 0x1c)
        indexHead = i32(dirOffset + 0x20)
        if (indexHead < 0) indexHead = indexRoot
        if (indexRoot < 0) indexRoot = indexHead
        if (indexHead < 0) chmInvalid("empty directory")
        dirOffset += itspLength
        dirLength -= itspLength
        if (dirLength < blockLength.toLong()) chmInvalid("directory is shorter than one block")
    }

    private fun readDirectory() {
        val visited = HashSet<Int>()
        var page = indexHead
        var count = 0
        while (page >= 0) {
            if (visited.size >= CHM_MAX_PAGES) chmInvalid("too many directory pages")
            if (!visited.add(page)) chmInvalid("directory page loop")
            val pageOffset = dirOffset + page.toLong() * blockLength
            if (page < 0 || pageOffset < dirOffset || pageOffset > dirOffset + dirLength - blockLength) {
                chmInvalid("directory page outside section")
            }
            val sig = signature(pageOffset)
            if (sig != "PMGL") chmInvalid("unexpected directory page $sig")
            val freeSpace = u32(pageOffset + 4)
            if (freeSpace > blockLength.toLong()) chmInvalid("bad directory free space")
            val end = pageOffset + blockLength - freeSpace
            if (end < pageOffset + 0x14) chmInvalid("bad directory entry area")
            var pos = pageOffset + 0x14
            while (pos < end) {
                val nameLen = readCWord(pos)
                pos = nameLen.second
                if (nameLen.first <= 0 || nameLen.first > CHM_MAX_PATH_BYTES || nameLen.first > end - pos) {
                    chmInvalid("bad directory entry name")
                }
                val path = decodeUtf8Strict(slice(pos, nameLen.first)) ?: chmInvalid("bad directory name")
                pos += nameLen.first
                val space = readCWord(pos)
                pos = space.second
                val start = readCWord(pos)
                pos = start.second
                val length = readCWord(pos)
                pos = length.second
                if (space.first < 0 || space.first > 1) chmUnsupported("storage space ${space.first}")
                if (start.first < 0 || length.first < 0) chmInvalid("bad directory entry bounds")
                if (count++ >= CHM_MAX_ENTRIES) chmInvalid("too many directory entries")
                val key = canonicalPath(path)
                entries[key] = ChmEntry(key, path, space.first.toInt(), start.first, length.first)
            }
            page = i32(pageOffset + 0x10)
        }
        if (entries.isEmpty()) chmInvalid("empty directory")
    }

    private fun readCWord(start: Long): Pair<Long, Long> {
        var pos = start
        var accum = 0L
        var steps = 0
        while (true) {
            if (steps++ > 8) chmInvalid("bad compressed integer")
            val temp = u8(pos++)
            if (temp >= 0x80) {
                accum = (accum shl 7) + (temp and 0x7f)
                if (accum > 0x7fffffffL) chmInvalid("compressed integer too large")
            } else {
                return ((accum shl 7) + temp) to pos
            }
        }
    }

    private fun openCompression() {
        val content = findMeta("/mscompressed/content")
        val control = findMeta("/mscompressed/controldata")
        val resetEntry = entries.values.firstOrNull { entry ->
            entry.key.startsWith("::dataspace/storage/mscompressed/") &&
                entry.key.endsWith("/instancedata/resettable")
        }
        if (content == null || control == null || resetEntry == null) {
            compressionFailure = IOException("Unsupported CHM: LZX metadata is missing")
            return
        }
        try {
            if (content.space != 0 || control.space != 0 || resetEntry.space != 0) {
                chmUnsupported("compressed LZX metadata")
            }
            compressed = ChmCompression(content, control, resetEntry)
        } catch (e: IOException) {
            compressionFailure = e
        }
    }

    private fun findMeta(suffix: String): ChmEntry? =
        entries.values.firstOrNull {
            it.key.startsWith("::dataspace/storage/mscompressed/") && it.key.endsWith(suffix)
        }

    fun allEntries(): Collection<ChmEntry> = entries.values

    fun read(entry: ChmEntry, maxBytes: Long = CHM_MAX_ENTRY_BYTES): ByteArray {
        if (entry.length < 0L || entry.length > maxBytes) {
            throw IOException("Unsupported CHM: entry is too large")
        }
        if (entry.length > Int.MAX_VALUE) throw IOException("Unsupported CHM: entry is too large")
        if (entry.length > CHM_MAX_TOTAL_READ_BYTES - totalReadBytes) {
            throw IOException("CHM read limit exceeded")
        }
        totalReadBytes += entry.length
        return when (entry.space) {
            0 -> slice(checkedDataStart(entry), entry.length)
            1 -> {
                val c = compressed ?: throw (compressionFailure
                    ?: IOException("Unsupported CHM: LZX metadata is missing"))
                c.read(entry)
            }
            else -> chmUnsupported("storage space ${entry.space}")
        }
    }

    fun readMetadata(entry: ChmEntry, maxBytes: Long): ByteArray {
        if (entry.space != 0) chmUnsupported("compressed metadata")
        if (entry.length < 0 || entry.length > maxBytes) chmUnsupported("metadata is too large")
        return slice(checkedDataStart(entry), entry.length)
    }

    private fun checkedDataStart(entry: ChmEntry): Long {
        if (entry.start < 0 || dataOffset > size || entry.start > size - dataOffset) {
            chmInvalid("entry start outside data section")
        }
        val absolute = dataOffset + entry.start
        if (entry.length < 0 || entry.length > size - absolute) chmInvalid("entry extends past file")
        return absolute
    }

    fun topicEntries(): List<ChmEntry> = entries.values.filter { entry ->
        entry.space <= 1 && entry.length > 0 && isHtmlPath(entry.path)
    }

    fun lookup(path: String): ChmEntry? = entries[canonicalPath(path)]

    private inner class ChmCompression(
        private val contentEntry: ChmEntry,
        controlEntry: ChmEntry,
        resetEntry: ChmEntry,
    ) {
        private val blockCount: Int
        private val blockLength: Int
        private val uncompressedLength: Long
        private val compressedLength: Long
        private val resetBlockCount: Int
        private val windowBits: Int
        private val windowSize: Int
        private val offsets: LongArray
        private val contentStart: Long
        private val cache = object : LinkedHashMap<Int, ByteArray>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?): Boolean =
                size > 8
        }
        private val lzx: ChmLzx
        private var lastBlock = -1
        private var lastIntervalStart = -1
        private var decompressedBytes = 0L

        init {
            val control = readMetadata(controlEntry, 256)
            if (control.size < 0x18) chmUnsupported("short LZX control data")
            if (ascii(control, 4, 4) != "LZXC") chmInvalid("missing LZXC signature")
            val controlVersion = le32(control, 8)
            val rawReset = le32(control, 0x0c).toLong() and 0xffffffffL
            val rawWindow = le32(control, 0x10).toLong() and 0xffffffffL
            val windowsPerReset = le32(control, 0x14).toLong() and 0xffffffffL
            if (controlVersion != 1 && controlVersion != 2) chmUnsupported("LZX control version $controlVersion")
            val scale = if (controlVersion == 2) 0x8000L else 1L
            val resetInterval = rawReset * scale
            val window = rawWindow * scale
            if (resetInterval <= 0L || window < 0x8000L || window > 0x200000L || (window and (window - 1)) != 0L) {
                chmUnsupported("LZX window or reset interval")
            }
            if (resetInterval % (window / 2) != 0L || windowsPerReset <= 0L) {
                chmUnsupported("LZX reset interval")
            }
            val ratio = resetInterval / (window / 2)
            val resetBlocks = ratio * windowsPerReset
            if (resetBlocks <= 0L) chmUnsupported("LZX reset interval")
            resetBlockCount = if (resetBlocks > Int.MAX_VALUE) Int.MAX_VALUE else resetBlocks.toInt()
            windowSize = window.toInt()
            windowBits = Integer.numberOfTrailingZeros(windowSize)
            lzx = ChmLzx(windowSize, windowBits)

            val reset = readMetadata(resetEntry, CHM_MAX_METADATA_BYTES)
            if (reset.size < 0x28) chmInvalid("short LZX reset table")
            if (le32(reset, 0) != 2) chmUnsupported("LZX reset table version")
            val count = le32(reset, 4).toLong() and 0xffffffffL
            val tableOffset = le32(reset, 0x0c).toLong() and 0xffffffffL
            uncompressedLength = le64(reset, 0x10)
            compressedLength = le64(reset, 0x18)
            val block = le64(reset, 0x20)
            if (count <= 0L || count > 1_000_000L) chmUnsupported("LZX block count")
            if (block <= 0L || block > window || block > (1L shl 21)) chmUnsupported("LZX block size")
            if (tableOffset < 0x28L || tableOffset > reset.size || count > (reset.size - tableOffset) / 8L) {
                chmInvalid("LZX reset table outside metadata")
            }
            if (uncompressedLength < 0L || uncompressedLength > CHM_MAX_CONTENT_BYTES) {
                chmUnsupported("decompressed content is too large")
            }
            if (compressedLength < 0L || compressedLength > contentEntry.length) chmInvalid("compressed length")
            if (count * block < uncompressedLength) chmInvalid("reset table does not cover content")
            blockCount = count.toInt()
            blockLength = block.toInt()
            offsets = LongArray(blockCount)
            var previous = 0L
            for (i in 0 until blockCount) {
                val off = le64(reset, tableOffset.toInt() + i * 8)
                if (off < previous || off > compressedLength) chmInvalid("bad reset table offset")
                offsets[i] = off
                previous = off
            }
            if (offsets[0] < 0L) chmInvalid("bad reset table offset")
            contentStart = checkedDataStart(contentEntry)
        }

        fun read(entry: ChmEntry): ByteArray {
            if (entry.start < 0 || entry.start > uncompressedLength ||
                entry.length < 0 || entry.length > uncompressedLength - entry.start
            ) {
                chmInvalid("compressed entry outside content")
            }
            if (entry.length > CHM_MAX_ENTRY_BYTES || entry.length > Int.MAX_VALUE) {
                chmUnsupported("entry is too large")
            }
            val out = ByteArray(entry.length.toInt())
            var position = entry.start
            var written = 0
            while (written < out.size) {
                val block = (position / blockLength).toInt()
                if (block < 0 || block >= blockCount) chmInvalid("block outside content")
                val offset = (position % blockLength).toInt()
                val take = minOf(out.size - written, blockLength - offset)
                val decoded = decodeBlock(block)
                if (offset + take > decoded.size) chmInvalid("short decompressed block")
                System.arraycopy(decoded, offset, out, written, take)
                written += take
                position += take
            }
            return out
        }

        private fun compressedBlock(block: Int): ByteArray {
            val start = offsets[block]
            val end = if (block < blockCount - 1) offsets[block + 1] else compressedLength
            if (start < 0 || end < start || end > contentEntry.length) chmInvalid("compressed block bounds")
            val length = end - start
            if (length <= 0 || length > CHM_MAX_INPUT_BYTES) chmInvalid("compressed block size")
            val absolute = contentStart + start
            if (absolute < 0 || absolute > size || length > size - absolute) chmInvalid("compressed block outside file")
            return data.copyOfRange(absolute.toInt(), (absolute + length).toInt())
        }

        private fun decodeBlock(block: Int): ByteArray {
            cache[block]?.let { return it }
            val intervalStart = (block / resetBlockCount) * resetBlockCount
            var next: Int
            if (lastIntervalStart == intervalStart && lastBlock in intervalStart until block) {
                next = lastBlock + 1
            } else {
                lzx.reset()
                lastBlock = intervalStart - 1
                lastIntervalStart = intervalStart
                next = intervalStart
            }
            while (next <= block) {
                if (blockLength.toLong() > CHM_MAX_DECOMPRESSED_BYTES - decompressedBytes) {
                    throw IOException("CHM decompression limit exceeded")
                }
                decompressedBytes += blockLength.toLong()
                val raw = compressedBlock(next)
                val decoded = lzx.decompress(raw, blockLength)
                cache[next] = decoded
                lastBlock = next
                // Keep the final offset bounded by the reset table's uncompressed length.
                if (next == block) return decoded
                next++
            }
            return cache[block] ?: chmInvalid("missing compressed block")
        }

        private fun ascii(bytes: ByteArray, off: Int, len: Int): String? {
            if (off < 0 || len < 0 || off > bytes.size - len) return null
            val chars = CharArray(len)
            for (i in 0 until len) chars[i] = (bytes[off + i].toInt() and 0xff).toChar()
            return String(chars)
        }

        private fun le32(bytes: ByteArray, off: Int): Int {
            if (off < 0 || off > bytes.size - 4) chmInvalid("truncated metadata")
            return (bytes[off].toInt() and 0xff) or ((bytes[off + 1].toInt() and 0xff) shl 8) or
                ((bytes[off + 2].toInt() and 0xff) shl 16) or ((bytes[off + 3].toInt() and 0xff) shl 24)
        }

        private fun le64(bytes: ByteArray, off: Int): Long {
            val lo = le32(bytes, off).toLong() and 0xffffffffL
            val hi = le32(bytes, off + 4).toLong() and 0xffffffffL
            if (hi and 0x80000000L != 0L) chmInvalid("metadata offset out of range")
            return lo or (hi shl 32)
        }
    }
}

private fun isHtmlPath(path: String): Boolean {
    val lower = path.lowercase(Locale.ROOT)
    if (lower.startsWith("::") || lower.startsWith("/#") || lower.startsWith("/$") || lower.endsWith("/")) {
        return false
    }
    return lower.endsWith(".htm") || lower.endsWith(".html") || lower.endsWith(".xhtml")
}

private fun canonicalPath(raw: String): String {
    var path = raw.replace('\\', '/')
    if (path.startsWith("::")) return path.lowercase(Locale.ROOT)
    if (!path.startsWith("/")) path = "/$path"
    while (path.contains("//")) path = path.replace("//", "/")
    return path.lowercase(Locale.ROOT)
}

private fun decodeUtf8Strict(bytes: ByteArray): String? {
    val decoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

private data class ChmTopic(val entry: ChmEntry, val key: String)

private fun orderTopics(book: ChmBook, candidates: List<ChmEntry>): List<Pair<ChmTopic, String>> {
    val byKey = candidates.associateBy { it.key }
    val ordered = ArrayList<Pair<ChmTopic, String>>()
    val seen = HashSet<String>()
    val tocEntries = book.allEntries().filter {
        it.length > 0 && it.path.lowercase(Locale.ROOT).endsWith(".hhc")
    }.sortedBy { it.path.lowercase(Locale.ROOT) }
    for (toc in tocEntries) {
        val bytes = book.read(toc)
        for (item in parseChmToc(decodeChmHtml(bytes), toc.path)) {
            val entry = byKey[item.path] ?: continue
            if (!seen.add(entry.key)) continue
            ordered.add(ChmTopic(entry, entry.key) to item.title)
            if (ordered.size >= CHM_MAX_TOPICS) return ordered
        }
    }
    val rest = candidates.sortedBy { naturalPathKey(it.path) }
    for (entry in rest) {
        if (!seen.add(entry.key)) continue
        ordered.add(ChmTopic(entry, entry.key) to "")
        if (ordered.size >= CHM_MAX_TOPICS) break
    }
    return ordered
}

private fun naturalPathKey(path: String): String {
    val lower = path.lowercase(Locale.ROOT)
    // Pad digit runs so chapter2 sorts before chapter10 without a full natural comparator.
    val out = StringBuilder(lower.length + 16)
    var i = 0
    while (i < lower.length) {
        val c = lower[i]
        if (c in '0'..'9') {
            var j = i
            while (j < lower.length && lower[j] in '0'..'9') j++
            val digits = lower.substring(i, j).trimStart('0').ifEmpty { "0" }
            if (digits.length < 9) repeat(9 - digits.length) { out.append('0') }
            out.append(digits)
            i = j
        } else {
            out.append(c)
            i++
        }
    }
    return out.toString()
}

private data class ChmTocItem(val title: String, val path: String)

private fun parseChmToc(html: String, tocPath: String): List<ChmTocItem> {
    val result = ArrayList<ChmTocItem>()
    val base = tocPath.replace('\\', '/').substringBeforeLast('/', "")
    var i = 0
    val n = html.length
    while (i < n) {
        val objectStart = findOpeningTag(html, "object", i, n)
        if (objectStart < 0) break
        val objectOpenEnd = findTagEnd(html, objectStart, n)
        if (objectOpenEnd < 0) break
        val closeStart = findClosingTagStart(html, "object", objectOpenEnd + 1)
        if (closeStart < 0) break
        var name = ""
        var local = ""
        var p = objectOpenEnd + 1
        while (p < closeStart) {
            val paramStart = findOpeningTag(html, "param", p, closeStart)
            if (paramStart < 0) break
            val paramEnd = findTagEnd(html, paramStart, closeStart)
            if (paramEnd < 0) break
            val attrs = parseChmParamAttributes(html, paramStart + 1 + "param".length, paramEnd)
            val nameAttr = attrs.first
            if (nameAttr != null) {
                val value = decodeHtmlEntities(attrs.second ?: "")
                when (nameAttr.trim().lowercase(Locale.ROOT)) {
                    "name" -> name = value
                    "local" -> local = value
                }
            }
            p = paramEnd + 1
        }
        i = closeStart + "</object>".length
        local = local.trim()
        if (local.isEmpty()) continue
        if (local.startsWith("#") || local.startsWith("$")) continue
        val lowerLocal = local.lowercase(Locale.ROOT)
        if (lowerLocal.startsWith("http:") || lowerLocal.startsWith("https:") ||
            lowerLocal.startsWith("ftp:") || lowerLocal.startsWith("mailto:") ||
            lowerLocal.startsWith("javascript:") || lowerLocal.startsWith("its:") ||
            lowerLocal.contains("::")
        ) continue
        val path = resolveTocPath(base, local) ?: continue
        if (!isHtmlPath(path)) continue
        result.add(ChmTocItem(name.trim(), canonicalPath(path)))
    }
    return result
}

private fun findOpeningTag(text: String, tagName: String, from: Int, limit: Int): Int {
    var search = from
    while (search < limit) {
        val found = text.indexOf('<', search)
        if (found < 0 || found >= limit) return -1
        val nameStart = found + 1
        val nameEnd = nameStart + tagName.length
        if (nameEnd <= limit) {
            var matches = true
            for (offset in tagName.indices) {
                if (!text[nameStart + offset].equals(tagName[offset], ignoreCase = true)) {
                    matches = false
                    break
                }
            }
            if (matches) {
                if (nameEnd == text.length || !isTagNameChar(text[nameEnd])) return found
            }
        }
        search = found + 1
    }
    return -1
}

private fun isTagNameChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

private fun findTagEnd(text: String, tagStart: Int, limit: Int): Int {
    val end = text.indexOf('>', tagStart + 1)
    return if (end < 0 || end >= limit) -1 else end
}

private fun findClosingTagStart(text: String, tagName: String, from: Int): Int {
    val needle = "</$tagName>"
    var search = from
    while (search <= text.length - needle.length) {
        val found = text.indexOf('<', search)
        if (found < 0 || found > text.length - needle.length) return -1
        var matches = true
        for (offset in needle.indices) {
            if (!text[found + offset].equals(needle[offset], ignoreCase = true)) {
                matches = false
                break
            }
        }
        if (matches) return found
        search = found + 1
    }
    return -1
}

private fun parseChmParamAttributes(text: String, start: Int, end: Int): Pair<String?, String?> {
    var name: String? = null
    var value: String? = null
    var i = start
    while (i < end) {
        while (i < end && (text[i].isWhitespace() || text[i] == '/')) i++
        if (i >= end) break
        val nameStart = i
        if (!(text[i] in 'a'..'z' || text[i] in 'A'..'Z')) {
            i++
            continue
        }
        i++
        while (i < end && (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '-')) i++
        val nameEnd = i
        while (i < end && text[i].isWhitespace()) i++
        if (i >= end || text[i] != '=') continue
        i++
        while (i < end && text[i].isWhitespace()) i++
        if (i >= end) break
        val quote = text[i]
        val valueStart: Int
        val valueEnd: Int
        if (quote == '"' || quote == '\'') {
            val close = text.indexOf(quote, i + 1)
            if (close >= i + 1 && close < end) {
                valueStart = i + 1
                valueEnd = close
                i = close + 1
            } else {
                valueStart = i
                var j = i + 1
                while (j < end && !text[j].isWhitespace() && text[j] != '>') j++
                valueEnd = j
                i = j
            }
        } else {
            valueStart = i
            var j = i + 1
            while (j < end && !text[j].isWhitespace() && text[j] != '>') j++
            valueEnd = j
            i = j
        }
        if (name == null && rangeEqualsIgnoreCase(text, nameStart, nameEnd, "name")) {
            name = text.substring(valueStart, valueEnd)
        } else if (value == null && rangeEqualsIgnoreCase(text, nameStart, nameEnd, "value")) {
            value = text.substring(valueStart, valueEnd)
        }
    }
    return name to value
}

private fun rangeEqualsIgnoreCase(text: String, start: Int, end: Int, wanted: String): Boolean {
    if (end - start != wanted.length) return false
    for (i in wanted.indices) {
        if (!text[start + i].equals(wanted[i], ignoreCase = true)) return false
    }
    return true
}

private fun resolveTocPath(base: String, local: String): String? {
    var value = local.replace('\\', '/')
    value = value.substringBefore('#').substringBefore('?')
    value = percentDecode(value) ?: return null
    if (value.isEmpty()) return null
    val combined = if (value.startsWith("/")) value else "$base/$value"
    val parts = ArrayList<String>()
    for (part in combined.split('/')) {
        when (part) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts.add(part)
        }
    }
    if (parts.isEmpty()) return null
    return "/" + parts.joinToString("/")
}

private fun percentDecode(value: String): String? {
    if ('%' !in value) return value
    val out = java.io.ByteArrayOutputStream(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '%') {
            if (i + 2 >= value.length) return null
            val hi = Character.digit(value[i + 1], 16)
            val lo = Character.digit(value[i + 2], 16)
            if (hi < 0 || lo < 0) return null
            out.write((hi shl 4) or lo)
            i += 3
        } else {
            val bytes = c.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            i++
        }
    }
    return decodeUtf8Strict(out.toByteArray()) ?: return null
}

private val CHM_CHARSET = Regex("""(?i)charset\s*=\s*["']?\s*([a-z0-9._:-]+)""")

private fun decodeChmHtml(bytes: ByteArray): String {
    if (bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) {
        return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
    }
    if (bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) {
        return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
    }
    if (bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) {
        return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
    }
    val head = String(bytes, 0, minOf(bytes.size, 8192), StandardCharsets.ISO_8859_1)
    val declared = CHM_CHARSET.find(head)
        ?.groupValues?.get(1)?.trim()?.trimEnd('"', '\'')
    if (declared != null) {
        val charset = charsetOrNull(declared)
        if (charset != null) {
            strictDecode(bytes, 0, bytes.size, charset)?.let { return it }
            return String(bytes, charset)
        }
    }
    strictDecode(bytes, 0, bytes.size, StandardCharsets.UTF_8)?.let { return it }
    return try {
        String(bytes, Charset.forName("windows-1252"))
    } catch (_: Exception) {
        String(bytes, StandardCharsets.ISO_8859_1)
    }
}

private fun charsetOrNull(name: String): Charset? = try {
    Charset.forName(name)
} catch (_: Exception) {
    null
}

private fun strictDecode(bytes: ByteArray, offset: Int, length: Int, charset: Charset): String? {
    val decoder = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

private val CHM_BLOCK_TAGS = setOf(
    "p", "div", "li", "ul", "ol", "dl", "dt", "dd", "tr", "table", "blockquote", "pre",
    "h1", "h2", "h3", "h4", "h5", "h6", "section", "article", "header", "footer",
    "aside", "main", "nav", "hr", "figure", "figcaption", "address",
)

private fun chmHtmlText(html: String): String {
    val out = StringBuilder()
    val lower = html.lowercase(Locale.ROOT)
    var i = 0
    val n = html.length
    while (i < n) {
        val c = html[i]
        if (c == '<') {
            if (html.startsWith("<!--", i)) {
                val end = html.indexOf("-->", i + 4)
                i = if (end < 0) n else end + 3
                continue
            }
            var j = i + 1
            if (j < n && (html[j] == '!' || html[j] == '?')) {
                val end = html.indexOf('>', j + 1)
                i = if (end < 0) n else end + 1
                continue
            }
            val closing = j < n && html[j] == '/'
            if (closing) j++
            val nameStart = j
            while (j < n && (html[j].isLetterOrDigit() || html[j] == ':' || html[j] == '-' || html[j] == '_')) j++
            if (j == nameStart) {
                out.append('<')
                i++
                continue
            }
            val tag = lower.substring(nameStart, j)
            // Find the closing bracket, skipping quoted attribute values.
            var k = j
            var quote = '\u0000'
            while (k < n) {
                val ch = html[k]
                if (quote != '\u0000') {
                    if (ch == quote) quote = '\u0000'
                } else if (ch == '"' || ch == '\'') {
                    quote = ch
                } else if (ch == '>') {
                    break
                }
                k++
            }
            if (k >= n) break
            i = k + 1
            if (!closing && (tag == "script" || tag == "style" || tag == "noscript")) {
                val close = findClosingTag(lower, tag, i)
                i = if (close < 0) n else close
                continue
            }
            if (tag == "head" && !closing) {
                val close = findClosingTag(lower, "head", i)
                if (close >= 0) {
                    i = close
                } else {
                    // Closing </head> is optional in HTML; resume at the body if it is there.
                    val body = lower.indexOf("<body", i)
                    i = if (body >= 0) body else n
                }
                continue
            }
            if (closing) {
                if (tag in CHM_BLOCK_TAGS) out.append('\n')
                continue
            }
            when {
                tag == "br" -> out.append('\n')
                tag == "td" || tag == "th" -> out.append(' ')
                tag in CHM_BLOCK_TAGS -> out.append('\n')
            }
            continue
        }
        if (c == '&') {
            val semi = findEntitySemicolon(html, i + 1)
            if (semi > i && semi - i <= 12) {
                val decoded = decodeHtmlEntity(html.substring(i + 1, semi))
                if (decoded != null) {
                    appendChmText(out, decoded)
                    i = semi + 1
                    continue
                }
            }
        }
        appendChmChar(out, c)
        i++
    }
    return normalizeChmText(out)
}

private fun findClosingTag(lower: String, tag: String, from: Int): Int {
    val needle = "</$tag"
    var at = lower.indexOf(needle, from)
    while (at >= 0) {
        var p = at + needle.length
        while (p < lower.length && lower[p].isWhitespace()) p++
        if (p < lower.length && lower[p] == '>') {
            return p + 1
        }
        at = lower.indexOf(needle, at + 1)
    }
    return -1
}

private fun appendChmText(out: StringBuilder, text: String) {
    for (c in text) appendChmChar(out, c)
}

private fun appendChmChar(out: StringBuilder, c: Char) {
    when {
        c == '\u00a0' || c == '\u2007' || c == '\u202f' -> out.append(' ')
        c == '\u200b' || c == '\u200c' || c == '\u200d' || c == '\ufeff' -> {}
        c == '\r' -> {}
        c == '\n' -> out.append('\n')
        c == '\t' || c == '\u000c' -> out.append(' ')
        c.isWhitespace() -> out.append(' ')
        else -> out.append(c)
    }
}

private fun normalizeChmText(raw: StringBuilder): String {
    val result = StringBuilder(minOf(raw.length, 1 shl 20))
    val line = StringBuilder()
    var pendingBlank = false
    val n = raw.length
    var i = 0
    while (i < n) {
        line.setLength(0)
        var spacePending = false
        var started = false
        while (i < n && raw[i] != '\n') {
            val c = raw[i++]
            if (c == ' ' || c.isWhitespace()) {
                if (started) spacePending = true
            } else {
                if (spacePending) {
                    line.append(' ')
                    spacePending = false
                }
                line.append(c)
                started = true
            }
        }
        if (i < n && raw[i] == '\n') i++
        if (line.isNotEmpty()) {
            if (result.isNotEmpty()) {
                if (pendingBlank) result.append("\n\n") else result.append('\n')
            }
            result.append(line)
            pendingBlank = false
        } else if (result.isNotEmpty()) {
            pendingBlank = true
        }
    }
    return result.toString()
}

private fun findEntitySemicolon(text: String, from: Int): Int {
    val limit = minOf(text.length, from + 12)
    var i = from
    while (i < limit) {
        if (text[i] == ';') return i
        i++
    }
    return -1
}

private fun decodeHtmlEntities(value: String): String {
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '&') {
            val semi = findEntitySemicolon(value, i + 1)
            if (semi > i && semi - i <= 12) {
                val decoded = decodeHtmlEntity(value.substring(i + 1, semi))
                if (decoded != null) {
                    out.append(decoded)
                    i = semi + 1
                    continue
                }
            }
        }
        out.append(c)
        i++
    }
    return out.toString()
}

private fun decodeHtmlEntity(name: String): String? {
    if (name.isEmpty()) return null
    if (name[0] == '#') {
        val code = if (name.length > 1 && (name[1] == 'x' || name[1] == 'X')) {
            name.substring(2).toIntOrNull(16)
        } else {
            name.substring(1).toIntOrNull(10)
        } ?: return null
        if (code <= 0 || code > 0x10ffff || (code in 0xd800..0xdfff)) return null
        return String(Character.toChars(code))
    }
    return when (name.lowercase(Locale.ROOT)) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp", "ensp", "emsp", "thinsp" -> " "
        "copy" -> "\u00a9"
        "reg" -> "\u00ae"
        "trade" -> "\u2122"
        "mdash" -> "\u2014"
        "ndash" -> "\u2013"
        "hellip" -> "\u2026"
        "laquo" -> "\u00ab"
        "raquo" -> "\u00bb"
        "lsquo" -> "\u2018"
        "rsquo" -> "\u2019"
        "ldquo" -> "\u201c"
        "rdquo" -> "\u201d"
        "bull" -> "\u2022"
        "middot" -> "\u00b7"
        "sect" -> "\u00a7"
        "para" -> "\u00b6"
        "deg" -> "\u00b0"
        "plusmn" -> "\u00b1"
        "times" -> "\u00d7"
        "divide" -> "\u00f7"
        "euro" -> "\u20ac"
        "pound" -> "\u00a3"
        "yen" -> "\u00a5"
        "cent" -> "\u00a2"
        "frac12" -> "\u00bd"
        "frac14" -> "\u00bc"
        "frac34" -> "\u00be"
        "auml" -> "\u00e4"
        "ouml" -> "\u00f6"
        "Auml" -> "\u00c4"
        "Ouml" -> "\u00d6"
        "Uuml" -> "\u00dc"
        "szlig" -> "\u00df"
        "eacute" -> "\u00e9"
        "egrave" -> "\u00e8"
        "aacute" -> "\u00e1"
        "agrave" -> "\u00e0"
        "ccedil" -> "\u00e7"
        "uuml" -> "\u00fc"
        else -> null
    }
}

/**
 * LZX decoder for the MSCompressed CHM stream. The bitstream, Huffman tables, block types and
 * Intel E8 post-filter follow the LZX/CHM variant used by CAB and HHC archives.
 */
private class ChmLzx(private val windowSize: Int, private val windowBits: Int) {
    private companion object {
        const val NUM_CHARS = 256
        const val MIN_MATCH = 2
        const val NUM_PRIMARY_LENGTHS = 7
        const val NUM_SECONDARY_LENGTHS = 249
        const val PRETREE_MAX = 20
        const val ALIGNED_MAX = 8
        const val MAINTREE_MAX = NUM_CHARS + 50 * 8
        const val LENGTH_MAX = NUM_SECONDARY_LENGTHS + 1
        val EXTRA_BITS = intArrayOf(
            0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6,
            7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13, 14, 14,
            15, 15, 16, 16, 17, 17, 17, 17, 17, 17, 17, 17, 17, 17, 17, 17,
            17, 17, 17,
        )
        val POSITION_BASE = longArrayOf(
            0, 1, 2, 3, 4, 6, 8, 12, 16, 24, 32, 48, 64, 96, 128, 192,
            256, 384, 512, 768, 1024, 1536, 2048, 3072, 4096, 6144, 8192, 12288, 16384, 24576, 32768, 49152,
            65536, 98304, 131072, 196608, 262144, 393216, 524288, 655360, 786432, 917504,
            1048576, 1179648, 1310720, 1441792, 1572864, 1703936, 1835008, 1966080, 2097152,
        )
    }

    private val window = ByteArray(windowSize)
    private var windowPos = 0
    private var history = 0
    private var r0 = 1
    private var r1 = 1
    private var r2 = 1
    private val mainElements: Int
    private val mainLengths = IntArray(MAINTREE_MAX + 64)
    private val lengthLengths = IntArray(LENGTH_MAX + 64)
    private var alignedLengths = IntArray(ALIGNED_MAX)
    private var mainTree: ChmHuffman? = null
    private var lengthTree: ChmHuffman? = null
    private var alignedTree: ChmHuffman? = null
    private var headerRead = false
    private var blockType = 0
    private var blockLength = 0
    private var blockRemaining = 0
    private var framesRead = 0
    private var intelFileSize = 0
    private var intelCurPos = 0
    private var intelStarted = false

    init {
        val slots = when (windowBits) {
            20 -> 42
            21 -> 50
            else -> windowBits shl 1
        }
        mainElements = NUM_CHARS + (slots shl 3)
    }

    fun reset() {
        r0 = 1
        r1 = 1
        r2 = 1
        headerRead = false
        framesRead = 0
        blockRemaining = 0
        blockType = 0
        intelCurPos = 0
        intelStarted = false
        windowPos = 0
        history = 0
        mainLengths.fill(0)
        lengthLengths.fill(0)
        mainTree = null
        lengthTree = null
        alignedTree = null
    }

    fun decompress(input: ByteArray, outputLength: Int): ByteArray {
        if (outputLength <= 0 || outputLength > windowSize) chmInvalid("LZX output size")
        val br = ChmBitReader(input)
        var togo = outputLength

        if (!headerRead) {
            val hasHeader = br.readBits(1)
            var i = 0
            var j = 0
            if (hasHeader != 0) {
                i = br.readBits(16)
                j = br.readBits(16)
            }
            intelFileSize = (i shl 16) or j
            headerRead = true
        }

        while (togo > 0) {
            if (blockRemaining == 0) {
                if (blockType == 3) {
                    if (blockLength and 1 != 0) br.inpos++
                    br.reset()
                }
                blockType = br.readBits(3)
                val hi = br.readBits(16)
                val lo = br.readBits(8)
                blockLength = (hi shl 8) or lo
                blockRemaining = blockLength
                when (blockType) {
                    2 -> {
                        for (x in 0 until ALIGNED_MAX) alignedLengths[x] = br.readBits(3)
                        alignedTree = ChmHuffman(alignedLengths, ALIGNED_MAX, 7)
                        readBlockTrees(br)
                    }
                    1 -> readBlockTrees(br)
                    3 -> {
                        intelStarted = true
                        br.ensure(16)
                        if (br.bitsLeft > 16) br.inpos -= 2
                        r0 = br.readRawIntLe()
                        r1 = br.readRawIntLe()
                        r2 = br.readRawIntLe()
                    }
                    else -> chmInvalid("bad LZX block type $blockType")
                }
            }
            var thisRun = minOf(blockRemaining, togo)
            togo -= thisRun
            blockRemaining -= thisRun
            windowPos = windowPos and (windowSize - 1)
            if (windowPos + thisRun > windowSize) chmInvalid("LZX window overrun")
            when (blockType) {
                1, 2 -> {
                    val main = mainTree ?: chmInvalid("missing LZX main tree")
                    val lengthTreeLocal = lengthTree
                    val aligned = alignedTree
                    while (thisRun > 0) {
                        var element = main.decode(br)
                        if (element < NUM_CHARS) {
                            if (windowPos >= windowSize) chmInvalid("LZX window overrun")
                            window[windowPos++] = element.toByte()
                            if (history < windowSize) history++
                            thisRun--
                        } else {
                            element -= NUM_CHARS
                            var matchLength = element and NUM_PRIMARY_LENGTHS
                            if (matchLength == NUM_PRIMARY_LENGTHS) {
                                val lengthSymbol = (lengthTreeLocal ?: chmInvalid("missing LZX length tree")).decode(br)
                                matchLength += lengthSymbol
                            }
                            matchLength += MIN_MATCH
                            var matchOffset = element ushr 3
                            if (matchOffset > 2) {
                                if (blockType == 1) {
                                    if (matchOffset != 3) {
                                        val extra = EXTRA_BITS[matchOffset]
                                        val verbatim = br.readBits(extra)
                                        matchOffset = (POSITION_BASE[matchOffset] - 2 + verbatim).toInt()
                                    } else {
                                        matchOffset = 1
                                    }
                                } else {
                                    val extra = EXTRA_BITS[matchOffset]
                                    var base = POSITION_BASE[matchOffset] - 2
                                    if (extra > 3) {
                                        val verbatim = br.readBits(extra - 3)
                                        base += verbatim.toLong() shl 3
                                        val alignedBits = (aligned ?: chmInvalid("missing LZX aligned tree")).decode(br)
                                        matchOffset = (base + alignedBits).toInt()
                                    } else if (extra == 3) {
                                        matchOffset = (base + (aligned
                                            ?: chmInvalid("missing LZX aligned tree")).decode(br)).toInt()
                                    } else if (extra > 0) {
                                        matchOffset = (base + br.readBits(extra)).toInt()
                                    } else {
                                        matchOffset = 1
                                    }
                                }
                                r2 = r1
                                r1 = r0
                                r0 = matchOffset
                            } else if (matchOffset == 0) {
                                matchOffset = r0
                            } else if (matchOffset == 1) {
                                matchOffset = r1
                                r1 = r0
                                r0 = matchOffset
                            } else {
                                matchOffset = r2
                                r2 = r0
                                r0 = matchOffset
                            }
                            if (matchOffset <= 0 || matchOffset > windowSize) chmInvalid("LZX match offset")
                            if (matchOffset > history) chmInvalid("LZX match before history")
                            if (matchLength > thisRun) chmInvalid("LZX match length")
                            if (windowPos + matchLength > windowSize) chmInvalid("LZX window overrun")
                            var src = windowPos - matchOffset
                            if (src < 0) src += windowSize
                            for (x in 0 until matchLength) {
                                var from = src + x
                                if (from >= windowSize) from -= windowSize
                                window[windowPos + x] = window[from]
                            }
                            windowPos += matchLength
                            history = minOf(windowSize, history + matchLength)
                            thisRun -= matchLength
                        }
                    }
                }
                3 -> {
                    if (windowPos + thisRun > windowSize) chmInvalid("LZX window overrun")
                    if (br.inpos + thisRun > br.length) chmInvalid("LZX uncompressed overrun")
                    for (x in 0 until thisRun) {
                        window[windowPos + x] = input[br.inpos + x]
                    }
                    br.inpos += thisRun
                    windowPos += thisRun
                    if (history < windowSize) history = minOf(windowSize, history + thisRun)
                }
                else -> chmInvalid("bad LZX block type")
            }
        }
        if (togo != 0) chmInvalid("LZX output underrun")
        val end = if (windowPos == 0) windowSize else windowPos
        val start = end - outputLength
        if (start < 0) chmInvalid("LZX output window")
        val out = window.copyOfRange(start, end)
        applyIntelTransform(out)
        return out
    }

    private fun readBlockTrees(br: ChmBitReader) {
        readLengths(br, mainLengths, 0, NUM_CHARS)
        readLengths(br, mainLengths, NUM_CHARS, mainElements)
        mainTree = ChmHuffman(mainLengths, mainElements, 12)
        if (mainLengths[0xe8] != 0) intelStarted = true
        readLengths(br, lengthLengths, 0, NUM_SECONDARY_LENGTHS)
        lengthTree = ChmHuffman(lengthLengths, NUM_SECONDARY_LENGTHS, 12)
    }

    private fun readLengths(br: ChmBitReader, lengths: IntArray, first: Int, last: Int) {
        val preLengths = IntArray(PRETREE_MAX) { br.readBits(4) }
        val preTree = ChmHuffman(preLengths, PRETREE_MAX, 6)
        var x = first
        while (x < last) {
            val z = preTree.decode(br)
            when (z) {
                17 -> {
                    val y = br.readBits(4) + 4
                    repeat(y) {
                        if (x >= last) chmInvalid("LZX zero run")
                        lengths[x++] = 0
                    }
                }
                18 -> {
                    val y = br.readBits(5) + 20
                    repeat(y) {
                        if (x >= last) chmInvalid("LZX zero run")
                        lengths[x++] = 0
                    }
                }
                19 -> {
                    val y = br.readBits(1) + 4
                    val z2 = preTree.decode(br)
                    var value = lengths[x] - z2
                    if (value < 0) value += 17
                    repeat(y) {
                        if (x >= last) chmInvalid("LZX delta run")
                        lengths[x++] = value
                    }
                }
                else -> {
                    var value = lengths[x] - z
                    if (value < 0) value += 17
                    lengths[x++] = value
                }
            }
        }
    }

    private fun applyIntelTransform(out: ByteArray) {
        if (framesRead >= 32768) return
        framesRead++
        if (intelFileSize == 0) return
        if (out.size <= 6 || !intelStarted) {
            intelCurPos += out.size
            return
        }
        var data = 0
        val end = out.size - 10
        var curPos = intelCurPos
        val fileSize = intelFileSize
        intelCurPos += out.size
        while (data < end) {
            if ((out[data++].toInt() and 0xff) != 0xe8) {
                curPos++
                continue
            }
            val absOff = (out[data].toInt() and 0xff) or
                ((out[data + 1].toInt() and 0xff) shl 8) or
                ((out[data + 2].toInt() and 0xff) shl 16) or
                (out[data + 3].toInt() shl 24)
            if (absOff >= -curPos && absOff < fileSize) {
                val relOff = if (absOff >= 0) absOff - curPos else absOff + fileSize
                out[data] = relOff.toByte()
                out[data + 1] = (relOff ushr 8).toByte()
                out[data + 2] = (relOff ushr 16).toByte()
                out[data + 3] = (relOff ushr 24).toByte()
            }
            data += 4
            curPos += 5
        }
    }
}

private class ChmHuffman(
    lengths: IntArray,
    private val symbols: Int,
    private val tableBits: Int,
) {
    private val table = IntArray(1 shl tableBits)
    private val firstCode = IntArray(17)
    private val firstIndex = IntArray(17)
    private val counts = IntArray(17)
    private val sorted = IntArray(symbols)

    init {
        for (symbol in 0 until symbols) {
            val len = lengths[symbol]
            if (len < 0 || len > 16) chmInvalid("bad LZX Huffman length")
            if (len > 0) counts[len]++
        }
        var code = 0
        for (bits in 1..16) {
            code = (code + counts[bits - 1]) shl 1
            if (code + counts[bits] > (1 shl bits)) chmInvalid("oversubscribed LZX Huffman tree")
            firstCode[bits] = code
        }
        var index = 0
        for (bits in 1..16) {
            firstIndex[bits] = index
            for (symbol in 0 until symbols) {
                if (lengths[symbol] == bits) sorted[index++] = symbol
            }
        }
        for (bits in 1..tableBits) {
            var c = firstCode[bits]
            val span = 1 shl (tableBits - bits)
            for (j in 0 until counts[bits]) {
                val symbol = sorted[firstIndex[bits] + j]
                val entry = (bits shl 16) or symbol
                val base = c shl (tableBits - bits)
                for (x in 0 until span) table[base + x] = entry
                c++
            }
        }
    }

    fun decode(br: ChmBitReader): Int {
        val entry = table[br.peek(tableBits)]
        if (entry != 0) {
            br.remove(entry ushr 16)
            return entry and 0xffff
        }
        var code = 0
        for (len in 1..16) {
            code = (code shl 1) or br.readBits(1)
            val first = firstCode[len]
            if (code >= first && code < first + counts[len]) {
                return sorted[firstIndex[len] + (code - first)]
            }
        }
        chmInvalid("bad LZX Huffman code")
    }
}

private class ChmBitReader(val input: ByteArray) {
    val length = input.size
    private val realBits = input.size.toLong() * 8L
    var inpos = 0
    private var bitBuf = 0L
    var bitsLeft = 0
        private set
    private var consumedBits = 0L

    private fun byteAt(index: Int): Int =
        if (index in 0 until length) input[index].toInt() and 0xff else 0

    fun reset() {
        bitBuf = 0L
        bitsLeft = 0
        consumedBits = inpos.toLong() * 8L
    }

    fun ensure(n: Int) {
        while (bitsLeft < n) {
            val word = byteAt(inpos) or (byteAt(inpos + 1) shl 8)
            inpos += 2
            bitBuf = bitBuf or (word.toLong() shl (48 - bitsLeft))
            bitsLeft += 16
        }
    }

    fun peek(n: Int): Int {
        ensure(n)
        return (bitBuf ushr (64 - n)).toInt()
    }

    fun remove(n: Int) {
        if (n > realBits - consumedBits) chmInvalid("LZX input exhausted")
        consumedBits += n
        bitBuf = bitBuf shl n
        bitsLeft -= n
    }

    fun readBits(n: Int): Int {
        if (n == 0) return 0
        val value = peek(n)
        remove(n)
        return value
    }

    fun readRawIntLe(): Int {
        if (inpos < 0 || inpos > length - 4) chmInvalid("LZX input exhausted")
        val value = (input[inpos].toInt() and 0xff) or
            ((input[inpos + 1].toInt() and 0xff) shl 8) or
            ((input[inpos + 2].toInt() and 0xff) shl 16) or
            (input[inpos + 3].toInt() shl 24)
        inpos += 4
        return value
    }
}
