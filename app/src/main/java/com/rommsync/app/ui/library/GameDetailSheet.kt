package com.rommsync.app.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.sync.SwitchContent
import com.rommsync.app.sync.formatBytes
import com.rommsync.app.ui.components.PlatformBadge
import com.rommsync.app.ui.components.StatusPill

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameDetailSheet(d: DetailState, vm: LibraryViewModel, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var linkingProfile by remember { mutableStateOf<EmulatorProfileEntity?>(null) }
    val candidates by vm.candidates.collectAsStateWithLifecycle()
    val r = d.item.row

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlatformBadge(r.platformSlug)
                        Spacer(Modifier.width(8.dp))
                        Text(r.fileSize.formatBytes(), style = MaterialTheme.typography.bodySmall)
                    }
                }
                StatusPill(d.item.status.label, d.item.status.color)
            }

            InfoRow("Local path", r.localPath ?: "Not on this device")
            InfoRow("Server file", if (r.romId != null) r.fileName else "Not on server")
            InfoRow("MD5", r.md5Hash?.let { "${it.take(12)}…" } ?: "Not hashed yet", mono = true)
            r.lastError?.let { InfoRow("Last error", it) }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val download = d.item.selectable
                Button(onClick = { vm.forceResync(d.item); if (download) onDismiss() }) {
                    Icon(if (download) Icons.Rounded.CloudDownload else Icons.Rounded.Refresh, null)
                    Spacer(Modifier.width(6.dp)); Text(if (download) "Download" else "Force Re-sync")
                }
            }

            if (d.addOns.isNotEmpty()) AddOns(d, vm)

            HorizontalDivider()
            Text("Saves", style = MaterialTheme.typography.titleMedium)
            if (r.romId == null) {
                Text("Saves can be linked once this ROM exists on the server.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                if (d.saveLinks.isEmpty()) {
                    Text("No save mapped yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                d.saveLinks.forEach { link ->
                    val profile = d.profiles.firstOrNull { it.profileId == link.profileId }
                    ListItem(
                        headlineContent = { Text(profile?.displayName ?: link.profileId) },
                        supportingContent = {
                            Text("Slot ${link.slot} • ${link.saveName}" + (link.lastSyncedMd5?.let { " • ${it.take(8)}" } ?: " • not yet synced") +
                                if (link.manualLink) " • manual" else "")
                        },
                        trailingContent = {
                            if (link.manualLink) IconButton(onClick = { vm.unlinkSave(link) }) { Icon(Icons.Rounded.LinkOff, "Unlink") }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    )
                }

                Text("Link Save Manually", style = MaterialTheme.typography.titleSmall)
                if (d.profiles.isEmpty()) {
                    Text("No emulator profile for ${r.platformSlug.uppercase()}. Add one in the Emulators tab.", style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    d.profiles.forEach { p ->
                        AssistChip(
                            onClick = { linkingProfile = p; vm.loadCandidates(p) },
                            label = { Text(p.displayName) },
                            leadingIcon = { Icon(Icons.Rounded.SaveAlt, null) },
                        )
                    }
                }
                linkingProfile?.let { profile ->
                    Text("Pick the ${if (profile.saveType.name == "DIRECTORY") "folder" else "file"} from ${profile.displayName}:",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (candidates.isEmpty()) Text("Nothing found in ${profile.saveRootPath}", style = MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        items(candidates, key = { it.node.id }) { c ->
                            ListItem(
                                headlineContent = { Text(c.label) },
                                trailingContent = {
                                    FilledTonalButton(onClick = { vm.linkSave(d.item, profile, c); linkingProfile = null }) { Text("Link") }
                                },
                                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AddOns(d: DetailState, vm: LibraryViewModel) {
    val onDevice = d.item.row.localPath != null
    HorizontalDivider()
    Text("Updates and DLC", style = MaterialTheme.typography.titleMedium)
    if (onDevice && d.missingAddOns.isNotEmpty()) {
        Button(onClick = { vm.downloadAddOns(d) }, enabled = !d.addOnsDownloading) {
            Icon(Icons.Rounded.CloudDownload, null)
            Spacer(Modifier.width(6.dp))
            Text(if (d.addOnsDownloading) "Downloading…" else "Download missing (${d.missingAddOns.sumOf { it.sizeBytes }.formatBytes()})")
        }
    }
    // What's missing first, outdated updates last.
    d.addOns.sortedBy { if (it.superseded) 2 else if (it.localPath != null) 1 else 0 }.forEach { f ->
        val state = when {
            f.localPath != null -> "On this device"
            f.superseded -> "Not needed, there's a newer update"
            onDevice -> "Not downloaded"
            else -> "Comes with the game"
        }
        ListItem(
            headlineContent = { Text(f.fileName) },
            supportingContent = { Text("${SwitchContent.label(f.contentKind)} • ${f.sizeBytes.formatBytes()} • $state") },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, mono: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = if (mono) FontFamily.Monospace else null)
    }
}
