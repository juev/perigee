package org.evsyukov.perigee.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UserFontFilesTest {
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
