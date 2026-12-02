package org.evsyukov.perigee.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingActivityTest {
    @Test
    fun localFinishesAreCountedOnceAndDeletionRemovesTheHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = ReadingDatabase.inMemory(context)
        try {
            var now = 100L
            val library = Library(database) { now }
            val id = "book"
            database.dao().insert(Book(id, "", "Book", "", null, 0f, 0))
            library.addPageRead(id, 4, 8, 10, 12)

            library.takeState(id, ReadingStatus.Read, null)
            assertEquals(0L, library.readingActivityBooks().first().single().finishedAt)
            library.setStatus(id, ReadingStatus.Reading)
            library.setStatus(id, ReadingStatus.Read)
            assertEquals(100L, library.readingActivityBooks().first().single().finishedAt)

            now = 200
            library.setStatus(id, ReadingStatus.Read)
            assertEquals(100L, library.readingActivityBooks().first().single().finishedAt)
            library.setStatus(id, ReadingStatus.Reading)
            assertEquals(100L, library.readingActivityBooks().first().single().finishedAt)
            library.setStatus(id, ReadingStatus.Read)
            assertEquals(200L, library.readingActivityBooks().first().single().finishedAt)

            library.pageReadsSent(library.readingActivity(0, 200).first())
            assertEquals(12, library.readingActivity(0, 200).first().single().seconds)
            library.remove(id)
            assertTrue(library.readingActivityBooks().first().isEmpty())
            assertTrue(library.readingActivity(0, 200).first().isEmpty())
        } finally {
            database.close()
        }
    }
}
