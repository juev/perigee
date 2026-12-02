package org.evsyukov.perigee.data

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryBackupTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val migrations = MigrationTestHelper(instrumentation, ReadingDatabase::class.java)

    @Test
    fun recordsTravelWithoutBooksOrCredentialsAndReplaceTheDestination() = runBlocking {
        OfflineLibrary(folder.newFolder()).use { from ->
            OfflineLibrary(folder.newFolder()).use { to ->
                val file = folder.newFile("example.fb2").apply { writeText("the book file itself") }
                val id = from.library.open(file, "Example", "Author").id
                from.library.setMetadataOverrides(id, BookMetadataOverrides(title = "Reader title", author = "Reader author", language = "ru"))
                val cover = from.addCover(id)
                from.library.savePosition(id, "/body/p[8]", 0.6f)
                from.library.setStatus(id, ReadingStatus.Read)
                from.library.setRating(id, 4)
                from.library.setReview(id, "Review")
                from.library.addBookmark(id, "/body/p[2]", "Page", "Chapter")
                from.library.addQuote(id, "/body/p[3]", "/body/p[4]", "Words", 42, "Chapter", "Note")
                from.library.addPageRead(id, 4, 10, 100, 30)
                val collection = checkNotNull(from.library.collection("Loans"))
                from.library.addToCollection(collection.id, id)
                from.library.onServer(id, 14, 15)
                from.database.dao().insert(Catalog(url = "https://user:password@example.org/feed", title = "Catalog", user = "user", secret = "opds-secret", addedAt = 1))
                from.database.dao().insert(account())
                from.preferences.update { it.copy(fontSize = 24, userCss = "p { color: blue }", externalTtsKey = "tts-secret") }
                from.preferences.saveAppearanceProfile("Blue")

                val zip = folder.newFile("library.zip")
                from.backup.export("0.5.2") { zip.outputStream() }
                val unpacked = folder.newFolder()
                BackupArchive.extract(zip, unpacked)
                SQLiteDatabase.openDatabase(unpacked.resolve(BackupArchive.DATABASE).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("SELECT * FROM accounts", null).use { assertFalse(it.moveToFirst()) }
                    db.rawQuery("SELECT url, user, secret FROM catalogs", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(listOf("https://example.org/feed", "", ""), List(3) { column -> it.getString(column) })
                    }
                    db.rawQuery("SELECT path, uri, serverFileId FROM books", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals("", it.getString(0))
                        assertTrue(it.isNull(1))
                        assertTrue(it.isNull(2))
                    }
                    db.rawQuery("SELECT titleOverride, authorOverride, languageOverride FROM books", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(listOf("Reader title", "Reader author", "ru"), List(3) { column -> it.getString(column) })
                    }
                }
                assertFalse(unpacked.resolve(BackupArchive.PREFERENCES).readBytes().decodeToString().contains("tts-secret"))

                val old = to.library.open(folder.newFile().apply { writeText("a different book") }, "Old", "").id
                to.preferences.update { it.copy(externalTtsKey = "destination-key") }
                to.database.dao().insert(account())
                to.backup.restore { zip.inputStream() }
                assertNull(to.library.book(old))
                assertEquals(0.6f, to.library.book(id)?.progress)
                assertEquals("/body/p[8]", to.library.book(id)?.xpointer)
                assertEquals("Reader title", to.library.book(id)?.effectiveTitle)
                assertEquals("Reader author", to.library.book(id)?.effectiveAuthor)
                assertEquals("ru", to.library.book(id)?.effectiveLanguage)
                assertEquals("statistics use the corrected title", "Reader title", to.library.readingActivityBooks().first().single().title)
                assertEquals(ReadingStatus.Read, to.library.book(id)?.status)
                assertEquals(1000L, to.library.readingActivityBooks().first().single().finishedAt)
                assertEquals(4, to.library.book(id)?.rating)
                assertEquals("Review", to.library.book(id)?.review)
                assertEquals("Note", to.library.quotes(id).first().single().note)
                assertEquals("Page", to.library.bookmarks(id).first().single().text)
                assertEquals("Loans", to.library.collections().first().single().name)
                assertEquals(id, to.library.collectionBooks().first().single().bookId)
                assertEquals(30, to.library.readingActivity(0, 1000).first().single().seconds)
                assertTrue(to.library.books().first().isEmpty())
                assertEquals(id, to.library.open(file, "", "").id)
                assertEquals("/body/p[8]", to.library.book(id)?.xpointer)
                assertNull(to.database.dao().account())
                assertEquals("Catalog", to.database.dao().catalogs().first().single().title)
                assertEquals("destination-key", to.preferences.prefs.first().externalTtsKey)
                assertEquals("p { color: blue }", to.preferences.prefs.first().userCss)
                assertEquals(listOf("Blue"), to.preferences.appearanceProfiles.first())
                assertTrue(cover.readBytes().contentEquals(to.covers.file(id).readBytes()))
            }
        }
    }

    @Test
    fun aTruncatedArchiveLeavesTheDestinationIntact() = runBlocking {
        OfflineLibrary(folder.newFolder()).use { to ->
            val book = to.library.open(folder.newFile(), "Keep me", "")
            to.preferences.update { it.copy(fontSize = 30) }
            val zip = folder.newFile("truncated.zip")
            to.backup.export("0.5.2") { zip.outputStream() }
            zip.writeBytes(zip.readBytes().dropLast(30).toByteArray())
            try {
                to.backup.restore { zip.inputStream() }
                fail("A damaged archive must be rejected")
            } catch (_: IOException) {
                assertEquals(book, to.library.book(book.id))
                assertEquals(30, to.preferences.prefs.first().fontSize)
            }
        }
    }

    @Test
    fun completesACoverAndSettingsRestoreAfterTheDatabaseWasCommitted() = runBlocking {
        OfflineLibrary(folder.newFolder()).use { from ->
            OfflineLibrary(folder.newFolder()).use { to ->
                val id = from.library.open(folder.newFile(), "New library", "").id
                val original = from.addCover(id)
                from.preferences.update { it.copy(fontSize = 32) }
                val zip = folder.newFile()
                from.backup.export("0.5.2") { zip.outputStream() }
                val blocked = checkNotNull(to.covers.file(id).parentFile)
                blocked.writeText("a file prevents writes to this directory")
                try {
                    to.backup.restore { zip.inputStream() }
                    fail("The cover could not be installed")
                } catch (_: LibraryBackup.PendingRestore) {
                    assertEquals("New library", to.library.book(id)?.title)
                    assertEquals(18, to.preferences.prefs.first().fontSize)
                }
                assertTrue(blocked.delete())
                to.backup.recover()
                to.backup.recover()
                assertEquals(32, to.preferences.prefs.first().fontSize)
                assertTrue(original.readBytes().contentEquals(to.covers.file(id).readBytes()))
            }
        }
    }

    @Test
    fun restoresTheVersion15DatabaseThroughRoomMigrations() = runBlocking {
        val name = "library-backup-v15"
        val book = "ab".repeat(16)
        context.deleteDatabase(name)
        try {
            migrations.createDatabase(name, 15).use { old ->
                old.execSQL("INSERT INTO books(id, path, title, author, xpointer, progress, openedAt) VALUES ('$book', '', 'Book', '', '/place', .5, 1)")
                old.execSQL("INSERT INTO bookmarks(bookId, xpointer, text, createdAt) VALUES ('$book', '/mark', 'Mark', 1)")
                old.execSQL("INSERT INTO collections(id, name, createdAt) VALUES (9, 'Saved', 1)")
                old.execSQL("INSERT INTO collection_books(collectionId, bookId) VALUES (9, '$book')")
                old.execSQL("INSERT INTO page_reads(bookId, page, totalPages, startedAt, seconds) VALUES ('$book', 3, 5, 100, 30)")
            }
            val payload = folder.newFolder()
            context.getDatabasePath(name).copyTo(payload.resolve(BackupArchive.DATABASE))
            payload.resolve(BackupArchive.PREFERENCES).writeBytes(byteArrayOf())
            payload.resolve(BackupArchive.MANIFEST).writeText(
                JSONObject()
                    .put("format", "perigee-library").put("version", 1).put("schemaVersion", 15)
                    .put("counts", JSONObject("""{"books":1,"collections":1,"collection_books":1,"bookmarks":1,"quotes":0,"page_reads":1,"catalogs":0}"""))
                    .toString(),
            )
            val zip = folder.newFile("version-15.zip")
            BackupArchive.write(payload, zip.outputStream())
            OfflineLibrary(folder.newFolder()).use { to ->
                to.backup.restore { zip.inputStream() }
                assertEquals("/place", to.library.book(book)?.xpointer)
                assertEquals("Mark", to.library.bookmarks(book).first().single().text)
                assertNotNull(to.library.collections().first().find { it.name == "Saved" })
                assertEquals(listOf(CollectionBook(9, book)), to.library.collectionBooks().first())
                assertFalse(to.library.readingActivity(0, 200).first().single().sent)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun account() = Account(
        url = "https://books.example.org", user = "reader", name = "Reader",
        accessSecret = "access-secret", accessExpiresAt = 1, refreshSecret = "refresh-secret", refreshExpiresAt = 1,
        deviceId = "device", deviceUser = "reader", deviceSecret = "device-secret", serverVersion = "3.6.0", addedAt = 1,
    )

    private inner class OfflineLibrary(directory: File) : AutoCloseable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val database = ReadingDatabase.inMemory(context)
        val library = Library(database) { 1000 }
        val preferences = ReaderPreferences.inFile(directory.resolve(BackupArchive.PREFERENCES), scope)
        val covers = Covers(directory.resolve("covers"))
        val backup = LibraryBackup(context, database, preferences, covers)
        suspend fun addCover(id: String): File {
            database.dao().update(checkNotNull(library.book(id)).copy(hasCover = true))
            val image = Bitmap.createBitmap(10, 15, Bitmap.Config.ARGB_8888)
            return covers.file(id).also { cover ->
                cover.parentFile?.mkdirs()
                cover.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
                image.recycle()
            }
        }

        override fun close() {
            scope.cancel()
            database.close()
        }
    }
}
