package org.evsyukov.perigee.contract

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.sync.OrbitArea
import org.evsyukov.perigee.sync.RemoteReadingDay
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reader's own page on a real bookOrbit server: who they are there, what it awards them and what it has
 * counted of their reading. Run against the version the app is written for and the latest; every part of the
 * page is compared with what the server answers to the app's own session, so a block that quietly came back
 * empty is told from one the server really has nothing for.
 */
@RunWith(AndroidJUnit4::class)
class ProfileContractTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: BookOrbitServer
    private lateinit var device: ContractDevice
    private val area get() = device.orbit.area

    @Before
    fun connect() {
        server = ContractServer.connect()
        device = reader(context)
    }

    @Test
    fun theReadersAccountIsTheOneItSignedInAs() = runBlocking<Unit> {
        val raw = server.jwt("GET", "/auth/me").json()
        val profile = area.profile()

        assertEquals(BookOrbitServer.USERNAME, profile.username)
        assertEquals(raw.getLong("id"), profile.id)
        assertTrue("the server shows a name: $profile", profile.name.isNotEmpty())
        assertEquals("a picture is asked for only when the server serves one itself", raw.optString("avatarUrl").startsWith("/"), profile.hasPicture)
    }

    @Test
    fun theAchievementsAreTheServersCatalogueWithTheReadersOwnProgress() = runBlocking<Unit> {
        val raw = server.jwt("GET", "/achievements").json()
        val achievements = area.achievements()
        assertNotNull("this server awards achievements", achievements)
        val catalogue = checkNotNull(achievements)

        assertEquals(raw.getInt("totalEarned"), catalogue.earned)
        assertEquals(raw.getInt("totalAvailable"), catalogue.total)
        assertEquals("no category is left out or made up", catalogue.total, catalogue.categories.sumOf { it.total })
        assertEquals(catalogue.earned, catalogue.categories.sumOf { it.earned })
        assertTrue("the reader has not earned more than there are", catalogue.earned <= catalogue.total)

        for (category in catalogue.categories) {
            assertTrue("a category says what it is: ${category.key}", category.label.isNotEmpty())
            assertTrue("what is in it is counted: ${category.key}", category.achievements.isNotEmpty())
            for (item in category.achievements) {
                assertTrue("an achievement says what it is: ${item.key}", item.name.isNotEmpty())
                assertTrue("its rarity is a word of the server: $item", item.rarity.isNotEmpty())
                if (!item.earned) assertTrue("nothing is awarded on a day it was not earned: $item", item.awardedAt.isEmpty())
                val progress = item.progress
                val threshold = item.threshold
                if (progress != null && threshold != null) assertTrue("a count is not past its own end: $item", progress <= threshold)
            }
        }
    }

    @Test
    fun theReadingIsTheServersOwnNumbersAndCalendar() = runBlocking<Unit> {
        val rawSummary = server.jwt("GET", "/user-statistics/summary").json()
        val plain = server.bookByTitle("Contract Plain")
        fun totalSeconds() = server.jwt("GET", "/books/${plain.bookId}/sessions").json().getJSONObject("stats").optInt("totalSeconds")
        val before = totalSeconds()
        // A short read session of its own, so the calendar has non-zero reading to compare.
        val endedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val startedAt = endedAt.minusSeconds(30)
        val recorded = server.jwt(
            "POST", "/books/files/${plain.fileId}/sessions",
            JSONObject().put("sessionId", "perigee-profile-${UUID.randomUUID()}")
                .put("startedAt", startedAt.toString()).put("endedAt", endedAt.toString())
                .put("durationSeconds", 30).put("sessionType", "read"),
        )
        assertEquals("the read session is taken: ${recorded.body}", 204, recorded.code)
        assertEquals("the server recorded the session", before + 30, totalSeconds())

        val reading = area.reading()

        val summary = reading.summary
        assertNotNull("the summary is on every version the app is made for", summary)
        assertEquals(rawSummary.getInt("trackedBooks"), summary?.tracked)
        assertEquals(rawSummary.getInt("completedBooks"), summary?.completed)
        assertEquals(rawSummary.getInt("inProgressBooks"), summary?.inProgress)
        assertEquals(rawSummary.getDouble("meanProgressPercent"), summary?.meanProgressPercent ?: 0.0, 0.01)

        assertTrue("the calendar is there: $reading", reading.daysKnown)
        assertTrue(
            "every day is the server's own: $reading",
            reading.days.all { runCatching { LocalDate.parse(it.day) }.isSuccess && it.seconds >= 0 },
        )

        val calendar = server.jwt("GET", "/user-statistics/reading-calendar?period=${OrbitArea.CALENDAR_PERIOD}")
        when (calendar.code) {
            200 -> {
                val raw = calendar.json()
                val period = raw.getJSONObject("period")
                assertEquals(OrbitArea.CALENDAR_PERIOD, period.getString("key"))
                val endDay = period.getString("endDay")
                assertTrue("endDay is a date: $endDay", runCatching { LocalDate.parse(endDay) }.isSuccess)
                assertEquals("the rolling period ends today", LocalDate.now(ZoneOffset.UTC).toString(), endDay)
                val end = LocalDate.parse(endDay)
                val window = (0 until OrbitArea.HEATMAP_DAYS).map {
                    end.minusDays((OrbitArea.HEATMAP_DAYS - 1 - it).toLong()).toString()
                }
                assertEquals("the calendar covers 182 consecutive days ending at endDay", window, reading.days.map { it.day })
                assertEquals("no day is repeated", OrbitArea.HEATMAP_DAYS, reading.days.map { it.day }.toSet().size)
                val direct = HashMap<String, Long>()
                val rawDays = raw.getJSONArray("days")
                for (i in 0 until rawDays.length()) {
                    val day = rawDays.getJSONObject(i)
                    direct[day.getString("day")] = day.getLong("readingSeconds")
                }
                for (day in reading.days) {
                    assertEquals("the reading of ${day.day}", direct[day.day] ?: 0L, day.seconds)
                }
            }
            404 -> {
                val older = server.jwt("GET", "/user-statistics/reading-heatmap?days=${OrbitArea.HEATMAP_DAYS}")
                assertEquals("the older calendar is answered: ${older.body}", 200, older.code)
                val rawDays = older.array()
                assertEquals(OrbitArea.HEATMAP_DAYS, rawDays.length())
                val direct = (0 until rawDays.length()).map { i ->
                    val day = rawDays.getJSONObject(i)
                    RemoteReadingDay(day.getString("day"), day.getLong("readingSeconds"))
                }
                assertEquals("the app shows every day the older server gives, as it gives it", direct, reading.days)
            }
            else -> throw AssertionError("reading-calendar answered ${calendar.code}: ${calendar.body}")
        }
        assertTrue("the recorded reading is in the calendar", reading.days.sumOf { it.seconds } > 0)

        // The goal and the streak are the dashboard's widgets; a server with none of them may leave either out,
        // but one it gives is the shape the app draws.
        reading.goal?.let { goal ->
            assertTrue("this year's goal is a number of books: $goal", (goal.books ?: 0) >= 0)
            assertTrue("of which some are read: $goal", goal.read >= 0)
        }
        reading.streak?.let { streak ->
            assertTrue("a streak of days: $streak", streak.current >= 0 && streak.longest >= streak.current)
            assertEquals("the last seven days are seven", 7, streak.lastSevenDays.size)
        }
    }

    private companion object {
        private var shared: ContractDevice? = null

        /** Signed in once for the whole class: the server takes five sign-ins a minute. */
        @Synchronized
        fun reader(context: Context): ContractDevice = shared ?: ContractDevice(context).also { device ->
            runBlocking { device.signIn() }
            shared = device
        }
    }
}
