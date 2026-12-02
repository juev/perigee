package org.evsyukov.perigee.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A database written by an earlier version of the app opens in this one with nothing lost. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, ReadingDatabase::class.java)

    @Test
    fun metadataOverridesAreEmptyAfterUpgradingAnEighteenDatabase() = runBlocking {
        val name = "metadata-upgrade.db"
        helper.createDatabase(name, 18).use { db ->
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt) " +
                    "VALUES ('metadata', '', 'File title', 'File author', NULL, 0, 0)",
            )
        }
        helper.runMigrationsAndValidate(name, 19, true).close()

        val database = Room.databaseBuilder(instrumentation.targetContext, ReadingDatabase::class.java, name).build()
        try {
            val book = checkNotNull(Library(database) { 1000 }.book("metadata"))
            assertNull(book.titleOverride)
            assertNull(book.authorOverride)
            assertEquals("File title", book.effectiveTitle)
            assertEquals("File author", book.effectiveAuthor)
        } finally {
            database.close()
        }
    }

    @Test
    fun booksOfTheFirstVersionKeepPositionBookmarksAndQuotes() = runBlocking {
        helper.createDatabase(NAME, 1).use { db ->
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt) " +
                    "VALUES ('abc', '/data/books/a.fb2', 'Old Title', 'Old Author', '/body/p[4]', 0.25, 77)",
            )
            db.execSQL(
                "INSERT INTO bookmarks (bookId, xpointer, text, chapter, createdAt) " +
                    "VALUES ('abc', '/body/p[2]', 'words', 'One', 5)",
            )
            db.execSQL(
                "INSERT INTO quotes (bookId, start, `end`, text, note, color, chapter, createdAt, updatedAt) " +
                    "VALUES ('abc', '/a', '/b', 'quoted', 'note', 255, NULL, 6, 6)",
            )
        }
        helper.runMigrationsAndValidate(NAME, 2, true).close()
        helper.runMigrationsAndValidate(NAME, 3, true).close()
        helper.runMigrationsAndValidate(NAME, 4, true).close()
        helper.runMigrationsAndValidate(NAME, 5, true).close()
        helper.runMigrationsAndValidate(NAME, 6, true).close()
        helper.runMigrationsAndValidate(NAME, 7, true).use { db ->
            // A book of a folder, as the version before books were read for what they are about left it.
            db.execSQL("INSERT INTO folders (id, uri, name, addedAt) VALUES (3, 'content://tree/books', 'Books', 1)")
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt, uri, folderId, fileSize, fileModified, format) " +
                    "VALUES ('def', '', 'In A Folder', 'Its Author', NULL, 0, 0, 'content://tree/books/b.fb2', 3, 10, 20, 'fb2')",
            )
        }
        helper.runMigrationsAndValidate(NAME, 8, true).close()

        val database = Room.databaseBuilder(instrumentation.targetContext, ReadingDatabase::class.java, NAME).build()
        try {
            val library = Library(database) { 1000 }
            val book = library.books().first().single { it.id == "abc" }
            assertEquals("Old Title", book.title)
            assertEquals("/body/p[4]", book.xpointer)
            assertEquals(0.25f, book.progress)
            assertEquals(77L, book.openedAt)
            assertEquals("abc", library.lastOpened()?.id)
            assertNull(book.uri)
            assertFalse(book.favorite)
            assertEquals(ReadingStatus.None, book.status)
            assertNull(book.serverFileId)
            assertNull(book.serverLikeId)
            assertFalse("a place from before is not news to a server", book.placeUnsent)
            assertFalse(book.stateUnsent)
            assertNull(book.rating)
            assertEquals(setOf("abc", "def"), library.unmatched(all = false).toSet())
            // Marks made before they were stamped get a stamp by when they were made, once, and are still to be sent.
            val (bookmarks, quotes) = library.marksOf("abc")
            assertEquals(Stamps.of(5), bookmarks.single().stamp)
            assertEquals(Stamps.of(6), quotes.single().stamp)
            assertTrue(quotes.single().unsent)
            assertFalse(bookmarks.single().sent)
            assertEquals("words", library.bookmarks("abc").first().single().text)
            assertEquals("note", library.quotes("abc").first().single().note)
            // What a book is about was never read from the files of these: both are due a reading.
            assertNull(book.description)
            assertEquals(listOf("abc"), library.keptUndescribed().map { it.id })
            assertFalse(library.filesIn(3).single().described)
            library.found(3, FoundBook("def", "content://tree/books/b.fb2", 10, 20, "fb2", "In A Folder", listOf("Its Author"), "en", "", "", false))
            assertTrue("read, and found to say nothing", library.filesIn(3).single().described)
            assertEquals("", library.book("def")?.description)
        } finally {
            database.close()
        }
    }

    @Test
    fun epubsReadBeforeTheyWereToldFromAListAreReadAgain() = runBlocking {
        helper.createDatabase(NAME, 8).use { db ->
            db.execSQL("INSERT INTO folders (id, uri, name, addedAt) VALUES (3, 'content://tree/books', 'Books', 1)")
            // Kept in the app, as one opened by hand or from the server.
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt, format, series, description) " +
                    "VALUES ('kept', '/data/books/kept.epub', 'Kept', '', '/body/p[9]', 0.5, 7, 'epub', 'The Guardian''s Best 100 Novels', 'About it')",
            )
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt, uri, folderId, fileSize, fileModified, format, series, description) " +
                    "VALUES ('found', '', 'Found', '', NULL, 0, 0, 'content://tree/books/f.epub', 3, 10, 20, 'epub', 'A Reading List', '')",
            )
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt, uri, folderId, fileSize, fileModified, format, series, description) " +
                    "VALUES ('fb2', '', 'Not An EPUB', '', NULL, 0, 0, 'content://tree/books/b.fb2', 3, 11, 21, 'fb2', 'Its Series', 'About')",
            )
        }
        helper.runMigrationsAndValidate(NAME, 9, true).close()

        val database = Room.databaseBuilder(instrumentation.targetContext, ReadingDatabase::class.java, NAME).build()
        try {
            val library = Library(database) { 1000 }
            assertEquals(listOf("kept"), library.keptUndescribed().map { it.id })
            val files = library.filesIn(3).associateBy { it.id }
            assertFalse("read again at the next look at the folder", files.getValue("found").described)
            assertTrue("other books are not read again", files.getValue("fb2").described)
            val kept = checkNotNull(library.book("kept"))
            assertEquals("where the reader stopped is kept", "/body/p[9]", kept.xpointer)
            assertEquals(7L, kept.openedAt)
        } finally {
            database.close()
        }
    }

    @Test
    fun ratingsNotSentBeforeTheyHadATimeOfTheirOwnStillGo() = runBlocking {
        helper.createDatabase(NAME, 14).use { db ->
            // A status or a rating not sent yet, and one the server took.
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt, serverBookId, serverFileId, rating, " +
                    "stateChangedAt, statePushedAt, statusChangedAt) VALUES ('waiting', '', 'Waiting', '', NULL, 0, 0, 7, 70, 4, 50, 10, 0)",
            )
            db.execSQL(
                "INSERT INTO books (id, path, title, author, xpointer, progress, openedAt, serverBookId, serverFileId, rating, " +
                    "stateChangedAt, statePushedAt, statusChangedAt) VALUES ('sent', '', 'Sent', '', NULL, 0, 0, 8, 80, 3, 50, 50, 40)",
            )
        }

        val database = Room.databaseBuilder(instrumentation.targetContext, ReadingDatabase::class.java, NAME).build()
        try {
            val library = Library(database) { 1000 }
            val waiting = checkNotNull(library.book("waiting"))
            assertTrue("which of the two waited is not known, so the rating does", waiting.ratingUnsent)
            assertEquals(50L, waiting.ratingChangedAt)
            assertEquals(4, waiting.rating)
            assertTrue(waiting.stateUnsent)
            val sent = checkNotNull(library.book("sent"))
            assertFalse(sent.ratingUnsent)
            assertFalse(sent.stateUnsent)
            assertEquals(3, sent.rating)
        } finally {
            database.close()
        }
    }

    @Test
    fun existingPageEventsSurviveTheLocalHistoryMigration() = runBlocking<Unit> {
        helper.createDatabase(NAME, 15).use { db ->
            db.execSQL("INSERT INTO books (id, path, title, author, xpointer, progress, openedAt, serverBookId, serverFileId, status, statusChangedAt) " +
                "VALUES ('reading', '', 'Reading', '', '/body/p[2]', 0.25, 1000, 7, 70, 'Read', 1000)")
            db.execSQL("INSERT INTO page_reads (id, bookId, page, totalPages, startedAt, seconds) VALUES (17, 'reading', 2, 8, 100, 30)")
        }
        helper.runMigrationsAndValidate(NAME, 16, true).close()
        val database = Room.databaseBuilder(instrumentation.targetContext, ReadingDatabase::class.java, NAME).build()
        try {
            val library = Library(database) { 1000 }
            val read = library.readingActivity(0, 200).first().single()
            assertEquals(PageRead(17, "reading", 2, 8, 100, 30), read)
            assertEquals(listOf(read), library.pageReadsToSend(10))
            assertEquals("/body/p[2]", library.book("reading")?.xpointer)
            assertEquals(ReadingStatus.Read, library.book("reading")?.status)
            assertEquals(0L, library.readingActivityBooks().first().single().finishedAt)
        } finally {
            database.close()
        }
    }

    private companion object {
        const val NAME = "migration-test.db"
    }
}
