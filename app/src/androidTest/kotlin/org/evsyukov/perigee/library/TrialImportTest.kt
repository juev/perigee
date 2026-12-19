package org.evsyukov.perigee.library

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.BuildConfig
import org.evsyukov.perigee.data.Covers
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.reader.TestBook
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class TrialImportTest {
    @Test fun onlyValidatedCopiesEnterTheTrialLibrary() = runBlocking {
        assumeTrue(BuildConfig.FOLIATE_TRIAL)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val library = Library.inMemory(context)
        val root = File(context.cacheDir, "trial-import").apply { deleteRecursively(); mkdirs() }
        val dir = File(root, "books")
        val source = TestBook.epub(File(root, "sample.epub"), "Trial")
        val original = source.readBytes()
        val uri = Uri.parse("content://sender.example/book")
        var name = "sample.epub"
        var bytes = original
        val importer = BookImport(context, library, Covers.get(context),
            describe = { _, _, _ -> error("native metadata") }, dir = dir,
            nameOf = { name }, open = { bytes.inputStream() })
        try {
            for (format in Library.FORMATS - "epub") {
                name = "sample.$format"
                assertTrue(importer.take(uri) is Imported.Failed)
            }
            name = "sample.epub"
            bytes = "invalid".toByteArray()
            assertTrue(importer.take(uri) is Imported.Failed)
            assertTrue(dir.list().orEmpty().isEmpty())
            bytes = original
            assertTrue(importer.take(uri) is Imported.Kept)
            assertTrue(importer.take(uri) is Imported.Kept)
            val kept = library.books().first().single()
            assertEquals("sample", kept.title)
            assertEquals(64, kept.id.length)
            assertArrayEquals(original, File(kept.path).readBytes())
            assertArrayEquals(original, source.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}
