package org.evsyukov.perigee.engine

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UserFontFilesTest {
    @Test
    fun automaticWeightUsesTheFaceDefaultAndPreservesBookWeights() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val font = File.createTempFile("comfortaa-light", ".ttf", context.cacheDir)
        val book = File.createTempFile("font-weight", ".fb2", context.cacheDir)
        try {
            val bytes = instrumentation.context.assets.open("font-transfer/Comfortaa-Variable.ttf").use { it.readBytes() }
            // Give the existing variable test font a non-400 axis default to exercise auto detection.
            val sfnt = ByteBuffer.wrap(bytes)
            val fvar = (0 until sfnt.getShort(4).toInt()).map { 12 + it * 16 }
                .single { sfnt.getInt(it) == 0x66766172 } // fvar
                .let { sfnt.getInt(it + 8) }
            val axes = fvar + sfnt.getShort(fvar + 4)
            val axisSize = sfnt.getShort(fvar + 10)
            val weight = (0 until sfnt.getShort(fvar + 8).toInt()).map { axes + it * axisSize }
                .single { sfnt.getInt(it) == 0x77676874 } // wght
            sfnt.putInt(weight + 8, 300 shl 16)
            font.writeBytes(bytes)
            assertTrue("Comfortaa" in Engine.useUserFontFiles(context, listOf(font)))

            book.writeText(
                """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
<description><title-info><book-title>Weight</book-title><lang>en</lang></title-info></description>
<body><section><p>Normal letters and <strong>bold letters</strong>.</p></section></body></FictionBook>""",
            )
            val auto = EngineSettings(fontFace = "Comfortaa", fontSize = 44)
            val reader = BookReader.open(context, book, 800, 800, auto, densityDpi = 320)
            try {
                val automatic = reader.current().bitmap
                val reference = reader.apply(auto.copy(fontWeight = 400, userCss = "p { font-weight: 300; }"))
                assertTrue("normal uses 300, while strong still uses 700", automatic.sameAs(reference.bitmap))
                val manual = reader.apply(auto.copy(fontWeight = 400)).bitmap
                assertFalse("a manual 400 actually changes the ordinary text", automatic.sameAs(manual))
                val literal400 = reader.apply(auto.copy(userCss = "p { font-weight: 400; }"))
                assertTrue("an explicit 400 is preserved", manual.sameAs(literal400.bitmap))
                assertTrue("returning to auto restores the initial page", automatic.sameAs(reader.apply(auto).bitmap))
            } finally {
                reader.close()
            }
        } finally {
            Engine.useUserFontFiles(context, emptyList())
            book.delete()
            font.delete()
        }
    }

    @Test
    fun variableFontAdvancesMatchForReaderAndCssWeights() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val font = File.createTempFile("comfortaa", ".ttf", context.cacheDir)
        val book = File.createTempFile("advances", ".fb2", context.cacheDir)
        try {
            instrumentation.context.assets.open("font-transfer/Comfortaa-Variable.ttf").use { input ->
                font.outputStream().use { input.copyTo(it) }
            }
            book.writeText(
                """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
<description><title-info><book-title>Weight</book-title><lang>en</lang></title-info></description>
<body><section><p>Normal letters and more letters.</p></section></body></FictionBook>""",
            )
            val auto = EngineSettings(fontFace = "Comfortaa", fontSize = 44)
            // Reinstall between opens so the CSS path cannot reuse the reader's cached advances.
            suspend fun page(settings: EngineSettings): Bitmap {
                assertTrue("Comfortaa" in Engine.useUserFontFiles(context, listOf(font)))
                val reader = BookReader.open(context, book, 800, 800, settings, densityDpi = 320)
                try {
                    return reader.current().bitmap
                } finally {
                    reader.close()
                }
            }
            val manual = page(auto.copy(fontWeight = 300))
            Engine.useUserFontFiles(context, emptyList())
            val css = page(auto.copy(userCss = "p { font-weight: 300; }"))
            assertTrue("the first word has the same spacing", manual.sameAs(css))
        } finally {
            Engine.useUserFontFiles(context, emptyList())
            book.delete()
            font.delete()
        }
    }

    @Test
    fun addingAndRemovingAFontUpdatesAnOpenBookAndThePicker() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("comfortaa", ".ttf", context.cacheDir)
        instrumentation.context.assets.open("font-transfer/Comfortaa-Variable.ttf").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val book = TestBooks.russianFb2(context.cacheDir)
        val settings = EngineSettings(fontFace = "Comfortaa", fontFilesRevision = Engine.fontFilesRevision)
        val reader = BookReader.open(context, book, 600, 800, settings, densityDpi = 320)
        try {
            val before = reader.current()
            val position = reader.position
            assertTrue("Comfortaa" in Engine.useUserFontFiles(context, listOf(file)))
            val installed = reader.apply(settings.copy(fontFilesRevision = Engine.fontFilesRevision))
            assertNotEquals("the new font is drawn on the existing view", fingerprint(before), fingerprint(installed))
            assertEquals(position, reader.position)
            withContext(Engine.thread) {
                EngineDocument.open(context, book, 600, 800, settings.copy(fontSize = 63), 320, cacheable = false).use { doc ->
                    // Comfortaa's x-height is 0.547 em. A fresh open must use the installed file too.
                    assertEquals("Comfortaa", doc.drawnFace)
                    assertEquals(61, doc.engineFontSize)
                }
            }
            assertFalse("Comfortaa" in Engine.useUserFontFiles(context, emptyList()))
            val removed = reader.apply(settings.copy(fontFilesRevision = Engine.fontFilesRevision))
            assertEquals("the old fallback is drawn again", fingerprint(before), fingerprint(removed))
            assertEquals(position, reader.position)
        } finally {
            reader.close()
            Engine.useUserFontFiles(context, emptyList())
            file.delete()
        }
    }

    private fun fingerprint(page: Page): Int = with(page.bitmap) {
        IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }.contentHashCode()
    }
}
