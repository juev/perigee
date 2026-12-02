package org.evsyukov.perigee.library

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.PageRead
import org.evsyukov.perigee.data.ReadingActivityBook

internal enum class ReadingPeriod { Today, ThisWeek, ThisMonth }

internal data class PeriodReading(val period: ReadingPeriod, val seconds: Long, val pages: Long, val finished: Int)

internal data class BookReading(
    val id: String,
    val title: String,
    val seconds: Long,
    val pages: Long,
    val sessions: Int,
    val lastRead: LocalDate,
)

internal data class ReadingStatistics(val periods: List<PeriodReading>, val streak: Int, val books: List<BookReading>)

internal fun observeReadingStatistics(library: Library, zone: ZoneId): Flow<ReadingStatistics> = combine(
    library.readingActivity(0, Long.MAX_VALUE),
    library.readingActivityBooks(),
    readingDays(zone),
) { reads, books, today -> calculateReadingStatistics(reads, books, today, zone) }
    .flowOn(Dispatchers.Default)

private fun readingDays(zone: ZoneId): Flow<LocalDate> = flow {
    while (true) {
        val now = Instant.now()
        val date = now.atZone(zone).toLocalDate()
        emit(date)
        val midnight = date.plusDays(1).atStartOfDay(zone).toInstant()
        delay(Duration.between(now, midnight).toMillis().coerceAtLeast(1))
    }
}

/** Reads arrive in ascending start-time order from the library. One event is one measured view of a page. */
internal fun calculateReadingStatistics(
    reads: List<PageRead>,
    books: List<ReadingActivityBook>,
    today: LocalDate,
    zone: ZoneId,
): ReadingStatistics {
    val byId = books.associateBy { it.id }
    val periods = listOf(
        PeriodTotal(ReadingPeriod.Today, today),
        PeriodTotal(ReadingPeriod.ThisWeek, today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))),
        PeriodTotal(ReadingPeriod.ThisMonth, today.withDayOfMonth(1)),
    )
    val days = mutableSetOf<LocalDate>()
    val byBook = mutableMapOf<String, BookTotal>()
    val tomorrow = today.plusDays(1).atStartOfDay(zone).toEpochSecond()
    for (read in reads) {
        val book = byId[read.bookId] ?: continue
        if (read.startedAt !in 0 until tomorrow) continue
        val day = Instant.ofEpochSecond(read.startedAt).atZone(zone).toLocalDate()
        days.add(day)
        for (total in periods) {
            if (day >= total.start) {
                total.seconds += read.seconds
                total.pages++
            }
        }
        byBook.getOrPut(book.id) { BookTotal(book, day) }.record(read, day)
    }
    for (book in books) {
        if (book.finishedAt <= 0L) continue
        val day = Instant.ofEpochMilli(book.finishedAt).atZone(zone).toLocalDate()
        if (day > today) continue
        for (total in periods) if (day >= total.start) total.finished++
    }

    var streak = 0
    var cursor = if (today in days) today else today.minusDays(1)
    while (cursor in days) {
        streak++
        cursor = cursor.minusDays(1)
    }
    return ReadingStatistics(
        periods.map { PeriodReading(it.period, it.seconds, it.pages, it.finished) },
        streak,
        byBook.values.sortedWith(compareByDescending<BookTotal> { it.lastEnd }.thenBy { it.book.title })
            .map { BookReading(it.book.id, it.book.title, it.seconds, it.pages, it.sessions, it.lastRead) },
    )
}

private class PeriodTotal(val period: ReadingPeriod, val start: LocalDate) {
    var seconds = 0L
    var pages = 0L
    var finished = 0
}

private class BookTotal(val book: ReadingActivityBook, var lastRead: LocalDate) {
    var seconds = 0L
    var pages = 0L
    var sessions = 0
    var lastEnd = 0L

    fun record(read: PageRead, day: LocalDate) {
        if (sessions == 0 || read.startedAt - lastEnd >= SESSION_GAP_SECONDS) sessions++
        seconds += read.seconds
        pages++
        lastRead = day
        lastEnd = maxOf(lastEnd, read.startedAt + read.seconds)
    }
}

private const val SESSION_GAP_SECONDS = 30 * 60L
