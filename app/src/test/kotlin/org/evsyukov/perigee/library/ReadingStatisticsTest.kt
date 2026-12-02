package org.evsyukov.perigee.library

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.evsyukov.perigee.data.PageRead
import org.evsyukov.perigee.data.ReadingActivityBook
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingStatisticsTest {
    private val zone = ZoneId.of("Europe/Berlin")

    @Test
    fun localDatesIncludeSentPagesAndTheMidnightAndSpringClockBoundaries() {
        val reads = listOf(
            page("a", "2026-03-01T10:00:00Z", 60, sent = true),
            page("a", "2026-03-27T22:59:50Z", 20),
            page("a", "2026-03-28T22:59:50Z", 30),
            page("a", "2026-03-29T00:59:50Z", 20),
            page("a", "2026-03-29T01:00:20Z", 50),
            page("b", "2026-03-29T01:45:00Z", 10),
            page("deleted", "2026-03-29T01:46:00Z", 120),
            PageRead(bookId = "a", page = 1, totalPages = 10, startedAt = Long.MAX_VALUE, seconds = 10),
        )
        val books = listOf(
            ReadingActivityBook("a", "A", Instant.parse("2026-03-29T01:30:00Z").toEpochMilli()),
            ReadingActivityBook("b", "B", Instant.parse("2026-03-28T08:00:00Z").toEpochMilli()),
        )
        val stats = calculateReadingStatistics(reads, books, LocalDate.parse("2026-03-29"), zone)

        assertEquals(
            listOf(
                PeriodReading(ReadingPeriod.Today, 80, 3, 1),
                PeriodReading(ReadingPeriod.ThisWeek, 130, 5, 2),
                PeriodReading(ReadingPeriod.ThisMonth, 190, 6, 2),
            ),
            stats.periods,
        )
        assertEquals(3, stats.streak)
        assertEquals(
            listOf(
                BookReading("b", "B", 10, 1, 1, LocalDate.parse("2026-03-29")),
                BookReading("a", "A", 180, 5, 4, LocalDate.parse("2026-03-29")),
            ),
            stats.books,
        )
        assertEquals(3, calculateReadingStatistics(reads, books, LocalDate.parse("2026-03-30"), zone).streak)
        assertEquals(0, calculateReadingStatistics(reads, books, LocalDate.parse("2026-03-31"), zone).streak)
    }

    @Test
    fun repeatedWallClockTimeAnHourApartIsTwoSessionsOnTheSameDay() {
        val reads = listOf(
            page("a", "2026-10-25T00:15:00Z", 5),
            page("a", "2026-10-25T01:15:00Z", 120),
        )
        val stats = calculateReadingStatistics(reads, listOf(ReadingActivityBook("a", "A", 0)), LocalDate.parse("2026-10-25"), zone)
        assertEquals(PeriodReading(ReadingPeriod.Today, 125, 2, 0), stats.periods.first())
        assertEquals(2, stats.books.single().sessions)
    }

    @Test
    fun aWeekCanBeginInThePreviousMonthAndYear() {
        val reads = listOf(page("a", "2025-12-31T20:00:00Z", 10), page("a", "2026-01-01T10:00:00Z", 20))
        val books = listOf(ReadingActivityBook("a", "A", Instant.parse("2025-12-31T21:00:00Z").toEpochMilli()))
        val stats = calculateReadingStatistics(reads, books, LocalDate.parse("2026-01-02"), zone)

        assertEquals(
            listOf(
                PeriodReading(ReadingPeriod.Today, 0, 0, 0),
                PeriodReading(ReadingPeriod.ThisWeek, 30, 2, 1),
                PeriodReading(ReadingPeriod.ThisMonth, 20, 1, 0),
            ),
            stats.periods,
        )
        assertEquals(2, stats.streak)
    }

    private fun page(id: String, start: String, seconds: Int, sent: Boolean = false) =
        PageRead(bookId = id, page = 1, totalPages = 10, startedAt = Instant.parse(start).epochSecond, seconds = seconds, sent = sent)
}
