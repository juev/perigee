package org.evsyukov.perigee.reader

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.Bookmark
import org.evsyukov.perigee.data.Quote

internal data class QuoteExport(
    val book: Book,
    val quotes: List<Quote>,
    val bookmarks: List<Bookmark>,
    val readingOrder: Map<String, Int>,
) {
    val fileName: String get() = quoteExportFileName(book.effectiveTitle)

    fun markdown(bookmarksHeading: String, zone: ZoneId, noChapterHeading: String = "No chapter"): String = buildString {
        val series = if (book.effectiveSeries.isNotBlank() && book.effectiveSeriesNumber.isNotBlank()) {
            "${book.effectiveSeries} #${book.effectiveSeriesNumber}"
        } else book.effectiveSeries
        appendLine("---")
        appendLine("title: ${yaml(book.effectiveTitle)}")
        appendLine("authors: [${book.effectiveAuthors.joinToString(", ") { yaml(it) }}]")
        appendLine("series: ${yaml(series)}")
        appendLine("format: ${yaml(book.format.uppercase(Locale.ROOT))}")
        appendLine("progress: ${book.progress.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f}")
        appendLine("---")
        appendLine()
        appendLine("# ${heading(book.effectiveTitle)}")

        val orderedQuotes = quotes.sortedBy { readingOrder[it.start] ?: Int.MAX_VALUE }
        var chapter: String? = null
        orderedQuotes.forEach { quote ->
            val nextChapter = quote.chapter?.takeIf { it.isNotBlank() }
            if (nextChapter != chapter) {
                appendLine()
                appendLine("## ${heading(nextChapter ?: noChapterHeading)}")
            }
            chapter = nextChapter
            appendLine()
            appendLine(date(quote.createdAt, zone))
            quote.text.lines().forEachIndexed { index, line ->
                val star = if (index == 0 && quote.starred) "✱ " else ""
                appendLine("> $star${inline(line.trimStart())}")
            }
            quote.note?.takeIf { it.isNotBlank() }?.let {
                appendLine()
                appendLine("_${it.trim().lines().joinToString("  \n") { line -> inline(line.trim()).ifEmpty { "&#160;" } }}_")
            }
        }

        if (bookmarks.isNotEmpty()) {
            appendLine()
            appendLine("## ${heading(bookmarksHeading)}")
            bookmarks.sortedBy { readingOrder[it.xpointer] ?: Int.MAX_VALUE }.forEach { bookmark ->
                appendLine()
                append("- ${date(bookmark.createdAt, zone)}")
                bookmark.chapter?.takeIf { it.isNotBlank() }?.let { append(" — ${heading(it)}") }
                appendLine(": ${heading(bookmark.text)}")
            }
        }
    }

    private fun date(epochMillis: Long, zone: ZoneId): String =
        DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(epochMillis).atZone(zone))

    private fun yaml(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when {
                char == '\\' -> append("\\\\")
                char == '"' -> append("\\\"")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char.code < 0x20 -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
        append('"')
    }

    private fun heading(value: String): String = value.lines().joinToString(" ") { inline(it) }

    private fun inline(value: String): String = buildString {
        for (char in value) {
            if (char in "\\`*_{}[]()#+.!|<>~&-=") append('\\')
            append(char)
        }
    }
}

internal fun quoteExportFileName(title: String): String =
    title.replace(Regex("[\\\\/:*?\"<>|#\\p{Cntrl}]"), "_")
        .trim { it.isWhitespace() || it == '.' }.take(80)
        .trimEnd { it.isHighSurrogate() || it.isWhitespace() || it == '.' }.ifBlank { "quotes" } + ".md"
