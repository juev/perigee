package org.evsyukov.perigee.reader

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Book

@Composable
internal fun QuoteExportActions(book: Book, prepare: suspend (String) -> QuoteExport?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bookmarks = stringResource(R.string.tab_bookmarks)
    val noChapter = stringResource(R.string.quote_export_no_chapter)
    var pendingBook by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by rememberSaveable(book.id) { mutableStateOf(false) }

    fun withExport(bookId: String, action: suspend (QuoteExport, String) -> Unit) {
        failed = false
        busy = true
        scope.launch {
            try {
                val export = prepare(bookId) ?: throw IOException("The book is no longer open")
                val markdown = withContext(Dispatchers.Default) { export.markdown(bookmarks, ZoneId.systemDefault(), noChapter) }
                action(export, markdown)
            } catch (_: IOException) {
                failed = true
            } catch (_: SecurityException) {
                failed = true
            } catch (_: ActivityNotFoundException) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MARKDOWN)) { uri ->
        val bookId = pendingBook
        pendingBook = null
        if (uri != null && bookId != null) {
            withExport(bookId) { _, markdown -> writeQuoteExport(context, uri, markdown) }
        }
    }
    FlowRow(Modifier.padding(horizontal = 12.dp)) {
        TextButton(
            enabled = !busy,
            onClick = {
                pendingBook = book.id
                picker.launch(quoteExportFileName(book.effectiveTitle))
            },
        ) { Text(stringResource(R.string.quote_export)) }
        TextButton(enabled = !busy, onClick = {
            withExport(book.id) { export, markdown ->
                val share = shareQuoteExport(context, export.fileName, markdown)
                context.startActivity(Intent.createChooser(share, null))
            }
        }) { Text(stringResource(R.string.action_share)) }
    }
    if (failed) {
        Text(
            stringResource(R.string.quote_export_failed),
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
        )
    }
}

internal suspend fun writeQuoteExport(context: Context, uri: Uri, markdown: String) = withContext(Dispatchers.IO) {
    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the chosen document")
    stream.writer(Charsets.UTF_8).use { it.write(markdown) }
}

internal suspend fun shareQuoteExport(context: Context, fileName: String, markdown: String): Intent = withContext(Dispatchers.IO) {
    val cache = File(context.cacheDir, "quote-exports").apply { mkdirs() }
    val olderThan = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
    for (old in cache.listFiles().orEmpty()) {
        if (old.lastModified() < olderThan) old.deleteRecursively()
    }
    val directory = Files.createTempDirectory(cache.toPath(), "share-").toFile()
    val file = directory.resolve(fileName)
    try {
        file.writeText(markdown, Charsets.UTF_8)
    } catch (e: IOException) {
        file.delete()
        directory.delete()
        throw e
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.quote-files", file)
    Intent(Intent.ACTION_SEND).apply {
        type = MARKDOWN
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private const val MARKDOWN = "text/markdown"
