package org.evsyukov.perigee.library

import android.database.sqlite.SQLiteException
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.BookMetadataOverrides

@Composable
internal fun BookMetadataEditor(book: Book, onSave: suspend (BookMetadataOverrides) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var title by rememberSaveable(book.id) { mutableStateOf(book.titleOverride) }
    var authors by rememberSaveable(book.id) { mutableStateOf(book.authorOverride) }
    var series by rememberSaveable(book.id) { mutableStateOf(book.seriesOverride) }
    var number by rememberSaveable(book.id) { mutableStateOf(book.seriesNumberOverride) }
    var language by rememberSaveable(book.id) { mutableStateOf(book.languageOverride) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(stringResource(R.string.book_metadata_edit)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()).testTag("book-metadata"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.book_metadata_local))
                MetadataField(R.string.book_metadata_title, "title", book.title, title, { title = it }, saving)
                MetadataField(R.string.book_metadata_authors, "authors", book.author, authors, { authors = it }, saving, singleLine = false)
                MetadataField(R.string.book_metadata_series, "series", book.series, series, { series = it }, saving)
                MetadataField(R.string.book_metadata_number, "number", book.seriesNumber, number, { number = it }, saving)
                MetadataField(R.string.book_metadata_language, "language", book.language, language, { language = it }, saving)
                TextButton(
                    onClick = {
                        title = null
                        authors = null
                        series = null
                        number = null
                        language = null
                    },
                    enabled = !saving && (title != null || authors != null || series != null || number != null || language != null),
                ) { Text(stringResource(R.string.book_metadata_reset_all)) }
                if (failed) Text(stringResource(R.string.book_metadata_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && (title ?: book.title).isNotBlank(),
                onClick = {
                    saving = true
                    failed = false
                    val overrides = BookMetadataOverrides(
                        title?.trim(),
                        authors?.lineSequence()?.map(String::trim)?.filter(String::isNotEmpty)?.joinToString("\n"),
                        series?.trim(),
                        number?.trim(),
                        language?.trim(),
                    )
                    scope.launch {
                        try {
                            onSave(overrides)
                            onClose()
                        } catch (_: SQLiteException) {
                            failed = true
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onClose, enabled = !saving) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun MetadataField(
    @StringRes label: Int,
    tag: String,
    fromFile: String,
    correction: String?,
    onChange: (String?) -> Unit,
    saving: Boolean,
    singleLine: Boolean = true,
) {
    val name = stringResource(label)
    OutlinedTextField(
        value = correction ?: fromFile,
        onValueChange = { onChange(it) },
        label = { Text(name) },
        singleLine = singleLine,
        enabled = !saving,
        trailingIcon = if (correction != null) {
            {
                IconButton(onClick = { onChange(null) }, enabled = !saving) {
                    Icon(Icons.Filled.Refresh, stringResource(R.string.book_metadata_reset_field, name))
                }
            }
        } else null,
        modifier = Modifier.fillMaxWidth().testTag("metadata-$tag"),
    )
}
