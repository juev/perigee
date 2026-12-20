package org.evsyukov.perigee.library

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Largest text produced by, or accepted from, a Palm book. A PalmDOC text length
 * is in bytes, so [MAX_PALM_TEXT_BYTES] is room for four bytes per character;
 * the decoded text itself is capped at [PALM_MAX_TEXT_CHARS] characters.
 */
internal const val PALM_MAX_TEXT_CHARS = 4 * 1024 * 1024
private const val MAX_PALM_TEXT_BYTES = 4 * PALM_MAX_TEXT_CHARS
private const val MAX_PALM_FILE_BYTES = 32L * 1024 * 1024
private const val MAX_PALM_RECORD0_BYTES = 4 * 1024 * 1024

private val PALM_FORMATS = setOf("mobi", "prc", "pdb")

/**
 * Extracts the readable text of a DRM-free Mobipocket (MOBI/PRC) or PalmDOC
 * PDB file, without the native crengine reader and without loading or
 * referencing any outside resource.
 *
 * The book is read as a Palm database, its text records are decompressed
 * (stored, PalmDOC LZ77 or zlib) and its CP1252/UTF-8 text is stripped of
 * markup into lines. Only records that hold text are read; images, fonts,
 * indexes and other resources are ignored. Input and output are bounded: a
 * book whose text would exceed [PALM_MAX_TEXT_CHARS] characters, or whose
 * container exceeds the bounded read limits, is refused instead of being
 * truncated. This is a text extractor, not a MOBI renderer: layout, tables,
 * images, CSS, DRM and KF8/AZW3 are outside it.
 *
 * @param format the file's format name (`mobi`, `prc` or `pdb`, case-insensitive).
 * @throws IOException when [format] is not a Palm format, the file is not a
 * readable Mobipocket/PalmDOC/eReader book, it is encrypted or uses an
 * unsupported encoding/compression, or its size is outside the bounds.
 */
internal fun palmText(file: File, format: String): String {
    val kind = format.trim().lowercase(Locale.ROOT)
    if (kind !in PALM_FORMATS) throw IOException("Unsupported Palm format: $format")
    if (!file.isFile) throw IOException("Palm book is not a regular file")
    val length = file.length()
    if (length <= 0L) throw IOException("Palm book is empty")
    if (length > MAX_PALM_FILE_BYTES) throw IOException("Palm book is too large")
    try {
        RandomAccessFile(file, "r").use { input ->
            val text = extractPalm(input, length)
            if (text.isBlank()) throw IOException("Palm book has no readable text")
            return text
        }
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        throw IOException("Invalid Palm book", e)
    }
}

private fun extractPalm(input: RandomAccessFile, fileLength: Long): String {
    if (fileLength < 78L) throw IOException("Truncated Palm database header")
    val header = input.readAt(0L, 78)
    val recordCount = header.u16(76)
    if (recordCount <= 0) throw IOException("Palm book has no records")
    val tableEnd = 78L + recordCount.toLong() * 8L
    if (tableEnd > fileLength) throw IOException("Truncated Palm record list")
    val table = input.readAt(78L, recordCount * 8)
    val offsets = LongArray(recordCount)
    var previous = -1L
    for (i in 0 until recordCount) {
        val offset = table.u32Long(i * 8)
        if (offset < tableEnd || offset >= fileLength) throw IOException("Invalid Palm record offset")
        if (offset <= previous) throw IOException("Palm records are not in order")
        offsets[i] = offset
        previous = offset
    }
    val record0Size = recordEnd(offsets, 0, fileLength) - offsets[0]
    if (record0Size <= 0L || record0Size > MAX_PALM_RECORD0_BYTES) {
        throw IOException("Invalid Palm header record")
    }
    val record0 = input.readAt(offsets[0], record0Size.toInt())
    val type = header.ascii(60, 4)
    val creator = header.ascii(64, 4)
    val mobiSignature = record0.size >= 20 && record0.ascii(16, 4) == "MOBI"
    return when {
        type == "BOOK" && creator == "MOBI" -> {
            if (!mobiSignature) throw IOException("Invalid MOBI header")
            extractMobi(input, fileLength, offsets, recordCount, record0, mobi = true)
        }
        type == "TEXt" && creator == "REAd" -> {
            if (mobiSignature) {
                extractMobi(input, fileLength, offsets, recordCount, record0, mobi = true)
            } else {
                extractMobi(input, fileLength, offsets, recordCount, record0, mobi = false)
            }
        }
        type == "PNRd" && creator == "PPrs" -> extractEReader(input, fileLength, offsets, recordCount, record0)
        else -> throw IOException("Unsupported Palm book container")
    }
}

private fun extractMobi(
    input: RandomAccessFile,
    fileLength: Long,
    offsets: LongArray,
    recordCount: Int,
    record0: ByteArray,
    mobi: Boolean,
): String {
    val palm = parsePalmDocHeader(record0)
    val charset: Charset
    val extraFlags: Int
    var textRecords = palm.recordCount
    var declaredLength: Long? = palm.textLength
    if (mobi) {
        // A MOBI header starts at record 0 offset 16. Its length includes the
        // four-byte "MOBI" identifier and is measured from that offset.
        if (record0.size < 40 || record0.ascii(16, 4) != "MOBI") throw IOException("Invalid MOBI header")
        val headerLength = record0.u32Long(20)
        if (headerLength < 24L || headerLength > record0.size.toLong() - 16L) throw IOException("Invalid MOBI header length")
        val mobiType = record0.u32Long(24)
        if (mobiType !in MOBI_TYPES) throw IOException("Unsupported MOBI book type: $mobiType")
        val encoding = record0.u32Long(28)
        charset = when (encoding) {
            65001L -> StandardCharsets.UTF_8
            1252L -> Charset.forName("windows-1252")
            else -> throw IOException("Unsupported MOBI text encoding: $encoding")
        }
        val version = record0.u32Long(36)
        if (version >= 8L) throw IOException("KF8/AZW3 MOBI is not supported")
        if (headerLength >= 164L && record0.size >= 180) {
            val drmOffset = record0.u32Long(164)
            val drmCount = record0.u32Long(168)
            if (drmOffset != 0xFFFFFFFFL && drmOffset != 0L && drmCount != 0L && drmCount != 0xFFFFFFFFL) {
                throw IOException("DRM-protected Palm book is not supported")
            }
        }
        extraFlags = if (headerLength >= 228L && record0.size >= 244) record0.u16(242) else 0
        if (headerLength >= 68L && record0.size >= 84) {
            val firstNonBook = record0.u32Long(80)
            if (firstNonBook != 0L && firstNonBook != 0xFFFFFFFFL) {
                if (firstNonBook < 1L || firstNonBook > recordCount.toLong()) {
                    throw IOException("Invalid MOBI text record range")
                }
                val available = (firstNonBook - 1L).toInt()
                if (available <= 0) throw IOException("MOBI book has no text records")
                if (palm.recordCount > available) throw IOException("Invalid MOBI text record count")
                textRecords = palm.recordCount
            }
        }
    } else {
        // A PalmDOC file has no MOBI header; its text is CP1252 and its
        // records carry the extra data flags only through a MOBI extension.
        charset = Charset.forName("windows-1252")
        extraFlags = 0
    }
    if (textRecords <= 0 || textRecords > recordCount - 1) throw IOException("Palm text record count is out of range")
    if (declaredLength != null && declaredLength <= 0L) declaredLength = null
    return readTextRecords(
        input, fileLength, offsets, textRecords, palm.compression, extraFlags, charset, declaredLength,
    )
}

private fun extractEReader(
    input: RandomAccessFile,
    fileLength: Long,
    offsets: LongArray,
    recordCount: Int,
    record0: ByteArray,
): String {
    // eReader (PNRd/PPrs) puts its own header in record 0: compression is a
    // 16-bit value at 0 and nonTextRecordStart at 12; records 1..start-1 are text.
    if (record0.size < 14) throw IOException("Truncated eReader header")
    val compression = record0.u16(0)
    if (compression !in setOf(1, 2, 10)) throw IOException("Unsupported eReader compression: $compression")
    val nonTextStart = record0.u16(12)
    if (nonTextStart < 2 || nonTextStart > recordCount) throw IOException("Invalid eReader text record range")
    val textRecords = nonTextStart - 1
    if (textRecords > recordCount - 1) throw IOException("Invalid eReader text record range")
    val charset = Charset.forName("windows-1252")
    return readTextRecords(input, fileLength, offsets, textRecords, compression, 0, charset, null)
}

private data class PalmDocHeader(
    val compression: Int,
    val textLength: Long,
    val recordCount: Int,
    val recordSize: Int,
)

private fun parsePalmDocHeader(record0: ByteArray): PalmDocHeader {
    if (record0.size < 16) throw IOException("Truncated PalmDOC header")
    val compression = record0.u16(0)
    val textLength = record0.u32Long(4)
    val recordCount = record0.u16(8)
    val recordSize = record0.u16(10)
    val encryption = record0.u16(12)
    if (encryption != 0) throw IOException("Encrypted Palm book is not supported")
    if (compression !in setOf(1, 2, 10)) throw IOException("Unsupported Palm compression: $compression")
    if (recordCount <= 0) throw IOException("Palm book has no text records")
    if (textLength > MAX_PALM_TEXT_BYTES.toLong()) throw IOException("Palm book text is too large")
    return PalmDocHeader(compression, textLength, recordCount, recordSize)
}

private fun readTextRecords(
    input: RandomAccessFile,
    fileLength: Long,
    offsets: LongArray,
    textRecords: Int,
    compression: Int,
    extraFlags: Int,
    charset: Charset,
    declaredLength: Long?,
): String {
    val text = ByteSink(MAX_PALM_TEXT_BYTES, 8192)
    for (index in 1..textRecords) {
        val start = offsets[index]
        val end = recordEnd(offsets, index, fileLength)
        val size = end - start
        if (size <= 0L) throw IOException("Empty Palm text record")
        if (size > MAX_PALM_TEXT_BYTES.toLong()) throw IOException("Palm text record is too large")
        var record = input.readAt(start, size.toInt())
        if (extraFlags != 0) record = stripTrailingEntries(record, extraFlags)
        val remaining = MAX_PALM_TEXT_BYTES - text.size
        val decoded = when (compression) {
            1 -> {
                if (record.size > remaining) throw IOException("Palm book text is too large")
                record
            }
            2 -> palmDocDecompress(record, remaining)
            10 -> zlibDecompress(record, remaining)
            else -> throw IOException("Unsupported Palm compression: $compression")
        }
        if (decoded.size > remaining) throw IOException("Palm book text is too large")
        text.write(decoded)
    }
    var bytes = text.toByteArray()
    if (declaredLength != null) {
        if (bytes.size.toLong() < declaredLength) throw IOException("Palm text is truncated")
        if (bytes.size.toLong() > declaredLength) bytes = bytes.copyOf(declaredLength.toInt())
    }
    val decoded = decodeBounded(bytes, charset)
    return htmlToText(decoded)
}

private fun recordEnd(offsets: LongArray, index: Int, fileLength: Long): Long =
    if (index + 1 < offsets.size) offsets[index + 1] else fileLength

private fun stripTrailingEntries(record: ByteArray, flags: Int): ByteArray {
    var end = record.size
    var remaining = flags ushr 1
    var bits = 0
    while (remaining != 0 && bits < 15) {
        if ((remaining and 1) != 0) {
            val size = backwardVarInt(record, end)
            if (size <= 0 || size > end) throw IOException("Invalid MOBI trailing entry")
            end -= size
        }
        remaining = remaining ushr 1
        bits++
    }
    if ((flags and 1) != 0) {
        if (end <= 0) throw IOException("Invalid MOBI multibyte trailing entry")
        val size = (record[end - 1].toInt() and 3) + 1
        if (size > end) throw IOException("Invalid MOBI multibyte trailing entry")
        end -= size
    }
    return if (end == record.size) record else record.copyOf(end)
}

/** Reads a MOBI backward-encoded variable-width integer ending at [end]. */
private fun backwardVarInt(data: ByteArray, end: Int): Int {
    var value = 0
    var shift = 0
    var position = end - 1
    var count = 0
    while (position >= 0 && count < 4) {
        val byte = data[position--].toInt() and 0xff
        value = value or ((byte and 0x7f) shl shift)
        count++
        if ((byte and 0x80) != 0 || shift >= 21) break
        shift += 7
    }
    return value
}

private fun palmDocDecompress(source: ByteArray, limit: Int): ByteArray {
    if (limit < 0) throw IOException("Palm book text is too large")
    val output = ByteSink(limit, minOf(maxOf(source.size * 2, 256), 65536))
    var i = 0
    while (i < source.size) {
        val byte = source[i++].toInt() and 0xff
        when {
            byte == 0 -> output.add(0)
            byte <= 8 -> {
                if (i + byte > source.size) throw IOException("Truncated PalmDOC literal run")
                output.write(source, i, byte)
                i += byte
            }
            byte <= 0x7f -> output.add(byte)
            byte <= 0xbf -> {
                if (i >= source.size) throw IOException("Truncated PalmDOC pair")
                val next = source[i++].toInt() and 0xff
                val word = (byte shl 8) or next
                val distance = (word and 0x3fff) shr 3
                val length = (word and 7) + 3
                if (distance <= 0 || distance > output.size) throw IOException("Invalid PalmDOC back-reference")
                var from = output.size - distance
                repeat(length) { output.add(output[from++].toInt() and 0xff) }
            }
            else -> {
                output.add(0x20)
                output.add(byte and 0x7f)
            }
        }
    }
    return output.toByteArray()
}

private fun zlibDecompress(source: ByteArray, limit: Int): ByteArray {
    if (limit < 0) throw IOException("Palm book text is too large")
    val inflater = Inflater()
    try {
        inflater.setInput(source)
        val output = ByteSink(limit, minOf(maxOf(source.size * 2, 256), 65536))
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val read = try {
                inflater.inflate(buffer)
            } catch (e: DataFormatException) {
                throw IOException("Invalid zlib Palm text record", e)
            }
            if (read > 0) {
                if (read > limit - output.size) throw IOException("Palm book text is too large")
                output.write(buffer, 0, read)
            } else if (inflater.needsInput() || inflater.needsDictionary()) {
                throw IOException("Truncated zlib Palm text record")
            }
        }
        return output.toByteArray()
    } finally {
        inflater.end()
    }
}

private fun decodeBounded(bytes: ByteArray, charset: Charset): String {
    val decoder = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    val input = ByteBuffer.wrap(bytes)
    val buffer = CharBuffer.allocate(8192)
    val result = StringBuilder(minOf(bytes.size, PALM_MAX_TEXT_CHARS))
    var finished = false
    while (!finished) {
        buffer.clear()
        val status = decoder.decode(input, buffer, true)
        buffer.flip()
        if (result.length + buffer.length > PALM_MAX_TEXT_CHARS) throw IOException("Palm book text is too large")
        result.append(buffer)
        when {
            status.isUnderflow -> finished = true
            status.isOverflow -> Unit
            else -> status.throwException()
        }
    }
    while (true) {
        buffer.clear()
        val status = decoder.flush(buffer)
        buffer.flip()
        if (result.length + buffer.length > PALM_MAX_TEXT_CHARS) throw IOException("Palm book text is too large")
        result.append(buffer)
        if (status.isUnderflow) break
        if (!status.isOverflow) status.throwException()
    }
    return result.toString()
}

private class ByteSink(private val limit: Int, initialCapacity: Int = 256) {
    private var buffer = ByteArray(minOf(maxOf(initialCapacity, 0), maxOf(limit, 0)).coerceAtLeast(1))
    var size: Int = 0
        private set

    fun add(value: Int) {
        if (size >= limit) throw IOException("Palm book text is too large")
        ensure(size + 1)
        buffer[size++] = value.toByte()
    }

    operator fun get(index: Int): Byte {
        if (index < 0 || index >= size) throw IOException("Invalid PalmDOC back-reference")
        return buffer[index]
    }

    fun write(source: ByteArray, offset: Int = 0, length: Int = source.size) {
        if (length < 0 || offset < 0 || offset + length > source.size) throw IOException("Invalid Palm text chunk")
        if (length > limit - size) throw IOException("Palm book text is too large")
        if (length == 0) return
        ensure(size + length)
        System.arraycopy(source, offset, buffer, size, length)
        size += length
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    private fun ensure(needed: Int) {
        if (needed <= buffer.size) return
        var capacity = buffer.size
        while (capacity < needed) {
            val grown = capacity + (capacity shr 1) + 16
            capacity = if (grown > limit) maxOf(needed, limit) else grown
            if (capacity < needed) capacity = needed
        }
        buffer = buffer.copyOf(capacity)
    }
}

private val MOBI_TYPES = setOf(2L, 3L, 257L, 258L, 259L, 517L, 518L)

private fun ByteArray.u16(offset: Int): Int =
    ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)

private fun ByteArray.u32Long(offset: Int): Long =
    ((this[offset].toLong() and 0xff) shl 24) or
        ((this[offset + 1].toLong() and 0xff) shl 16) or
        ((this[offset + 2].toLong() and 0xff) shl 8) or
        (this[offset + 3].toLong() and 0xff)

private fun ByteArray.ascii(offset: Int, length: Int): String =
    String(this, offset, length, StandardCharsets.US_ASCII)

private fun RandomAccessFile.readAt(offset: Long, size: Int): ByteArray {
    if (offset < 0L || size < 0 || offset + size.toLong() > length()) throw IOException("Truncated Palm book")
    val result = ByteArray(size)
    seek(offset)
    readFully(result)
    return result
}

// --- Markup-to-text conversion -------------------------------------------------

private fun htmlToText(markup: String): String {
    val text = if (markup.startsWith("\uFEFF")) markup.substring(1) else markup
    if (text.isEmpty()) return ""
    val plain = !containsMarkupTag(text)
    val extracted = if (plain) decodeEntities(text) else MarkupText.extract(text)
    return normalizedLines(extracted)
}

private fun containsMarkupTag(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '<' && i + 1 < text.length) {
            val next = text[i + 1]
            if (next.isAsciiLetter() || next == '/' || next == '!' || next == '?') return true
        }
        i++
    }
    return false
}

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

internal fun normalizedLines(text: String): String {
    val result = StringBuilder(minOf(text.length, PALM_MAX_TEXT_CHARS))
    val length = text.length
    var i = 0
    while (i < length) {
        val lineStart = i
        var lineEnd = i
        while (lineEnd < length && text[lineEnd] != '\n' && text[lineEnd] != '\r') lineEnd++
        i = when {
            lineEnd >= length -> length
            text[lineEnd] == '\r' && lineEnd + 1 < length && text[lineEnd + 1] == '\n' -> lineEnd + 2
            else -> lineEnd + 1
        }
        var start = lineStart
        var end = lineEnd
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) continue
        if (result.isNotEmpty()) {
            if (result.length >= PALM_MAX_TEXT_CHARS) throw IOException("Palm book text is too large")
            result.append('\n')
        }
        for (j in start until end) {
            val c = text[j]
            if (c == '\u0000' || (c.isISOControl() && !c.isWhitespace())) continue
            if (result.length >= PALM_MAX_TEXT_CHARS) throw IOException("Palm book text is too large")
            result.append(c)
        }
    }
    return result.toString()
}

private object MarkupText {
    private val skipTags = setOf(
        "head", "script", "style", "title", "noscript", "template",
        "iframe", "frame", "frameset", "object", "embed", "applet", "canvas", "svg",
    )
    private val voidSkipTags = setOf("frame", "embed")
    private val blockTags = setOf(
        "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "br", "hr", "li", "ul", "ol",
        "dl", "dt", "dd", "blockquote", "pre", "table", "thead", "tbody", "tfoot", "tr",
        "section", "article", "header", "footer", "aside", "nav", "main", "figure",
        "figcaption", "address", "center", "caption", "form", "fieldset", "legend",
        "details", "summary", "dir", "menu",
    )
    private val cellTags = setOf("td", "th")

    fun extract(markup: String): String {
        val out = Builder()
        var i = 0
        var skipUntil: String? = null
        while (i < markup.length) {
            val c = markup[i]
            if (c != '<') {
                var end = i + 1
                while (end < markup.length && markup[end] != '<') end++
                val raw = markup.substring(i, end)
                if (skipUntil == null) out.text(decodeEntities(raw))
                i = end
                continue
            }
            if (i + 1 >= markup.length) {
                if (skipUntil == null) out.text("<")
                break
            }
            val next = markup[i + 1]
            if (!(next.isAsciiLetter() || next == '/' || next == '!' || next == '?')) {
                if (skipUntil == null) out.text("<")
                i++
                continue
            }
            if (i + 3 < markup.length && markup.startsWith("<!--", i)) {
                val close = markup.indexOf("-->", i + 4)
                if (close < 0) break
                i = close + 3
                continue
            }
            val tagEnd = findTagEnd(markup, i)
            if (tagEnd < 0) {
                if (skipUntil == null) out.text("<")
                i++
                continue
            }
            val inside = markup.substring(i + 1, tagEnd)
            i = tagEnd + 1
            if (inside.isEmpty()) continue
            if (inside[0] == '!' || inside[0] == '?') continue
            var pos = 0
            var closing = false
            if (inside[pos] == '/') {
                closing = true
                pos++
            }
            while (pos < inside.length && inside[pos].isWhitespace()) pos++
            val nameStart = pos
            while (pos < inside.length && (inside[pos].isAsciiLetter() || inside[pos] in '0'..'9' || inside[pos] == ':' || inside[pos] == '-' || inside[pos] == '_')) pos++
            if (pos == nameStart || !inside[nameStart].isAsciiLetter()) {
                if (skipUntil == null) out.text("<$inside>")
                continue
            }
            val name = inside.substring(nameStart, pos).lowercase(Locale.ROOT)
            val selfClosing = !closing && inside.trimEnd().endsWith("/")
            if (skipUntil != null) {
                if (closing && name == skipUntil) skipUntil = null
                else if (!closing && skipUntil == "head" && name == "body") skipUntil = null
                if (skipUntil == null && !closing && name == "body") {
                    // The body tag itself does not contribute text.
                }
                continue
            }
            if (!closing && name in skipTags) {
                if (selfClosing || name in voidSkipTags) continue
                skipUntil = name
                continue
            }
            if (name == "img") {
                if (!closing) {
                    val alt = attribute(inside, pos, "alt")
                    if (alt != null) out.text(decodeEntities(alt))
                }
                continue
            }
            if (name in cellTags) {
                if (!closing) out.text(" ")
                continue
            }
            if (name in blockTags) out.newline()
        }
        return out.toString()
    }

    private fun findTagEnd(text: String, start: Int): Int {
        var i = start + 1
        var quote = '\u0000'
        val limit = minOf(text.length, start + 8192)
        while (i < limit) {
            val c = text[i]
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000'
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') {
                return i
            }
            i++
        }
        return -1
    }

    private fun attribute(tag: String, from: Int, wanted: String): String? {
        var i = from
        while (i < tag.length) {
            while (i < tag.length && (tag[i].isWhitespace() || tag[i] == '/')) i++
            if (i >= tag.length) break
            val start = i
            while (i < tag.length && !tag[i].isWhitespace() && tag[i] != '=' && tag[i] != '/') i++
            val name = tag.substring(start, i).lowercase(Locale.ROOT)
            if (i == start) {
                i++
                continue
            }
            while (i < tag.length && tag[i].isWhitespace()) i++
            if (i >= tag.length || tag[i] != '=') continue
            i++
            while (i < tag.length && tag[i].isWhitespace()) i++
            if (i >= tag.length) break
            val value: String
            if (tag[i] == '"' || tag[i] == '\'') {
                val quote = tag[i++]
                val valueStart = i
                while (i < tag.length && tag[i] != quote) i++
                value = tag.substring(valueStart, i)
                if (i < tag.length) i++
            } else {
                val valueStart = i
                while (i < tag.length && !tag[i].isWhitespace()) i++
                value = tag.substring(valueStart, i)
            }
            if (name == wanted) return value
        }
        return null
    }

    private class Builder {
        private val text = StringBuilder()
        private var pendingSpace = false

        fun newline() {
            pendingSpace = false
            if (text.isNotEmpty() && text[text.length - 1] != '\n') text.append('\n')
        }

        fun text(value: String) {
            for (c in value) {
                if (c.isWhitespace() || c == '\u00A0' || Character.isSpaceChar(c)) {
                    pendingSpace = true
                    continue
                }
                if (c == '\u0000' || (c.isISOControl() && !c.isWhitespace())) continue
                if (pendingSpace && text.isNotEmpty() && text[text.length - 1] != '\n' && text[text.length - 1] != ' ') {
                    append(' ')
                }
                pendingSpace = false
                append(c)
            }
        }

        private fun append(c: Char) {
            if (text.length >= PALM_MAX_TEXT_CHARS) throw IOException("Palm book text is too large")
            text.append(c)
        }

        override fun toString(): String = text.toString()
    }
}

private fun decodeEntities(text: String): String {
    if ('&' !in text) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c != '&') {
            out.append(c)
            i++
            continue
        }
        val searchEnd = minOf(text.length, i + 33)
        var semi = i + 1
        while (semi < searchEnd && text[semi] != ';') semi++
        if (semi >= searchEnd) {
            out.append('&')
            i++
            continue
        }
        val body = text.substring(i + 1, semi)
        val decoded = decodeEntityBody(body)
        if (decoded == null) {
            out.append('&')
            i++
        } else {
            out.append(decoded)
            i = semi + 1
        }
    }
    return out.toString()
}

private fun decodeEntityBody(body: String): String? {
    if (body.isEmpty()) return null
    if (body[0] == '#') {
        val code = if (body.length > 1 && (body[1] == 'x' || body[1] == 'X')) {
            body.substring(2).toIntOrNull(16)
        } else {
            body.substring(1).toIntOrNull(10)
        } ?: return null
        if (code <= 0 || code > 0x10FFFF || code in 0xD800..0xDFFF) return "\uFFFD"
        return String(Character.toChars(code))
    }
    return ENTITIES[body] ?: ENTITIES[body.lowercase(Locale.ROOT)]
}

private val ENTITIES: Map<String, String> = buildMap {
    val simple = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ensp" to " ", "emsp" to " ", "thinsp" to " ",
        "ndash" to "\u2013", "mdash" to "\u2014", "hellip" to "\u2026",
        "lsquo" to "\u2018", "rsquo" to "\u2019", "ldquo" to "\u201C", "rdquo" to "\u201D",
        "sbquo" to "\u201A", "bdquo" to "\u201E", "laquo" to "\u00AB", "raquo" to "\u00BB",
        "lsaquo" to "\u2039", "rsaquo" to "\u203A", "dagger" to "\u2020", "Dagger" to "\u2021",
        "bull" to "\u2022", "middot" to "\u00B7", "permil" to "\u2030", "prime" to "\u2032",
        "Prime" to "\u2033", "copy" to "\u00A9", "reg" to "\u00AE", "trade" to "\u2122",
        "euro" to "\u20AC", "pound" to "\u00A3", "yen" to "\u00A5", "cent" to "\u00A2",
        "deg" to "\u00B0", "plusmn" to "\u00B1", "frac12" to "\u00BD", "frac14" to "\u00BC",
        "frac34" to "\u00BE", "times" to "\u00D7", "divide" to "\u00F7", "sect" to "\u00A7",
        "para" to "\u00B6", "micro" to "\u00B5", "sup1" to "\u00B9", "sup2" to "\u00B2",
        "sup3" to "\u00B3", "ordf" to "\u00AA", "ordm" to "\u00BA", "not" to "\u00AC",
        "macr" to "\u00AF", "acute" to "\u00B4", "cedil" to "\u00B8", "uml" to "\u00A8",
        "brvbar" to "\u00A6", "curren" to "\u00A4", "shy" to "", "zwj" to "", "zwnj" to "",
        "AElig" to "\u00C6", "aelig" to "\u00E6", "OElig" to "\u0152", "oelig" to "\u0153",
        "Oslash" to "\u00D8", "oslash" to "\u00F8", "Aring" to "\u00C5", "aring" to "\u00E5",
        "szlig" to "\u00DF", "Ccedil" to "\u00C7", "ccedil" to "\u00E7",
        "Ntilde" to "\u00D1", "ntilde" to "\u00F1", "Yacute" to "\u00DD", "yacute" to "\u00FD",
        "yuml" to "\u00FF", "THORN" to "\u00DE", "thorn" to "\u00FE", "eth" to "\u00F0", "ETH" to "\u00D0",
        "aacute" to "\u00E1", "Aacute" to "\u00C1", "agrave" to "\u00E0", "Agrave" to "\u00C0",
        "acirc" to "\u00E2", "Acirc" to "\u00C2", "atilde" to "\u00E3", "Atilde" to "\u00C3",
        "auml" to "\u00E4", "Auml" to "\u00C4",
        "eacute" to "\u00E9", "Eacute" to "\u00C9", "egrave" to "\u00E8", "Egrave" to "\u00C8",
        "ecirc" to "\u00EA", "Ecirc" to "\u00CA", "euml" to "\u00EB", "Euml" to "\u00CB",
        "iacute" to "\u00ED", "Iacute" to "\u00CD", "igrave" to "\u00EC", "Igrave" to "\u00CC",
        "icirc" to "\u00EE", "Icirc" to "\u00CE", "iuml" to "\u00EF", "Iuml" to "\u00CF",
        "oacute" to "\u00F3", "Oacute" to "\u00D3", "ograve" to "\u00F2", "Ograve" to "\u00D2",
        "ocirc" to "\u00F4", "Ocirc" to "\u00D4", "otilde" to "\u00F5", "Otilde" to "\u00D5",
        "ouml" to "\u00F6", "Ouml" to "\u00D6",
        "uacute" to "\u00FA", "Uacute" to "\u00DA", "ugrave" to "\u00F9", "Ugrave" to "\u00D9",
        "ucirc" to "\u00FB", "Ucirc" to "\u00DB", "uuml" to "\u00FC", "Uuml" to "\u00DC",
    )
    putAll(simple)
}
