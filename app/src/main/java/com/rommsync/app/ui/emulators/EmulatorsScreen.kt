package com.rommsync.app.ui.emulators

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.SaveType
import com.rommsync.app.ui.components.EmptyState
import com.rommsync.app.ui.components.PlatformBadge
import com.rommsync.app.ui.components.StatusPill
import com.rommsync.app.ui.components.dpadFocusRing
import com.rommsync.app.ui.components.rememberFocusSource
import com.rommsync.app.ui.theme.StatusUnmatched
import com.rommsync.app.ui.theme.StatusMissing

@Composable
fun EmulatorsScreen(contentPadding: PaddingValues, vm: EmulatorsViewModel = hiltViewModel()) {
    val rows by vm.profiles.collectAsStateWithLifecycle()
    val slugs by vm.platformSlugs.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<EmulatorProfileEntity?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.clearMessage() } }

    Box(Modifier.fillMaxSize()) {
        // Two columns of cards on wide screens (Thor landscape), one on phones/portrait.
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 300.dp),
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp,
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Emulators", style = MaterialTheme.typography.headlineMedium)
                        Text("Save profiles. Point each at its folder, then switch it on.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                        clip?.getItemAt(0)?.text?.toString()?.let(vm::importJson)
                    }) { Icon(Icons.Rounded.ContentPaste, "Import profiles JSON from clipboard") }
                    IconButton(onClick = {
                        vm.exportJson { json ->
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("RomMSync profiles", json))
                        }
                    }) { Icon(Icons.Rounded.IosShare, "Copy profiles JSON") }
                }
            }
            if (rows.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(Icons.Rounded.SportsEsports, "No emulator profiles", "Add one to start syncing saves.") }
            items(rows, key = { it.profile.profileId }) { row ->
                ProfileCard(row, onToggle = { vm.toggle(row.profile, it) }, onEdit = { editing = row.profile })
            }
        }
        ExtendedFloatingActionButton(
            onClick = { editing = vm.newProfile() },
            icon = { Icon(Icons.Rounded.Add, null) },
            text = { Text("Add Profile") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 80.dp))
    }

    editing?.let { p ->
        ProfileEditorSheet(
            initial = p, platformSlugs = slugs,
            resolveFolder = vm::resolvePickedFolder,
            onSave = { vm.save(it); editing = null },
            onDelete = { vm.delete(it); editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ProfileCard(row: ProfileRow, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val p = row.profile
    val focus = rememberFocusSource()
    Card(
        onClick = onEdit,
        interactionSource = focus,
        modifier = Modifier.fillMaxWidth().fillMaxHeight().dpadFocusRing(focus, RoundedCornerShape(20.dp), 1.01f),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.displayName.ifBlank { "Untitled" }, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (p.platformSlug.isNotBlank()) PlatformBadge(p.platformSlug)
                        if (p.saveType == SaveType.DIRECTORY) StatusPill("Folder Zip", StatusUnmatched) else StatusPill("File", StatusMissing)
                        Text(p.matchStrategy.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Switch(checked = p.enabled, onCheckedChange = onToggle)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (p.saveType == SaveType.DIRECTORY) Icons.Rounded.FolderZip else if (p.saveRootPath.startsWith("content://")) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile,
                    null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp),
                )
                Text(displayPath(p.saveRootPath), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            row.problem?.let {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.width(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Shows SAF URIs as a readable path. */
fun displayPath(raw: String): String = if (raw.startsWith("content://")) {
    android.net.Uri.decode(raw.substringAfterLast("/tree/").substringBefore('#')).replace("primary:", "Internal storage/") + "  (SAF)"
} else raw.replace("/storage/emulated/0", "Internal storage")
