package org.evsyukov.perigee.reader

import android.icu.text.UnicodeSet
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.engine.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FontCoverageTest {
    @Test
    fun thePickerMatchesRealFacesAndKeepsInstalledFontsAcrossLanguages() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val latin = "Perigee Test Latin"
        val file = File.createTempFile("test-latin", ".ttf", context.cacheDir)
        try {
            instrumentation.context.assets.open("fonts/PerigeeTestLatin.ttf").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            assertTrue(latin in Engine.useUserFontFiles(context, listOf(file)))
            assertTrue("the font lacks both Russian letters without fallback", Engine.fontFacesCovering(context, listOf(latin), "Ёё").isEmpty())
            val choices = FontChoices(listOf(latin, "PT Serif"), setOf("Merriweather"), null, true)
            val fonts = ReaderFonts(context)

            val russian = fonts.matchingFonts(choices, Locale.forLanguageTag("ru-RU"))
            assertEquals(listOf("Merriweather", "PT Serif"), russian.names)
            assertFalse(russian.noneCompatible)
            assertTrue("filtering does not unregister the current font", latin in Engine.fontFaces(context))

            val english = fonts.matchingFonts(choices, Locale.US)
            assertEquals(listOf("Merriweather", "PT Serif", latin), english.names)
            assertFalse(english.noneCompatible)

            val japanese = fonts.matchingFonts(choices, Locale.JAPAN)
            assertEquals(english.names, japanese.names)
            assertTrue(japanese.noneCompatible)
        } finally {
            Engine.useUserFontFiles(context, emptyList())
            file.delete()
        }
    }

    @Test
    fun theReadingFontCatalogWithTheRussianLanguageFilter() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fonts = ReaderFonts(context)
        val choices = fonts.load()
        val expected = setOf(
            "Alegreya", "Andika", "Charis SIL", "Inter", "Lora", "OpenDyslexic", "Piaro Serif",
            "Piazzolla", "Source Sans 3", "Source Serif 4", "Tinos",
        )
        assertFalse("Alice" in choices.allNames)
        assertTrue(choices.downloadable.containsAll(expected))
        val russian = fonts.matchingFonts(choices, Locale.forLanguageTag("ru-RU"))
        for (family in expected) assertEquals(family, 1, russian.names.count { it == family })
        assertFalse(russian.noneCompatible)
    }

    @Test
    fun russianRequiresBothCasesAndCLDRVariantsFollowTheScript() {
        val alphabet = fontAlphabet(Locale.forLanguageTag("ru-RU"), mapOf("ru" to "[аеё]"))
        assertEquals(setOf('а', 'А', 'е', 'Е', 'ё', 'Ё'), alphabet?.toSet())
        val serbian = fontAlphabet(Locale.forLanguageTag("sr-Latn-RS"), mapOf("sr" to "[а]", "sr-Latn" to "[a]"))
        assertEquals(setOf('a', 'A'), serbian?.toSet())
    }

    @Test
    fun allPackagedExemplarsResolveToAndroidUnicodeSets() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val table = assets.open("font-exemplars.tsv").bufferedReader().useLines { rows ->
            rows.associate { line -> line.substringBefore('\t') to line.substringAfter('\t') }
        }
        for ((language, value) in table) {
            assertFalse("empty exemplar set: $language", UnicodeSet(table[value] ?: value).isEmpty)
        }
    }
}
