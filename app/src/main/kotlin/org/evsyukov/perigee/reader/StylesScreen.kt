package org.evsyukov.perigee.reader

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.evsyukov.perigee.R

/**
 * The owner's CSS on the whole screen, applied after every style of the app's. Save hands the text
 * over and closes, so the page shows what it did; the arrow closes and keeps what was saved before.
 * Text with a brace, comment or string left open is not let through.
 *
 * [previous] is the overlay as it was before the last change: the menu puts it back in the field, to be
 * saved or edited again, so a stylesheet that made the book unreadable is one tap away from gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StylesScreen(css: String, previous: String? = null, onSave: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf(css) }
    var menu by remember { mutableStateOf(false) }
    var resetting by rememberSaveable { mutableStateOf(false) }
    var fileError by rememberSaveable { mutableStateOf(false) }
    var importedInvalid by rememberSaveable { mutableStateOf(false) }
    var exportUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var importUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val balanced = CssText.balanced(text)
    val save by rememberUpdatedState(onSave)
    val close by rememberUpdatedState(onClose)
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CSS_MIME_TYPE)) { uri ->
        exportUri = uri
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importUri = uri
    }
    LaunchedEffect(exportUri) {
        val uri = exportUri ?: return@LaunchedEffect
        fileError = false
        fileError = try {
            withContext(Dispatchers.IO) { writeCss(context.contentResolver, uri, css) }
            false
        } catch (_: IOException) {
            true
        } catch (_: SecurityException) {
            true
        }
        exportUri = null
    }
    LaunchedEffect(importUri) {
        val uri = importUri ?: return@LaunchedEffect
        fileError = false
        importedInvalid = false
        val imported = try {
            Result.success(withContext(Dispatchers.IO) { readCss(context.contentResolver, uri) })
        } catch (error: IOException) {
            Result.failure<String>(error)
        } catch (error: SecurityException) {
            Result.failure<String>(error)
        }
        val importedCss = imported.getOrNull()
        when {
            imported.isFailure -> fileError = true
            importedCss == null || !CssText.balanced(importedCss) -> {
                fileError = false
                importedInvalid = true
            }
            else -> {
                fileError = false
                importedInvalid = false
                save(importedCss)
                close()
            }
        }
        importUri = null
    }
    // A tap on the empty part of this screen must not reach the page behind it and turn the page; the
    // reader's tap handler does not look at which panel is open. A clickable with no look takes it.
    val scrim = remember { MutableInteractionSource() }
    // The reader hides the system bars: what is left to keep clear of is the camera cutout, and the keyboard.
    Scaffold(
        modifier = Modifier.fillMaxSize().clickable(interactionSource = scrim, indication = null) {},
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.styles_title)) },
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                navigationIcon = {
                    IconButton(onClick = onClose, Modifier.testTag("styles-cancel")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            onSave(text)
                            onClose()
                        },
                        enabled = balanced,
                        modifier = Modifier.testTag("styles-save"),
                    ) { Text(stringResource(R.string.action_save)) }
                    Box {
                        IconButton(onClick = { menu = true }, Modifier.testTag("styles-more")) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.action_more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.styles_import)) },
                                onClick = {
                                    menu = false
                                    importPicker.launch(arrayOf("text/*", "application/octet-stream"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.styles_export)) },
                                onClick = {
                                    menu = false
                                    exportPicker.launch("perigee-styles.css")
                                },
                            )
                            if (previous != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.styles_previous)) },
                                    onClick = {
                                        menu = false
                                        text = previous
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.styles_reset)) },
                                onClick = {
                                    menu = false
                                    resetting = true
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                stringResource(R.string.styles_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!balanced || importedInvalid) {
                Text(
                    stringResource(R.string.styles_unbalanced),
                    Modifier.padding(top = 4.dp).testTag("styles-error"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (fileError) {
                Text(
                    stringResource(R.string.styles_file_failed),
                    Modifier.padding(top = 4.dp).testTag("styles-file-error"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    importedInvalid = false
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .testTag("styles-text"),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                isError = !balanced,
                // CSS, not prose: no capitals and no corrections from the keyboard.
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            )
        }
    }
    if (resetting) {
        AlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text(stringResource(R.string.styles_reset)) },
            text = { Text(stringResource(R.string.styles_reset_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        resetting = false
                        onSave("")
                        onClose()
                    },
                ) { Text(stringResource(R.string.styles_reset_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { resetting = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

private const val CSS_MIME_TYPE = "text/css"
private const val MAX_IMPORTED_CSS_BYTES = 1024 * 1024

internal fun readCss(resolver: android.content.ContentResolver, uri: Uri): String {
    val stream = resolver.openInputStream(uri) ?: throw IOException("Unable to open CSS file")
    return stream.use { input ->
        val bytes = ByteArray(MAX_IMPORTED_CSS_BYTES + 1)
        var size = 0
        while (size < bytes.size) {
            val read = input.read(bytes, size, bytes.size - size)
            if (read < 0) return@use decodeCss(bytes.copyOf(size))
            size += read
        }
        throw IOException("CSS file exceeds the import limit")
    }
}

internal fun writeCss(resolver: android.content.ContentResolver, uri: Uri, css: String) {
    resolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(css) }
        ?: throw IOException("Unable to write CSS file")
}

internal fun decodeCss(bytes: ByteArray): String {
    val offset = if (bytes.startsWith(UTF8_BOM)) UTF8_BOM.size else 0
    return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
}

private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
