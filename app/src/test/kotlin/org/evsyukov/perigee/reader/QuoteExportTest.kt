package org.evsyukov.perigee.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.Bookmark
import org.evsyukov.perigee.data.Quote
import java.time.ZoneId

class QuoteExportTest {
    private fun book(title: String = "A book") = Book(
        id = "id", path = "", title = title, author = "Ada\nGrace", xpointer = null,
        progress = .25f, openedAt = 0, series = "Series", format = "epub",
    )
    private fun quote(text: String, start: String = text, chapter: String? = null, note: String? = null,
                      starred: Boolean = false) = Quote(
        bookId = "id", start = start, end = start, text = text, note = note, color = 0,
        chapter = chapter, createdAt = 0, updatedAt = 0, starred = starred,
    )
    private fun export(book: Book = book(), quotes: List<Quote> = emptyList(), bookmarks: List<Bookmark> = emptyList(),
                       order: Map<String, Int> = emptyMap()) = QuoteExport(book, quotes, bookmarks, order)

    @Test fun emptyExportHasYamlAndHeading() {
        val markdown = export(book("A # title / name")).markdown("Bookmarks", ZoneId.of("UTC"))
        assertTrue(markdown.startsWith("---\ntitle: \"A # title / name\""))
        assertTrue(markdown.contains("# A \\# title / name"))
        assertEquals("A _ title _ name.md", export(book("A / title ? name")).fileName)
        assertEquals("📖 Книга.md", quoteExportFileName("📖 Книга"))
        assertEquals("a".repeat(79) + ".md", quoteExportFileName("a".repeat(79) + "📖"))
    }

    @Test fun exportsCorrectedBookDetails() {
        val export = export(book().copy(titleOverride = "Corrected Title", authorOverride = "Grace", seriesOverride = "Other Series", seriesNumberOverride = "2"))
        val markdown = export.markdown("Bookmarks", ZoneId.of("UTC"))
        assertEquals("Corrected Title.md", export.fileName)
        assertTrue(markdown.contains("authors: [\"Grace\"]"))
        assertTrue(markdown.contains("series: \"Other Series #2\""))
        assertTrue(markdown.contains("# Corrected Title"))
    }

    @Test fun quoteWithoutNoteIsQuotedAndDated() {
        val markdown = export(quotes = listOf(quote("A quote"))).markdown("Bookmarks", ZoneId.of("UTC"))
        assertTrue(markdown.contains("1970-01-01\n> A quote"))
        assertFalse(markdown.contains("__"))
    }

    @Test fun multilineAndMarkdownPunctuationAreEscaped() {
        val markdown = export(quotes = listOf(quote("first\n> *literal*", note = "note *text*")))
            .markdown("Bookmarks", ZoneId.of("UTC"))
        assertTrue(markdown.contains("> first\n> \\> \\*literal\\*"))
        assertTrue(markdown.contains("_note \\*text\\*_"))
    }

    @Test fun orderedQuotesKeepChapterTransitionsStarsAndBookmarks() {
        val bookmarks = listOf(Bookmark(bookId = "id", xpointer = "b", text = "Here", chapter = "Two", createdAt = 0))
        val markdown = export(quotes = listOf(
            quote("later", "b", "Two", starred = true), quote("earlier", "a", "One"), quote("last", "c", "One"),
        ), bookmarks = bookmarks, order = mapOf("a" to 1, "b" to 2, "c" to 3))
            .markdown("Закладки", ZoneId.of("UTC"))
        assertTrue(markdown.indexOf("> earlier") < markdown.indexOf("> ✱ later"))
        assertTrue(markdown.indexOf("> ✱ later") < markdown.indexOf("> last"))
        assertTrue(markdown.contains("## Закладки"))
        assertTrue(markdown.contains("1970-01-01 — Two: Here"))
    }
}
