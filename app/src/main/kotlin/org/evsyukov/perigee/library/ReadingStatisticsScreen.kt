package org.evsyukov.perigee.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Library
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadingStatisticsScreen(
    onClose: () -> Unit,
    library: Library = Library.get(LocalContext.current),
) {
    BackHandler(onBack = onClose)
    val zone = remember { ZoneId.systemDefault() }
    val statisticsFlow = remember(library, zone) { observeReadingStatistics(library, zone) }
    val statistics by statisticsFlow.collectAsStateWithLifecycle(initialValue = null)
    val data = statistics
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.reading_statistics)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        if (data == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (data.books.isEmpty() && data.periods.all { it.pages == 0L && it.finished == 0 }) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.reading_statistics_empty), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.reading_statistics_limits), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.reading_statistics_removed), style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(data.periods) { period ->
                    val periodName = when (period.period) {
                        ReadingPeriod.Today -> R.string.reading_statistics_today
                        ReadingPeriod.ThisWeek -> R.string.reading_statistics_week
                        ReadingPeriod.ThisMonth -> R.string.reading_statistics_month
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(periodName), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.reading_statistics_summary, formatDuration(period.seconds), period.pages, period.finished))
                    }
                }
                item {
                    Text(stringResource(R.string.reading_statistics_streak, data.streak), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.reading_statistics_finished_note), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.reading_statistics_finished_history_note), style = MaterialTheme.typography.bodySmall)
                }
                item { HorizontalDivider() }
                if (data.books.isEmpty()) {
                    item { Text(stringResource(R.string.reading_statistics_empty_books)) }
                } else {
                    items(data.books, key = { it.id }) { book ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(book.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.reading_statistics_book_summary, formatDuration(book.seconds), book.pages, book.sessions))
                            Text(
                                stringResource(
                                    R.string.reading_statistics_last_read,
                                    book.lastRead.format(dateFormat),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                item {
                    Text(stringResource(R.string.reading_statistics_limits), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.reading_statistics_removed), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun formatDuration(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val remainder = seconds % 60
    return when {
        hours > 0 -> stringResource(R.string.reading_duration_hours, hours, minutes)
        minutes > 0 -> stringResource(R.string.reading_duration_minutes, minutes, remainder)
        else -> stringResource(R.string.reading_duration_seconds, remainder)
    }
}
