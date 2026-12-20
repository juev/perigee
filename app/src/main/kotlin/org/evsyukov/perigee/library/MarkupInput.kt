package org.evsyukov.perigee.library

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Extracts readable text from the plain and simple markup formats the library
 * accepts without the native engine: TXT, HTML/HTM and RTF.
 *
 * The result is plain text (no tags, entities, RTF controls or remote
 * resources), with paragraphs separated by a blank line and soft line breaks
 * kept as `\n`. The caller may wrap it as an EPUB. Input is read with a hard
 * cap and output is capped at [MAX_CHARS] characters; malformed, empty,
 * oversized or unsupported input throws [IOException].
 */
internal fun markupText(file: File, format: String): String {
    val kind = format.trim().lowercase(Locale.ROOT).removePrefix(".")
    if (kind != "txt" && kind != "html" && kind != "htm" && kind != "rtf") {
        throw IOException("Unsupported markup format: $format")
    }
    if (!file.isFile) throw IOException("Not a readable file: ${file.path}")
    return try {
        val bytes = readBounded(file)
        when (kind) {
            "txt" -> extractPlainText(decodeTextBytes(bytes))
            "html", "htm" -> extractHtml(decodeHtmlBytes(bytes))
            "rtf" -> extractRtf(bytes)
            else -> throw IOException("Unsupported markup format: $format")
        }
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        throw IOException("Cannot read $kind input", e)
    }
}

private const val MAX_CHARS = 4 * 1024 * 1024

/** Worst-case UTF-8 expansion of [MAX_CHARS] characters. */
private const val MAX_INPUT_BYTES = MAX_CHARS * 4

private fun readBounded(file: File): ByteArray {
    if (file.length() > MAX_INPUT_BYTES) throw IOException("Input is too large")
    file.inputStream().use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(48 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > MAX_INPUT_BYTES) throw IOException("Input is too large")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}

private data class Bom(val charset: Charset?, val offset: Int)

private fun bomOf(bytes: ByteArray): Bom {
    if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
    ) return Bom(StandardCharsets.UTF_8, 3)
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return Bom(StandardCharsets.UTF_16LE, 2)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return Bom(StandardCharsets.UTF_16BE, 2)
    }
    return Bom(null, 0)
}

/** Strict decode bounded by [MAX_CHARS]; null when the bytes are malformed in [charset]. */
private fun tryDecodeStrict(bytes: ByteArray, charset: Charset): String? {
    val decoder = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    val input = ByteBuffer.wrap(bytes)
    val output = CharBuffer.allocate(MAX_CHARS + 1)
    val result = decoder.decode(input, output, true)
    if (result.isError) return null
    if (result.isOverflow || input.hasRemaining()) throw IOException("Input text is too large")
    val flush = decoder.flush(output)
    if (flush.isError) return null
    if (flush.isOverflow || output.position() > MAX_CHARS) throw IOException("Input text is too large")
    output.flip()
    return output.toString()
}

private fun decodeLenient(bytes: ByteArray, charset: Charset): String {
    if (bytes.size > MAX_CHARS && charset.newEncoder().maxBytesPerChar() <= 1f) {
        throw IOException("Input text is too large")
    }
    val text = String(bytes, charset)
    if (text.length > MAX_CHARS) throw IOException("Input text is too large")
    return text
}

private fun charsetFor(label: String): Charset? {
    val key = label.trim().lowercase(Locale.ROOT).trim('"', '\'')
    val name = when (key) {
        "utf8", "utf-8" -> "UTF-8"
        "utf16", "utf-16" -> "UTF-16"
        "utf16le", "utf-16le" -> "UTF-16LE"
        "utf16be", "utf-16be" -> "UTF-16BE"
        "latin1", "latin-1", "iso-8859-1", "iso8859-1" -> "ISO-8859-1"
        "ascii", "us-ascii", "usascii" -> "US-ASCII"
        "cp1250", "windows-1250" -> "windows-1250"
        "cp1251", "windows-1251" -> "windows-1251"
        "cp1252", "windows-1252" -> "windows-1252"
        "cp1253", "windows-1253" -> "windows-1253"
        "cp1254", "windows-1254" -> "windows-1254"
        "cp1255", "windows-1255" -> "windows-1255"
        "cp1256", "windows-1256" -> "windows-1256"
        "cp1257", "windows-1257" -> "windows-1257"
        "cp1258", "windows-1258" -> "windows-1258"
        "cp866", "ibm866", "866" -> "IBM866"
        "cp437", "ibm437", "437" -> "IBM437"
        "cp850", "ibm850", "850" -> "IBM850"
        "koi8r", "koi8-r" -> "KOI8-R"
        "koi8u", "koi8-u" -> "KOI8-U"
        "macintosh", "mac", "macroman" -> "x-MacRoman"
        else -> when {
            key.matches(Regex("\\d+")) -> "windows-$key"
            key.startsWith("windows-") || key.startsWith("iso-8859-") -> key
            else -> key
        }
    }
    return try {
        Charset.forName(name)
    } catch (e: IllegalArgumentException) {
        null
    }
}

private fun decodeTextBytes(bytes: ByteArray): String {
    val bom = bomOf(bytes)
    if (bom.charset != null) {
        val payload = if (bom.offset == 0) bytes else bytes.copyOfRange(bom.offset, bytes.size)
        return tryDecodeStrict(payload, bom.charset) ?: throw IOException("Malformed TXT encoding")
    }
    val utf8 = tryDecodeStrict(bytes, StandardCharsets.UTF_8)
    if (utf8 != null) return utf8
    // Old books often come as Windows-1251 without a declaration.
    return decodeLenient(bytes, charsetFor("windows-1251") ?: StandardCharsets.ISO_8859_1)
}

private fun decodeHtmlBytes(bytes: ByteArray): String {
    val bom = bomOf(bytes)
    if (bom.charset != null) {
        val payload = if (bom.offset == 0) bytes else bytes.copyOfRange(bom.offset, bytes.size)
        return tryDecodeStrict(payload, bom.charset) ?: throw IOException("Malformed HTML encoding")
    }
    val declared = sniffCharset(bytes)
    if (declared != null) {
        val charset = charsetFor(declared)
        if (charset != null) {
            val strict = tryDecodeStrict(bytes, charset)
            if (strict != null) return strict
            return decodeLenient(bytes, charset)
        }
    }
    val utf8 = tryDecodeStrict(bytes, StandardCharsets.UTF_8)
    if (utf8 != null) return utf8
    return decodeLenient(bytes, charsetFor("windows-1251") ?: StandardCharsets.ISO_8859_1)
}

private val CHARSET_META = Regex(
    "(?is)(?:<meta\\b[^>]{0,1024}?charset\\s*=\\s*[\"']?\\s*([A-Za-z0-9][A-Za-z0-9._:-]{0,40})" +
        "|<\\?xml\\b[^>]{0,1024}?encoding\\s*=\\s*[\"']\\s*([A-Za-z0-9][A-Za-z0-9._:-]{0,40}))",
)

private fun sniffCharset(bytes: ByteArray): String? {
    val size = minOf(bytes.size, 8192)
    if (size == 0) return null
    val head = String(bytes, 0, size, StandardCharsets.ISO_8859_1)
    val match = CHARSET_META.find(head) ?: return null
    return match.groupValues[1].ifEmpty { match.groupValues[2] }.ifEmpty { null }
}

private fun extractPlainText(raw: String): String {
    val text = raw.replace("\r\n", "\n").replace('\r', '\n')
    for (c in text) {
        if (c == '\u0000') throw IOException("TXT contains NUL")
        if (c.code < 0x20 && c != '\n' && c != '\t' && c != '\u000C') {
            throw IOException("TXT contains binary control characters")
        }
    }
    val trimmed = text.trim { it == ' ' || it == '\t' || it == '\n' || it == '\u000C' }
    if (trimmed.isEmpty()) throw IOException("TXT is empty")
    return trimmed
}

private fun isHtmlSpace(c: Char): Boolean =
    c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' || c == '\u00A0'

private val HTML_BLOCK_TAGS = setOf(
    "address", "article", "aside", "blockquote", "body", "center", "dd", "details", "dialog",
    "dir", "div", "dl", "dt", "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2",
    "h3", "h4", "h5", "h6", "header", "hgroup", "hr", "li", "main", "menu", "nav", "ol", "p",
    "pre", "section", "summary", "table", "tbody", "tfoot", "thead", "tr", "ul",
)

private val HTML_SKIP_TAGS = setOf(
    "head", "title", "svg", "math", "template", "noscript", "iframe", "object", "canvas",
)

private val HTML_RAW_SKIP_TAGS = setOf("script", "style")

/** Bound on open skip elements so the stack and close-tag lookup stay small and linear. */
private const val MAX_HTML_SKIP_DEPTH = 256

private fun extractHtml(input: String): String {
    if ('\u0000' in input) throw IOException("HTML contains NUL")
    val text = input.replace("\r\n", "\n").replace('\r', '\n')
    val out = TextResult()
    val skipStack = ArrayList<String>()
    val skipPositions = HashMap<String, ArrayList<Int>>()
    var preDepth = 0
    var i = 0
    val n = text.length

    fun pushSkip(name: String) {
        if (skipStack.size >= MAX_HTML_SKIP_DEPTH) throw IOException("HTML nesting is too deep")
        skipPositions.getOrPut(name) { ArrayList() }.add(skipStack.size)
        skipStack.add(name)
    }

    fun popSkipTo(index: Int) {
        while (skipStack.size > index) {
            val popped = skipStack.removeAt(skipStack.lastIndex)
            val positions = skipPositions.getValue(popped)
            positions.removeAt(positions.lastIndex)
            if (positions.isEmpty()) skipPositions.remove(popped)
        }
    }

    fun emitText(chunk: String) {
        if (chunk.isEmpty() || skipStack.isNotEmpty()) return
        val decoded = decodeEntities(chunk)
        if (preDepth > 0) out.appendRaw(decoded) else out.appendCollapsed(decoded)
    }

    while (i < n) {
        val lt = text.indexOf('<', i)
        if (lt < 0) {
            emitText(text.substring(i))
            break
        }
        if (lt > i) emitText(text.substring(i, lt))

        if (text.startsWith("<!--", lt)) {
            val end = text.indexOf("-->", lt + 4)
            if (end < 0) break
            i = end + 3
            continue
        }
        if (text.startsWith("<![CDATA[", lt)) {
            val end = text.indexOf("]]>", lt + 9)
            val raw = if (end < 0) text.substring(lt + 9) else text.substring(lt + 9, end)
            if (skipStack.isEmpty()) {
                if (preDepth > 0) out.appendRaw(raw) else out.appendCollapsed(raw)
            }
            i = if (end < 0) n else end + 3
            continue
        }
        if (lt + 1 >= n) {
            emitText("<")
            break
        }
        val next = text[lt + 1]
        if (next == '!' || next == '?') {
            val end = text.indexOf('>', lt + 2)
            if (end < 0) break
            i = end + 1
            continue
        }
        if (next == '/') {
            val tagEnd = findTagEnd(text, lt + 2)
            if (tagEnd < 0) {
                emitText(text.substring(lt))
                break
            }
            val name = parseTagName(text, lt + 2, tagEnd)
            i = tagEnd + 1
            if (name.isNotEmpty()) {
                val positions = skipPositions[name]
                if (positions != null && positions.isNotEmpty()) {
                    popSkipTo(positions.last())
                    continue
                }
            }
            if (skipStack.isNotEmpty() || name.isEmpty()) continue
            if (preDepth > 0 && name == "pre") {
                preDepth--
                out.endBlock()
            } else if (name in HTML_BLOCK_TAGS) {
                out.endBlock()
            } else if (name == "td" || name == "th") {
                out.appendCollapsed(" ")
            }
            continue
        }
        if (!next.isLetter()) {
            emitText("<")
            i = lt + 1
            continue
        }
        val tagEnd = findTagEnd(text, lt + 1)
        if (tagEnd < 0) {
            emitText(text.substring(lt))
            break
        }
        val name = parseTagName(text, lt + 1, tagEnd)
        var back = tagEnd - 1
        while (back > lt && text[back].isWhitespace()) back--
        val selfClosing = back > lt && text[back] == '/'
        i = tagEnd + 1

        if (name in HTML_RAW_SKIP_TAGS) {
            if (!selfClosing) {
                val close = findRawClose(text, i, name)
                i = if (close < 0) n else close
            }
            continue
        }
        val headAt = skipPositions["head"]?.lastOrNull()
        if (name == "body" && headAt != null) {
            popSkipTo(headAt)
        }
        if (name in HTML_SKIP_TAGS) {
            if (!selfClosing) pushSkip(name)
            continue
        }
        if (skipStack.isNotEmpty()) continue

        when (name) {
            "pre" -> {
                out.endBlock()
                preDepth++
            }
            "br" -> if (preDepth > 0) out.appendRaw('\n') else out.lineBreak()
            "hr" -> out.endBlock()
            "td", "th" -> out.appendCollapsed(" ")
            else -> if (name in HTML_BLOCK_TAGS) out.endBlock()
        }
    }
    val extracted = out.finish()
    return extracted
}

private fun isTagNameChar(c: Char): Boolean =
    c.isLetterOrDigit() || c == ':' || c == '-' || c == '_'

private fun parseTagName(text: String, start: Int, end: Int): String {
    var i = start
    while (i < end && text[i].isWhitespace()) i++
    val nameStart = i
    while (i < end && isTagNameChar(text[i])) i++
    if (i == nameStart) return ""
    return text.substring(nameStart, i).lowercase(Locale.ROOT)
}

private fun findTagEnd(text: String, start: Int): Int {
    var quote = '\u0000'
    var i = start
    while (i < text.length) {
        val c = text[i]
        if (quote != '\u0000') {
            if (c == quote) quote = '\u0000'
        } else if (c == '\'' || c == '"') {
            quote = c
        } else if (c == '>') {
            return i
        }
        i++
    }
    return -1
}

private fun findRawClose(text: String, from: Int, name: String): Int {
    var i = from
    while (i < text.length) {
        val next = text.indexOf('<', i)
        if (next < 0) return -1
        val nameAt = next + 2
        if (next + 1 < text.length && text[next + 1] == '/' &&
            text.regionMatches(nameAt, name, 0, name.length, ignoreCase = true)
        ) {
            val after = nameAt + name.length
            if (after >= text.length || !isTagNameChar(text[after])) {
                val end = text.indexOf('>', after)
                return if (end < 0) -1 else end + 1
            }
        }
        i = next + 1
    }
    return -1
}

private fun decodeEntities(text: String): String {
    val first = text.indexOf('&')
    if (first < 0) return text
    val sb = StringBuilder(text.length)
    var last = 0
    var amp = first
    while (amp >= 0) {
        sb.append(text, last, amp)
        val limit = minOf(text.length, amp + 34)
        var semi = -1
        var j = amp + 1
        while (j < limit) {
            val c = text[j]
            if (c == ';') {
                semi = j
                break
            }
            if (c == '&' || c == '<' || c == ' ') break
            j++
        }
        if (semi > 0) {
            val decoded = decodeEntity(text.substring(amp + 1, semi))
            if (decoded != null) {
                sb.append(decoded)
                last = semi + 1
                amp = text.indexOf('&', last)
                continue
            }
        }
        sb.append('&')
        last = amp + 1
        amp = text.indexOf('&', last)
    }
    sb.append(text, last, text.length)
    return sb.toString()
}

private fun decodeEntity(body: String): String? {
    if (body.isEmpty()) return null
    if (body[0] == '#') {
        if (body.length < 2) return null
        val hex = body[1] == 'x' || body[1] == 'X'
        val digits = if (hex) body.substring(2) else body.substring(1)
        if (digits.isEmpty() || digits.length > 8) return null
        val radix = if (hex) 16 else 10
        if (!digits.all { Character.digit(it, radix) >= 0 }) return null
        val value = digits.toIntOrNull(radix) ?: return null
        if (value !in 0..0x10FFFF || value in 0xD800..0xDFFF || value == 0) return "\uFFFD"
        return String(Character.toChars(value))
    }
    return HTML_ENTITIES[body] ?: HTML_ENTITIES[body.lowercase(Locale.ROOT)]
}

private val HTML_ENTITIES: Map<String, String> = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
    "nbsp" to " ", "ensp" to " ", "emsp" to " ", "thinsp" to " ", "shy" to "",
    "copy" to "©", "reg" to "®", "trade" to "™", "hellip" to "…",
    "ndash" to "–", "mdash" to "—", "minus" to "−",
    "lsquo" to "‘", "rsquo" to "’", "sbquo" to "‚",
    "ldquo" to "“", "rdquo" to "”", "bdquo" to "„",
    "laquo" to "«", "raquo" to "»", "«" to "«", "»" to "»",
    "bull" to "•", "middot" to "·", "deg" to "°", "plusmn" to "±",
    "times" to "×", "divide" to "÷", "frac12" to "½", "frac14" to "¼",
    "frac34" to "¾", "frac13" to "⅓", "frac23" to "⅔",
    "sup1" to "¹", "sup2" to "²", "sup3" to "³",
    "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢", "curren" to "¤",
    "sect" to "§", "para" to "¶", "dagger" to "†", "Dagger" to "‡",
    "iexcl" to "¡", "iquest" to "¿", "ordf" to "ª", "ordm" to "º",
    "not" to "¬", "macr" to "¯", "acute" to "´", "cedil" to "¸", "uml" to "¨",
    "micro" to "µ", "infin" to "∞", "ne" to "≠", "le" to "≤", "ge" to "≥",
    "larr" to "←", "uarr" to "↑", "rarr" to "→", "darr" to "↓", "harr" to "↔",
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
    "epsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ",
    "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ",
    "nu" to "ν", "xi" to "ξ", "omicron" to "ο", "pi" to "π",
    "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ",
    "phi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
    "Alpha" to "Α", "Beta" to "Β", "Gamma" to "Γ", "Delta" to "Δ",
    "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
    "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    "Auml" to "Ä", "auml" to "ä", "Ouml" to "Ö", "ouml" to "ö",
    "Uuml" to "Ü", "uuml" to "ü", "Eacute" to "É", "eacute" to "é",
    "Egrave" to "È", "egrave" to "è", "Ccedil" to "Ç", "ccedil" to "ç",
    "Ntilde" to "Ñ", "ntilde" to "ñ", "szlig" to "ß", "AElig" to "Æ", "aelig" to "æ",
    "Aacute" to "Á", "aacute" to "á", "Iacute" to "Í", "iacute" to "í",
    "Oacute" to "Ó", "oacute" to "ó", "Uacute" to "Ú", "uacute" to "ú",
    "Ncaron" to "Ň", "ncaron" to "ň", "Scaron" to "Š", "scaron" to "š",
    "Yacute" to "Ý", "yacute" to "ý", "THORN" to "Þ", "thorn" to "þ",
    "eth" to "ð", "ETH" to "Ð",
)

private fun decodeRtfHex(bytes: ByteArray, index: Int): Int {
    if (index + 3 >= bytes.size) throw IOException("Truncated RTF hex escape")
    val hi = hexValue(bytes[index + 2].toInt() and 0xFF)
    val lo = hexValue(bytes[index + 3].toInt() and 0xFF)
    if (hi < 0 || lo < 0) throw IOException("Malformed RTF hex escape")
    return (hi shl 4) or lo
}

private fun hexValue(byte: Int): Int = when (byte) {
    in '0'.code..'9'.code -> byte - '0'.code
    in 'a'.code..'f'.code -> byte - 'a'.code + 10
    in 'A'.code..'F'.code -> byte - 'A'.code + 10
    else -> -1
}

private fun isAsciiLetter(byte: Int): Boolean =
    byte in 'a'.code..'z'.code || byte in 'A'.code..'Z'.code

private fun rtfCharset(codepage: Int): Charset {
    val name = when (codepage) {
        65001 -> "UTF-8"
        437 -> "IBM437"
        850 -> "IBM850"
        852 -> "IBM852"
        866 -> "IBM866"
        874 -> "x-windows-874"
        932 -> "Shift_JIS"
        936 -> "GBK"
        949 -> "EUC-KR"
        950 -> "Big5"
        1250 -> "windows-1250"
        1251 -> "windows-1251"
        1252 -> "windows-1252"
        1253 -> "windows-1253"
        1254 -> "windows-1254"
        1255 -> "windows-1255"
        1256 -> "windows-1256"
        1257 -> "windows-1257"
        1258 -> "windows-1258"
        20866 -> "KOI8-R"
        21866 -> "KOI8-U"
        28591 -> "ISO-8859-1"
        28592 -> "ISO-8859-2"
        28593 -> "ISO-8859-3"
        28594 -> "ISO-8859-4"
        28595 -> "ISO-8859-5"
        28596 -> "ISO-8859-6"
        28597 -> "ISO-8859-7"
        28598 -> "ISO-8859-8"
        28599 -> "ISO-8859-9"
        10000 -> "x-MacRoman"
        else -> if (codepage > 0) "windows-$codepage" else "windows-1252"
    }
    return charsetFor(name) ?: charsetFor("windows-1252") ?: StandardCharsets.ISO_8859_1
}

private data class RtfState(
    val skip: Boolean,
    val uc: Int,
    val charset: Charset,
    val closeBlock: Boolean,
)

/** Bound on saved RTF group states so one state per `{` cannot grow without limit. */
private const val MAX_RTF_DEPTH = 256

private val RTF_SKIP_DESTINATIONS = setOf(
    "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "objdata", "shp",
    "shppict", "nonshppict", "header", "headerl", "headerr", "headerf",
    "footer", "footerl", "footerr", "footerf", "fldinst", "bkmkstart", "bkmkend",
    "annotation", "atnid", "atnauthor", "atnref", "atntime", "atnicn",
    "listtable", "listoverridetable", "revtbl", "rsidtbl", "generator",
    "datastore", "themedata", "colorschememapping", "latentstyles", "xmlnstbl",
    "filetbl", "pgdsctbl", "operator", "title", "subject", "author", "keywords",
    "comment", "doccomm", "company", "category", "manager", "hlinkbase",
    "creatim", "revtim", "printim", "buptim", "vern", "version", "edmins",
    "nofpages", "nofwords", "nofchars", "ftnsep", "ftnsepc", "aftnsep", "aftnsepc",
)

private fun extractRtf(bytes: ByteArray): String {
    var start = 0
    if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
    ) start = 3
    if (bytes.size < start + 5 ||
        bytes[start] != '{'.code.toByte() ||
        bytes[start + 1] != '\\'.code.toByte() ||
        bytes[start + 2] != 'r'.code.toByte() ||
        bytes[start + 3] != 't'.code.toByte() ||
        bytes[start + 4] != 'f'.code.toByte()
    ) {
        throw IOException("Not an RTF document")
    }
    if (bytes.size > start + 5 && isAsciiLetter(bytes[start + 5].toInt() and 0xFF)) {
        throw IOException("Not an RTF document")
    }
    if (bytes.size - start > MAX_CHARS) throw IOException("Input text is too large")

    val out = TextResult()
    val stack = ArrayList<RtfState>()
    val pending = ByteArrayOutputStream()
    var charset: Charset = charsetFor("windows-1252") ?: StandardCharsets.ISO_8859_1
    var skip = false
    var fallback = 0
    var uc = 1
    var closeBlock = false
    var depth = 0
    var rootClosed = false
    var seenRtf = false
    val n = bytes.size
    var i = start

    fun flushPending() {
        if (pending.size() == 0) return
        val raw = pending.toByteArray()
        pending.reset()
        if (skip) return
        val decoded = String(raw, charset)
        for (c in decoded) {
            if (fallback > 0) {
                fallback--
            } else {
                out.appendRaw(c)
            }
        }
    }

    fun emitChar(c: Char) {
        if (skip) return
        if (fallback > 0) {
            fallback--
            return
        }
        out.appendRaw(c)
    }

    while (i < n) {
        val byte = bytes[i].toInt() and 0xFF
        if (rootClosed) {
            if (byte != ' '.code && byte != '\t'.code && byte != '\r'.code && byte != '\n'.code) {
                throw IOException("Trailing data after RTF document")
            }
            i++
            continue
        }
        when (byte) {
            '{'.code -> {
                if (stack.size >= MAX_RTF_DEPTH) throw IOException("RTF nesting is too deep")
                flushPending()
                stack.add(RtfState(skip, uc, charset, closeBlock))
                closeBlock = false
                depth++
                i++
            }
            '}'.code -> {
                flushPending()
                if (depth <= 0) throw IOException("Unmatched RTF closing brace")
                if (closeBlock && !skip) out.endBlock()
                fallback = 0
                val parent = stack.removeAt(stack.lastIndex)
                skip = parent.skip
                uc = parent.uc
                charset = parent.charset
                closeBlock = parent.closeBlock
                depth--
                if (depth == 0) rootClosed = true
                i++
            }
            '\\'.code -> {
                if (i + 1 >= n) throw IOException("Truncated RTF escape")
                val next = bytes[i + 1].toInt() and 0xFF
                if (next == '\''.code) {
                    val value = decodeRtfHex(bytes, i)
                    if (!skip) {
                        if (fallback > 0) fallback-- else pending.write(value)
                    }
                    i += 4
                    continue
                }
                if (next == '\r'.code || next == '\n'.code) {
                    i += 2
                    if (next == '\r'.code && i < n && bytes[i] == '\n'.code.toByte()) i++
                    continue
                }
                flushPending()
                if (isAsciiLetter(next)) {
                    var j = i + 1
                    while (j < n && isAsciiLetter(bytes[j].toInt() and 0xFF)) j++
                    val word = String(bytes, i + 1, j - (i + 1), StandardCharsets.US_ASCII)
                    var k = j
                    var negative = false
                    if (k + 1 < n && bytes[k] == '-'.code.toByte()) {
                        val after = bytes[k + 1].toInt() and 0xFF
                        if (after in '0'.code..'9'.code) {
                            negative = true
                            k++
                        }
                    }
                    val digitsStart = k
                    var value = 0L
                    while (k < n && (bytes[k].toInt() and 0xFF) in '0'.code..'9'.code) {
                        value = value * 10 + ((bytes[k].toInt() and 0xFF) - '0'.code)
                        if (value > 1_000_000_000L) throw IOException("RTF parameter is too large")
                        k++
                    }
                    val param: Int? = if (k > digitsStart) {
                        val signed = if (negative) -value else value
                        signed.toInt()
                    } else null
                    if (k < n && bytes[k] == ' '.code.toByte()) k++
                    i = k

                    if (word in RTF_SKIP_DESTINATIONS) {
                        skip = true
                        continue
                    }
                    when (word) {
                        "rtf" -> seenRtf = true
                        "ansicpg" -> {
                            val cp = param
                            if (cp != null && cp > 0) charset = rtfCharset(cp)
                        }
                        "uc" -> {
                            val valueUc = param ?: throw IOException("RTF \\uc has no value")
                            if (valueUc !in 0..1000) throw IOException("RTF \\uc is out of range")
                            uc = valueUc
                        }
                        "bin" -> {
                            val count = param ?: throw IOException("RTF \\bin has no length")
                            if (count < 0 || count > n - i) throw IOException("RTF \\bin length is invalid")
                            i += count
                        }
                        "u" -> {
                            val code = param ?: throw IOException("RTF \\u has no code")
                            val full = if (code < 0) code + 65536 else code
                            if (full !in 0..0xFFFF) throw IOException("RTF \\u code is out of range")
                            if (!skip) out.appendRaw(full.toChar())
                            fallback = uc
                        }
                        "par", "sect", "page", "row" -> {
                            fallback = 0
                            if (!skip) out.endBlock()
                        }
                        "line" -> {
                            fallback = 0
                            if (!skip) out.lineBreak()
                        }
                        "tab", "cell" -> emitChar('\t')
                        "emdash" -> emitChar('\u2014')
                        "endash" -> emitChar('\u2013')
                        "bullet" -> emitChar('\u2022')
                        "lquote" -> emitChar('\u2018')
                        "rquote" -> emitChar('\u2019')
                        "ldblquote" -> emitChar('\u201C')
                        "rdblquote" -> emitChar('\u201D')
                        "emspace" -> emitChar('\u2003')
                        "enspace" -> emitChar('\u2002')
                        "qmspace" -> emitChar('\u2005')
                        "footnote" -> if (!skip) {
                            out.endBlock()
                            closeBlock = true
                        }
                        else -> {}
                    }
                    continue
                }
                when (next) {
                    '\\'.code, '{'.code, '}'.code -> {
                        emitChar(next.toChar())
                        i += 2
                    }
                    '~'.code -> {
                        emitChar(' ')
                        i += 2
                    }
                    '_'.code -> {
                        emitChar('-')
                        i += 2
                    }
                    '-'.code -> i += 2
                    '*'.code -> {
                        skip = true
                        i += 2
                    }
                    else -> i += 2
                }
            }
            '\r'.code, '\n'.code -> i++
            else -> {
                if (skip) {
                    i++
                    continue
                }
                if (byte == 0) throw IOException("RTF contains NUL")
                if (fallback > 0) {
                    fallback--
                    i++
                    continue
                }
                if (byte in 0x20..0x7E) {
                    flushPending()
                    out.appendRaw(byte.toChar())
                } else if (byte >= 0x80) {
                    pending.write(byte)
                } else if (byte == '\t'.code) {
                    flushPending()
                    out.appendRaw('\t')
                }
                i++
            }
        }
    }
    flushPending()
    if (!rootClosed || depth != 0) throw IOException("Unbalanced RTF braces")
    if (!seenRtf) throw IOException("Not an RTF document")
    return out.finish()
}

private class TextResult {
    private val result = StringBuilder()
    private val paragraph = StringBuilder()

    private fun checkSize() {
        if (paragraph.length > MAX_CHARS || result.length + paragraph.length > MAX_CHARS) {
            throw IOException("Extracted text is too large")
        }
    }

    fun appendRaw(c: Char) {
        paragraph.append(c)
        checkSize()
    }

    fun appendRaw(text: String) {
        for (c in text) appendRaw(c)
    }

    fun appendCollapsed(text: String) {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (isHtmlSpace(c)) {
                if (paragraph.isNotEmpty() && !isHtmlSpace(paragraph.last()) && paragraph.last() != '\n') {
                    paragraph.append(' ')
                    checkSize()
                }
                while (i < text.length && isHtmlSpace(text[i])) i++
            } else {
                paragraph.append(c)
                checkSize()
                i++
            }
        }
    }

    fun lineBreak() {
        while (paragraph.isNotEmpty() && (paragraph.last() == ' ' || paragraph.last() == '\t')) {
            paragraph.deleteCharAt(paragraph.lastIndex)
        }
        if (paragraph.isNotEmpty() && paragraph.last() != '\n') paragraph.append('\n')
    }

    fun endBlock() {
        while (paragraph.isNotEmpty() && isHtmlSpace(paragraph.last())) {
            paragraph.deleteCharAt(paragraph.lastIndex)
        }
        if (paragraph.isNotEmpty()) {
            val cleaned = paragraph.toString()
            val extra = if (result.isNotEmpty()) 2 else 0
            if (result.length + extra + cleaned.length > MAX_CHARS) {
                throw IOException("Extracted text is too large")
            }
            if (extra > 0) result.append("\n\n")
            result.append(cleaned)
        }
        paragraph.setLength(0)
    }

    fun finish(): String {
        endBlock()
        if (result.isEmpty()) throw IOException("No readable text")
        return result.toString()
    }
}
