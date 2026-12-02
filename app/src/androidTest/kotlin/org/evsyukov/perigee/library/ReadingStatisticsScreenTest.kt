package org.evsyukov.perigee.library

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.ReadingStatus
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingStatisticsScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun localReadingAppearsInThePeriodsAndGoesAwayWithTheBook() {
        val context = rule.activity
        val library = Library.inMemory(context)
        val file = File.createTempFile("activity-", ".fb2", context.cacheDir)
        val book = runBlocking {
            val book = library.open(file, "Evening reading", "")
            library.addPageRead(book.id, 3, 10, Instant.now().epochSecond, 25)
            library.setStatus(book.id, ReadingStatus.Read)
            book
        }
        var closed = false
        try {
            rule.setContent { MaterialTheme { ReadingStatisticsScreen(onClose = { closed = true }, library = library) } }
            val title = context.getString(R.string.reading_statistics_today)
            rule.waitUntil(10_000) { rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(title).assertIsDisplayed()
            rule.onNodeWithText(context.getString(R.string.reading_statistics_week)).assertIsDisplayed()
            rule.onNodeWithText(context.getString(R.string.reading_statistics_month)).assertIsDisplayed()
            rule.onNodeWithText("Evening reading").assertIsDisplayed()

            runBlocking { library.remove(book.id) }
            val empty = context.getString(R.string.reading_statistics_empty)
            rule.waitUntil(10_000) { rule.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(empty).assertIsDisplayed()
            rule.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
            rule.runOnIdle { assertTrue(closed) }
        } finally {
            file.delete()
        }
    }
}
