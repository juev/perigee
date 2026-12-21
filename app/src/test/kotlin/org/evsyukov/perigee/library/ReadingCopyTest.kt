package org.evsyukov.perigee.library

import java.util.zip.ZipFile
import org.evsyukov.perigee.reader.TrialArchive
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Assert.*

internal fun passages(format: String) = (0..199).map { "PERIGEE-$format-$it. The quick brown fox jumps over the lazy dog." }

internal fun checkReadingCopy(source: java.io.File, format: String) {
    val book = validatedReadingCopy(source.parentFile!!, source, format, "Fixture $format")
    try {
        val body = ZipFile(book).use { zip ->
            zip.entries().asSequence().filter { it.name.endsWith(".xhtml") }
                .joinToString { zip.getInputStream(it).bufferedReader().use { it.readText() } }
        }
        var last = -1
        for (passage in passages(format)) {
            val next = body.indexOf(passage, last + 1)
            assertTrue("missing or reordered: $passage", next > last)
            last = next
        }
        System.getenv("PERIGEE_PUBLIC_FIXTURES")?.let { dir ->
            source.copyTo(java.io.File(dir, "sample.$format"), overwrite = true)
            book.copyTo(java.io.File(dir, "$format.epub"), overwrite = true)
        }
    } finally {
        book.delete()
    }
}

class ReadingCopyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun readingCopyEscapesTextAndKeepsTheLastPassage() {
        val book = folder.newFile("read.epub")
        val text = "Начало <script> & текст\n" + "Ж".repeat(300000) + "\nПоследний абзац"
        writeReadingCopy(book, "A & B", text)
        TrialArchive.validate(book)
        ZipFile(book).use { zip ->
            val pages = zip.entries().asSequence().filter { it.name.endsWith(".xhtml") }
                .map { zip.getInputStream(it).bufferedReader().use { it.readText() } }.toList()
            assertTrue(pages.size > 1)
            assertTrue(pages.first().contains("Начало &lt;script&gt; &amp; текст"))
            assertEquals(300000, pages.sumOf { page -> page.count { it == 'Ж' } })
            assertTrue(pages.last().contains("Последний абзац"))
        }
    }
}
