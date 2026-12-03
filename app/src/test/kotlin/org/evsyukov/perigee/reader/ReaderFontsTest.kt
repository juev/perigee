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
                "Alice", "Andika", "Comfortaa", "Droid Serif", "Merriweather", "Noto Sans JP", "Noto Sans KR",
                "Noto Sans Mongolian", "Noto Sans SC", "Noto Sans TC", "OpenDyslexic", "PT Sans",
                "Roboto Condensed", "Roboto Mono", "Roboto Slab",
            ),
            catalog.keys,
        )
        assertEquals(30, catalog.values.sumOf { it.size })
        for (family in listOf("Andika", "OpenDyslexic")) {
            val files = catalog.getValue(family)
            assertEquals(4, files.size)
            assertEquals("$family-Regular", files.first().url.path.substringAfterLast('/').substringBeforeLast('.'))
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
