package org.evsyukov.perigee.library

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.io.InputStream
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
            val first = importer.take(uri) as Imported.Kept
            assertEquals(original.size.toLong(), File(first.path).length())
            library.reopen(library.books().first().single())
            library.savePosition(first.id, "epubcfi(/6/2!/4/2/2:0)", 0.25f)
            library.addBookmark(first.id, "epubcfi(/6/2!/4/2/2:1)", "marked words", null)
            val again = importer.take(uri) as Imported.Kept
            assertEquals(first, again)
            val kept = library.books().first().single()
            assertEquals("sample", kept.title)
            assertEquals(64, kept.id.length)
            assertEquals(first.path, kept.path)
            assertEquals("epubcfi(/6/2!/4/2/2:0)", kept.xpointer)
            assertEquals(0.25f, kept.progress, 0f)
            assertEquals("marked words", library.bookmarks(first.id).first().single().text)
            assertArrayEquals(original, File(kept.path).readBytes())
            assertArrayEquals(original, source.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun providerFailuresAreToldApartAndLeaveNothingBehind() = runBlocking {
        assumeTrue(BuildConfig.FOLIATE_TRIAL)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val library = Library.inMemory(context)
        val root = File(context.cacheDir, "trial-provider-failures").apply { deleteRecursively(); mkdirs() }
        val dir = File(root, "books")
        val source = TestBook.epub(File(root, "sample.epub"), "Trial")
        val original = source.readBytes()
        val senders = HashMap<Uri, Pair<() -> String, () -> InputStream?>>()
        fun uri(name: () -> String, open: () -> InputStream?): Uri =
            Uri.parse("content://sender.example/${senders.size}").also { senders[it] = name to open }
        val importer = BookImport(context, library, Covers.get(context),
            describe = { _, _, _ -> error("native metadata") }, dir = dir,
            nameOf = { senders.getValue(it).first() }, open = { senders.getValue(it).second() })
        val half = object : InputStream() {
            private val from = original.inputStream()
            private var given = 0
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (given > 0) throw IOException("sender went away")
                return from.read(b, off, minOf(len, 512)).also { given += it }
            }
        }
        try {
            assertEquals(Imported.Failed("None.epub", ImportFailure.NoFile),
                importer.take(uri({ "None.epub" }) { null }))
            assertEquals(Imported.Failed("Gone.epub", ImportFailure.NoFile),
                importer.take(uri({ "Gone.epub" }) { throw java.io.FileNotFoundException() }))
            assertEquals(Imported.Failed("Denied.epub", ImportFailure.Denied),
                importer.take(uri({ "Denied.epub" }) { throw SecurityException() }))
            assertEquals(Imported.Failed("Half.epub", ImportFailure.NotCopied),
                importer.take(uri({ "Half.epub" }) { half }))
            assertEquals(Imported.Failed("Odd.epub", ImportFailure.NotCopied),
                importer.take(uri({ "Odd.epub" }) { throw IllegalStateException("provider") }))
            val unnamed = uri({ throw SecurityException() }, { original.inputStream() })
            assertEquals(Imported.Failed(unnamed.lastPathSegment!!, ImportFailure.Denied),
                importer.take(unnamed))
            assertTrue("nothing copied on failure", dir.list().orEmpty().isEmpty())
            assertTrue("no book joined on failure", library.books().first().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
