package org.evsyukov.perigee.reader

import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderFontsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun allAgreedFamiliesHavePinnedCatalogFiles() {
        val catalog = File("src/main/assets/font-catalog.tsv").bufferedReader().useLines(::readFontCatalog)
        assertEquals(
            setOf(
                "Alegreya", "Andika", "Charis SIL", "Comfortaa", "Droid Serif", "Inter", "Lora", "Merriweather",
                "Noto Sans JP", "Noto Sans KR", "Noto Sans Mongolian", "Noto Sans SC", "Noto Sans TC",
                "OpenDyslexic", "Piaro Serif", "Piazzolla", "PT Sans", "Roboto Condensed", "Roboto Mono",
                "Roboto Slab", "Source Sans 3", "Source Serif 4", "Tinos",
            ),
            catalog.keys,
        )
        assertEquals(55, catalog.values.sumOf { it.size })
        val andika = catalog.getValue("Andika")
        assertEquals(4, andika.size)
        assertEquals("Andika-Regular.ttf", andika.first().url.path.substringAfterLast('/'))
        val styles = mapOf(
            "Alegreya" to 2, "Charis SIL" to 4, "Inter" to 2, "Lora" to 2, "OpenDyslexic" to 4,
            "Piaro Serif" to 2, "Piazzolla" to 4, "Source Sans 3" to 4, "Source Serif 4" to 2, "Tinos" to 4,
        )
        for ((family, count) in styles) {
            val files = catalog.getValue(family)
            assertEquals(count, files.size)
            assertTrue("$family regular needs to be first", files.first().url.path.substringAfterLast('/').let {
                !it.contains("Italic") && !it.contains("Bold")
            })
        }
        assertTrue(catalog.values.flatten().all { Regex("/[0-9a-f]{40}/").containsMatchIn(it.url.path) })
        val coverageFiles = File("src/main/assets/font-catalog-coverage.tsv").readLines().map { it.substringBefore('\t') }.toSet()
        assertEquals(catalog.values.flatten().map { it.sha256 }.toSet(), coverageFiles)
    }

    @Test
    fun theDownloadMustMatchBothSizeAndDigest() = runBlocking {
        val data = "abc".toByteArray()
        val entry = CatalogFont(3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", URI("https://example.com/font.ttf"))
        val file = folder.newFile()
        verifyFontDownload(entry, data.inputStream(), file)
        assertArrayEquals(data, file.readBytes())
        assertTrue(runCatching { verifyFontDownload(entry, "abd".byteInputStream(), file) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { verifyFontDownload(entry, "ab".byteInputStream(), file) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { verifyFontDownload(entry, "abcd".byteInputStream(), file) }.exceptionOrNull() is IOException)
    }

    @Test
    fun aMissingSavedFaceUsesAnAvailableOfflineFace() {
        assertEquals("Roboto", availableFont("Alice", listOf("Literata", "Roboto")))
        assertEquals("Literata", availableFont("Roboto", listOf("Literata", "PT Serif")))
        assertEquals("Alice", availableFont("Alice", listOf("Alice", "Roboto")))
    }

    @Test
    fun allFontsIncludesInstalledAndDownloadableFacesOutsideThePhoneLanguage() {
        val choices = FontChoices(listOf("Roboto", "Reader Mongolian"), setOf("Noto Sans Mongolian"), null, true)
        val matching = FontMatches(listOf("Roboto"), noneCompatible = false)
        assertEquals(listOf("Roboto"), choices.visibleNames(matching, showAll = false))
        assertEquals(listOf("Noto Sans Mongolian", "Reader Mongolian", "Roboto"), choices.visibleNames(matching, showAll = true))
    }
}
