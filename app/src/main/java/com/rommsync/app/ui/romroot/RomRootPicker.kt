package com.rommsync.app.ui.romroot

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rommsync.app.sync.storage.StorageResolver
import com.rommsync.app.ui.components.dpadFocusRing
import com.rommsync.app.ui.components.rememberFocusSource
import com.rommsync.app.ui.theme.StatusSynced

/**
 * Lets the user pick the ROMs folder (required before any ROM mirroring). Shows detected
 * libraries on internal storage and SD cards, plus a preview of how each RomM system maps to a
 * sub-folder, so a wrong choice is obvious before anything downloads.
 */
@Composable
fun RomRootPicker(vm: RomRootViewModel, modifier: Modifier = Modifier) {
    val s by vm.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(StorageResolver::treeUriToPath)?.let(vm::select)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (s.scanning) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                Text("Looking for ROM folders on internal storage and SD cards…")
            }
        } else if (s.candidates.isEmpty()) {
            Text("No ROMs folder found automatically. Choose the folder that holds your system folders (gba, switch, ps2…).",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        s.candidates.forEach { c ->
            val focus = rememberFocusSource()
            val selected = s.selected == c.path
            Card(
                onClick = { vm.select(c.path) }, interactionSource = focus,
                modifier = Modifier.fillMaxWidth().dpadFocusRing(focus, RoundedCornerShape(16.dp), 1.01f),
                shape = RoundedCornerShape(16.dp),
                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (selected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null,
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.width(12.dp))
                    Icon(if (c.volumeLabel.startsWith("SD")) Icons.Rounded.SdCard else Icons.Rounded.Folder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.path, style = MaterialTheme.typography.titleSmall)
                        Text("${c.volumeLabel} • ${c.systemFolders} system folders • ${c.entries} items",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        s.selected?.takeIf { sel -> s.candidates.none { it.path == sel } }?.let { custom ->
            Text("Selected: $custom", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        }
        FilledTonalButton(onClick = { picker.launch(null) }) {
            Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("Choose a different folder…")
        }

        if (s.selected != null && s.matches.isNotEmpty()) {
            Text("How your RomM systems map to this folder", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            s.matches.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (m.exists) Icons.Rounded.CheckCircle else Icons.Rounded.CreateNewFolder, null,
                        tint = if (m.exists) StatusSynced else MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(m.platform.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(
                        if (m.exists) "${m.folder}/  (${m.entries} items)" else "${m.folder}/  (new, created if needed)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (m.exists) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text("Systems marked new have no folder here yet; their games will download into it. You can point any system at a different folder later in Settings → ROM folders.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
