package org.evsyukov.perigee.library

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.evsyukov.perigee.BuildConfig
import org.evsyukov.perigee.data.Covers
import org.evsyukov.perigee.data.Fb2Archive
import org.evsyukov.perigee.data.Folder
import org.evsyukov.perigee.data.FoundBook
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.engine.Engine

/** What a look through a folder changed. */
data class ScanResult(val found: Int, val lost: Int, val unreadable: Int)

/**
 * Brings the library in line with a folder: books that appeared or changed
 * are read for title, authors, series and cover; books that went away leave.
 * A file is read where it lies, nothing is copied.
 */
class LibraryScanner(
    private val context: Context,
    private val library: Library,
    private val covers: Covers,
    /** Notes about files being read, kept across runs of the app. */
    private val notes: File = File(context.filesDir, "scan"),
    private val describe: Describe = Engine::describe,
) {
    private val reading = File(notes, "reading")
    private val skipped = File(notes, "skipped")

    /**
     * Returns null, changing nothing, when the folder cannot be listed: its
     * books may be back the next time, as with a card taken out.
     *
     * @param onFound told how many books were found so far, after each one
     */
    suspend fun scan(folder: Folder, source: BookSource, onFound: suspend (Int) -> Unit = {}): ScanResult? = withContext(Dispatchers.IO) {
        val files = try {
            source.files()
        } catch (e: IOException) {
            return@withContext null
        }
        val avoid = filesToAvoid()
        val known = library.filesIn(folder.id).associateBy { it.uri }
        val present = HashSet<String>()
        var found = 0
        var unreadable = 0
        for (file in files) {
            ensureActive()
            val format = Library.formatOf(file.name)
            if (format.isEmpty()) continue
            val was = known[file.uri]
            // A book recorded as an archive is read again: it may be from before archives were told by the book
            // inside. So is one recorded before books were read for what they are about.
            if (was != null && was.fileSize == file.size && was.fileModified == file.modified && was.described &&
                (if (BuildConfig.FOLIATE_TRIAL) was.format == format else was.format != ARCHIVE)
            ) {
                present += file.uri
                continue
            }
            val book = if (file.key() in avoid) null else read(file, format)
            if (book == null) {
                unreadable++
                continue
            }
            if (!BuildConfig.FOLIATE_TRIAL && was != null && was.format == ARCHIVE && book.format != ARCHIVE && was.id != book.id) {
                // The same file under the fingerprint of the book inside: what the reader left in it goes along.
                val stale = library.reidentify(was.id, book.id, book.format)
                if (stale.isNotEmpty()) keepUnpacked(File(stale), book.id, book.format)
                // Read just now, the book keeps its cover under the new fingerprint.
                covers.file(was.id).delete()
            }
            library.found(folder.id, book)
            present += file.uri
            found++
            onFound(found)
        }
        val gone = known.keys - present
        library.lost(folder.id, gone)
        ScanResult(found, gone.size, unreadable)
    }

    /**
     * The archive the app kept to read a book from becomes the book inside, so
     * that the app can start on it as before. A copy the book already has stays.
     */
    private suspend fun keepUnpacked(archive: File, bookId: String, format: String) {
        if (archive.isFile && library.book(bookId)?.path.isNullOrEmpty()) {
            val target = File(File(context.filesDir, "books").apply { mkdirs() }, "$bookId.$format")
            if (archive.inputStream().use { Fb2Archive.unpack(it, target) }) library.setLocalCopy(bookId, target)
        }
        archive.delete()
    }

    private suspend fun read(file: SourceFile, format: String): FoundBook? {
        notes.mkdirs()
        reading.writeText(file.key())
        try {
            val descriptor = context.contentResolver.openFileDescriptor(Uri.parse(file.uri), "r") ?: return null
            return descriptor.use {
                val book = readBook(context, covers, it, file.name, format, describe) ?: return null
                FoundBook(
                    book.id, file.uri, file.size, file.modified, book.format, book.title, book.authors, book.language,
                    book.series, book.seriesNumber, book.hasCover, book.description,
                )
            }
        } catch (e: IOException) {
            return null
        } catch (e: SecurityException) {
            return null
        } finally {
            reading.delete()
        }
    }

    /**
     * The engine is native code reading whatever the reader has in a folder.
     * If the app went down while a file was read, the note about it is still
     * there. Once may be chance, as when the app is swiped away in the middle
     * of a look; a file this happened to twice is passed by from then on, so
     * that the app does not fall over it at every start. A changed file gets
     * another try.
     */
    private fun filesToAvoid(): Set<String> {
        if (reading.isFile) {
            skipped.appendText(reading.readText() + "\n")
            reading.delete()
        }
        if (!skipped.isFile) return emptySet()
        return skipped.readLines().groupingBy { it }.eachCount().filterValues { it >= STRIKES }.keys
    }

    private fun SourceFile.key() = "$uri $size $modified"

    private companion object {
        const val STRIKES = 2
    }
}
