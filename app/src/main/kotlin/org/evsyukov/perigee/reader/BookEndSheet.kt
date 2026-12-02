package org.evsyukov.perigee.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.Covers
import org.evsyukov.perigee.library.Cover

internal data class BookEnd(
    val bookId: String,
    val marked: Boolean,
    val next: Book? = null,
    val busy: Boolean = false,
    val openFailed: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookEndSheet(ending: BookEnd, onMark: () -> Unit, onRead: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val covers = remember(context) { Covers.get(context) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 16.dp).testTag("book-end"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.book_end), style = MaterialTheme.typography.titleLarge)
            if (ending.marked) {
                Text(stringResource(R.string.book_end_marked))
            } else {
                Button(onClick = onMark, enabled = !ending.busy) { Text(stringResource(R.string.book_end_mark_read)) }
            }
            ending.next?.let { next ->
                Text(stringResource(R.string.book_end_next), style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Cover(next, covers, Modifier.size(width = 48.dp, height = 72.dp))
                    Text(next.effectiveTitle, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                }
                Button(onClick = onRead, enabled = !ending.busy) { Text(stringResource(R.string.book_read)) }
                if (ending.openFailed) {
                    Text(stringResource(R.string.book_unavailable), color = MaterialTheme.colorScheme.error)
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.offer_stay))
            }
        }
    }
}
