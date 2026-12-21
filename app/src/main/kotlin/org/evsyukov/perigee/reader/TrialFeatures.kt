package org.evsyukov.perigee.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import org.evsyukov.perigee.R

/**
 * A link from a trial book may leave the app only as an ordinary http(s) address.
 * Other schemes, credentials in the address, malformed syntax and control characters are refused.
 */
internal fun safeExternalUrl(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty() || value.length > MAX_EXTERNAL_URL_LENGTH) return null
    if (value.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null
    val uri = try {
        URI(value)
    } catch (_: URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
    if (scheme != "http" && scheme != "https") return null
    if (uri.isOpaque || uri.host.isNullOrBlank()) return null
    if (uri.userInfo != null) return null
    if (uri.port !in -1..65535) return null
    return uri.toString()
}

internal fun openTrialExternalLink(context: Context, url: String) {
    val safe = safeExternalUrl(url) ?: return
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safe))
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // No app may be able to open the address; the book stays as it is then.
    runCatching { context.startActivity(intent) }.onFailure {
        android.widget.Toast.makeText(context, R.string.about_open_failed, android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** Confirmation before a book link leaves the sandboxed trial reader. */
@Composable
internal fun TrialExternalLinkDialog(url: String, onOpen: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.trial_open_link)) },
        text = { Text(url) },
        confirmButton = {
            TextButton(onClick = onOpen, modifier = Modifier.testTag("trial-external-open")) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("trial-external-cancel")) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** The existing selection actions, driven by the trial JS selection contract. */
@Composable
internal fun TrialSelectionBar(
    selection: TrialSelection,
    onQuote: (color: Int, note: String?) -> Unit,
    onClear: () -> Unit,
    onSpeak: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var noteOpen by remember { mutableStateOf(false) }
    val text = selection.text
    Surface(
        modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(12.dp)
            .swallowTrialTouches().testTag("trial-selection-bar"),
        shape = MaterialTheme.shapes.large,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val action = Modifier.size(38.dp)
            QUOTE_COLORS.forEachIndexed { index, color ->
                val label = stringResource(R.string.quote_color, index + 1)
                Box(
                    Modifier
                        .padding(3.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF000000 or color.toLong()))
                        .border(0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                        .clickable { onQuote(color, null) }
                        .semantics { contentDescription = label },
                )
            }
            IconButton(modifier = action, onClick = { noteOpen = true }) {
                Icon(Icons.Filled.Edit, stringResource(R.string.action_note))
            }
            IconButton(modifier = action, onClick = {
                copy(context, text)
                onClear()
            }) {
                val label = stringResource(R.string.action_copy)
                Text(
                    "⧉",
                    Modifier.semantics { contentDescription = label },
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            IconButton(modifier = action, onClick = { share(context, text) }) {
                Icon(Icons.Filled.Share, stringResource(R.string.action_share))
            }
            IconButton(modifier = action, onClick = { processText(context, text) }) {
                val label = stringResource(R.string.action_translate)
                Text(
                    "A文",
                    Modifier.semantics { contentDescription = label },
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            IconButton(modifier = action, onClick = { webSearch(context, text) }) {
                Icon(Icons.Filled.Search, stringResource(R.string.action_web_search))
            }
            TextButton(onClick = onSpeak) {
                Text(stringResource(R.string.speech_from_selection))
            }
        }
    }
    if (noteOpen) {
        NoteDialog(initial = "",
            onSave = { note ->
                onQuote(QUOTE_COLORS.first(), note.takeIf { it.isNotBlank() })
                noteOpen = false
            },
            onDismiss = { noteOpen = false },
        )
    }
}

private fun Modifier.swallowTrialTouches(): Modifier = pointerInput(Unit) { detectTapGestures { } }

private const val MAX_EXTERNAL_URL_LENGTH = 4096
