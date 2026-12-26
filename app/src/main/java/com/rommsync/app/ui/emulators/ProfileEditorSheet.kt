package com.rommsync.app.ui.emulators

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.MatchStrategy
import com.rommsync.app.data.local.entity.SaveType

/** "+ Add / Edit Profile" modal with a built-in folder picker. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditorSheet(
    initial: EmulatorProfileEntity,
    platformSlugs: List<String>,
    resolveFolder: (Uri) -> String,
    onSave: (EmulatorProfileEntity) -> Unit,
    onDelete: (EmulatorProfileEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    var p by remember(initial.profileId) { mutableStateOf(initial) }
    var extensions by remember(initial.profileId) { mutableStateOf(initial.fileExtensions.joinToString(", ")) }
    val isNew = initial.displayName.isBlank()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) p = p.copy(saveRootPath = resolveFolder(uri))
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).imePadding().navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (isNew) "Add Profile" else "Edit ${initial.displayName}", style = MaterialTheme.typography.headlineSmall)
            p.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

            OutlinedTextField(p.displayName, { p = p.copy(displayName = it) }, label = { Text("Display name") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))

            PlatformField(p.platformSlug, platformSlugs) { p = p.copy(platformSlug = it) }

            OutlinedTextField(p.emulatorTag, { p = p.copy(emulatorTag = it.trim()) }, label = { Text("Emulator tag (shown in RomM)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())

            OutlinedTextField(
                p.saveRootPath, { p = p.copy(saveRootPath = it) },
                label = { Text("Save folder") }, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Use the picker for folders inside Android/data.") },
                trailingIcon = { IconButton(onClick = { picker.launch(null) }) { Icon(Icons.Rounded.FolderOpen, "Pick folder") } },
            )
            FilledTonalButton(onClick = { picker.launch(null) }) {
                Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("Choose folder…")
            }

            Text("Save type", style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SaveType.entries.forEachIndexed { i, t ->
                    SegmentedButton(
                        selected = p.saveType == t, onClick = { p = p.copy(saveType = t) },
                        shape = SegmentedButtonDefaults.itemShape(i, SaveType.entries.size),
                    ) { Text(if (t == SaveType.SINGLE_FILE) "File (.srm/.sav)" else "Folder (zipped)") }
                }
            }

            Text("Match saves to games by", style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                MatchStrategy.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = p.matchStrategy == m, onClick = { p = p.copy(matchStrategy = m) },
                        shape = SegmentedButtonDefaults.itemShape(i, MatchStrategy.entries.size),
                    ) { Text(when (m) { MatchStrategy.FILENAME_STEM -> "Filename"; MatchStrategy.TITLE_ID -> "Title ID"; MatchStrategy.MANUAL_LINK -> "Manual" }) }
                }
            }

            if (p.saveType == SaveType.SINGLE_FILE) {
                OutlinedTextField(extensions, { extensions = it }, label = { Text("Save extensions (comma separated, blank = any)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Folder depth: ${p.searchDepth}", style = MaterialTheme.typography.labelLarge)
                    Text("How many levels below the save folder the per-game saves live.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { p = p.copy(searchDepth = (p.searchDepth - 1).coerceAtLeast(1)) }) { Icon(Icons.Rounded.Remove, "Less deep") }
                IconButton(onClick = { p = p.copy(searchDepth = (p.searchDepth + 1).coerceAtMost(6)) }) { Icon(Icons.Rounded.Add, "Deeper") }
            }

            OutlinedTextField(p.slot, { p = p.copy(slot = it.trim().ifEmpty { "default" }) }, label = { Text("RomM save slot") },
                singleLine = true, modifier = Modifier.fillMaxWidth())

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sync this emulator", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(p.enabled, { p = p.copy(enabled = it) })
            }

            val valid = p.displayName.isNotBlank() && p.platformSlug.isNotBlank() && p.saveRootPath.isNotBlank()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!isNew) TextButton(onClick = { onDelete(initial) }) {
                    Icon(Icons.Rounded.Delete, null); Spacer(Modifier.width(4.dp)); Text("Delete")
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(enabled = valid, onClick = {
                    onSave(p.copy(
                        emulatorTag = p.emulatorTag.ifBlank { p.displayName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-') },
                        fileExtensions = extensions.split(',', ' ').map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() },
                    ))
                }) { Text("Save") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlatformField(value: String, options: List<String>, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val filtered = options.filter { it.contains(value, ignoreCase = true) }.take(12)
    ExposedDropdownMenuBox(expanded = expanded && filtered.isNotEmpty(), onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value, { onChange(it.trim().lowercase()); expanded = true },
            label = { Text("RomM platform slug") }, singleLine = true,
            supportingText = { Text("e.g. switch, 3ds, ps2, gba — must match your server") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable),
        )
        ExposedDropdownMenu(expanded = expanded && filtered.isNotEmpty(), onDismissRequest = { expanded = false }) {
            filtered.forEach { slug ->
                DropdownMenuItem(text = { Text(slug) }, onClick = { onChange(slug); expanded = false })
            }
        }
    }
}
