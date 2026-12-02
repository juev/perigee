package org.evsyukov.perigee.reader

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.evsyukov.perigee.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FontsSheet(
    state: FontPickerState,
    selected: String,
    onChoose: (String) -> Unit,
    onFolder: (Uri?) -> Unit,
    onDownload: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) onFolder(folder)
    }
    val choices = state.choices
    val available = choices?.available.orEmpty()
    val effective = availableFont(selected, available)
    val names = (available + choices?.downloadable.orEmpty()).sorted()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(
            Modifier.heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.8f).testTag("fonts-sheet"),
        ) {
            item {
                Text(stringResource(R.string.setting_font), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { picker.launch(choices?.folder) }, enabled = !state.working) {
                    Text(stringResource(R.string.font_folder_choose))
                }
                choices?.folder?.let { folder ->
                    Text(fontFolderName(folder), Modifier.padding(horizontal = 24.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        TextButton(onClick = { onFolder(folder) }, enabled = !state.working) {
                            Text(stringResource(R.string.font_folder_refresh))
                        }
                        TextButton(onClick = { onFolder(null) }, enabled = !state.working) {
                            Text(stringResource(R.string.font_folder_clear))
                        }
                    }
                    if (!choices.folderReadable) {
                        Text(stringResource(R.string.font_folder_failed), Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
                state.error?.let {
                    Text(stringResource(it), Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.error)
                }
                if (state.working) Text(stringResource(R.string.font_working), Modifier.padding(horizontal = 24.dp))
                if (effective != selected) {
                    Text(stringResource(R.string.font_missing, selected, effective), Modifier.padding(horizontal = 24.dp))
                }
            }
            items(names, key = { it }) { name ->
                val ready = name in available
                ListItem(
                    headlineContent = { Text(name, fontWeight = if (ready && name == effective) FontWeight.Bold else FontWeight.Normal) },
                    modifier = if (ready) Modifier.selectable(
                        name == effective, enabled = !state.working, role = Role.RadioButton, onClick = { onChoose(name) },
                    ) else Modifier,
                    trailingContent = if (ready) null else ({
                        val downloadLabel = stringResource(R.string.font_download_family, name)
                        TextButton(
                            onClick = { onDownload(name) },
                            enabled = !state.working,
                            modifier = Modifier.semantics { contentDescription = downloadLabel },
                        ) {
                            Text(stringResource(R.string.font_download))
                        }
                    }),
                )
            }
        }
    }
}
