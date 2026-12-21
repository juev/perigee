package org.evsyukov.perigee.library

import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.SAXParserFactory
import org.evsyukov.perigee.reader.TrialArchive
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

internal const val TRIAL_COPY_LIMIT = 32L * 1024 * 1024

/** Run after the declaration guard. Limit allocations before either Android DOM builder runs. */
internal fun checkTrialXml(bytes: ByteArray) {
    if (bytes.count { it == '<'.code.toByte() } > 200_000) throw IOException("Too many XML nodes")
    val handler = object : DefaultHandler() {
        var depth = 0
        var remaining = 100_000
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource("".reader())
        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            if (++depth > 128) throw SAXException("XML nested too deeply")
            remaining -= 1 + attributes.length
            if (remaining < 0) throw SAXException("Too many XML nodes")
        }
        override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
    }
    try {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(bytes.inputStream(), handler)
    } catch (e: Exception) {
        throw IOException("Invalid or excessively nested XML", e)
    } catch (e: StackOverflowError) {
        throw IOException("XML nested too deeply", e)
    }
}

internal fun validatedReadingCopy(cache: File, source: File, format: String, title: String): File {
    val copy = File.createTempFile("reading-", ".epub", cache)
    try {
        writeReadingCopy(copy, title, trialText(source, format))
        TrialArchive.validate(copy)
        return copy
    } catch (failure: Throwable) {
        copy.delete()
        throw failure
    }
}

internal fun trialText(file: File, format: String): String {
    if (file.length() !in 1L..TRIAL_COPY_LIMIT) throw IOException("Trial input size")
    val text = try {
        when (format) {
            "fb2", "fb2.zip", "fb3" -> fictionText(file, format)
            "doc", "docx", "odt" -> officeText(file, format)
            "mobi", "prc", "pdb" -> palmText(file, format)
            "html", "htm", "rtf", "txt" -> markupText(file, format)
            "chm" -> chmText(file)
            else -> throw IOException("Unsupported format")
        }
    } catch (e: Exception) {
        throw IOException("Unreadable book", e)
    }
    if (text.length > 4 * 1024 * 1024 || text.isBlank()) throw IOException("Unreadable text")
    return text
}

private fun escaped(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** Only escaped text reaches the WebView. No source paths, links, styles or media are copied. */
internal fun writeReadingCopy(book: File, title: String, text: String) {
    if (text.length > 4 * 1024 * 1024 || text.isBlank()) throw IOException("Empty or oversized text")
    val label = escaped(title.take(256).filter { it >= ' ' })
    ZipOutputStream(book.outputStream().buffered()).use { zip ->
        fun entry(name: String, content: String) {
            val data = content.toByteArray()
            zip.putNextEntry(ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = data.size.toLong()
                crc = CRC32().apply { update(data) }.value
            })
            zip.write(data)
            zip.closeEntry()
        }
        entry("mimetype", "application/epub+zip")
        entry("META-INF/container.xml", """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
        val manifest = StringBuilder()
        val spine = StringBuilder()
        var index = 0
        val body = StringBuilder()
        fun flush() {
            if (body.isEmpty()) return
            val id = "c${index++}"
            manifest.append("""<item id="$id" href="$id.xhtml" media-type="application/xhtml+xml"/>""")
            spine.append("""<itemref idref="$id"/>""")
            entry("$id.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>$label</title></head><body>$body</body></html>""")
            body.clear()
        }
        var paragraphs = 0
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            var start = 0
            while (start < line.length) {
                if (++paragraphs > 100_000) throw IOException("Too many paragraphs")
                var end = minOf(start + 64 * 1024, line.length)
                if (end < line.length && line[end].isLowSurrogate()) end--
                body.append("<p>").append(escaped(line.substring(start, end))).append("</p>")
                if (body.length >= 64 * 1024) flush()
                start = end
            }
        }
        flush()
        entry("book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">reading-copy</dc:identifier><dc:title>$label</dc:title><dc:language>und</dc:language></metadata><manifest>$manifest</manifest><spine>$spine</spine></package>""")
    }
}
