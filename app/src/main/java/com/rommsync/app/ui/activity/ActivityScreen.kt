package com.rommsync.app.ui.activity

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rommsync.app.data.local.entity.SyncLogEntity
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.ui.components.EmptyState
import com.rommsync.app.ui.components.dpadFocusRing
import com.rommsync.app.ui.components.rememberFocusSource
import com.rommsync.app.ui.theme.StatusError
import com.rommsync.app.ui.theme.StatusMissing
import com.rommsync.app.ui.theme.StatusSynced
import com.rommsync.app.ui.theme.StatusUnmatched
import com.rommsync.app.ui.theme.StatusUploading
import java.text.DateFormat
import java.util.Date

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(contentPadding: PaddingValues, vm: ActivityViewModel = hiltViewModel()) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Column(Modifier.padding(top = contentPadding.calculateTopPadding())) {
        PrimaryTabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Activity") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Settings") })
        }
        val bottom = PaddingValues(bottom = contentPadding.calculateBottomPadding())
        if (tab == 0) ActivityLog(vm, bottom) else SettingsContent(vm, bottom)
    }
}

@Composable
private fun ActivityLog(vm: ActivityViewModel, padding: PaddingValues) {
    val entries by vm.log.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    LazyColumn(
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = padding.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(LogFilter.entries.toList()) { f ->
                        FilterChip(selected = filter == f, onClick = { vm.filter.value = f }, label = { Text(f.label) })
                    }
                }
                TextButton(onClick = vm::clearLog) { Text("Clear") }
            }
        }
        if (entries.isEmpty()) item { EmptyState(Icons.Rounded.History, "No activity yet", "Uploads, downloads, conflicts and errors appear here.") }
        items(entries, key = { it.id }) { LogRow(it) }
    }
}

@Composable
private fun LogRow(e: SyncLogEntity) {
    var expanded by rememberSaveable(e.id) { mutableStateOf(false) }
    val (icon, color) = e.type.visual()
    val focus = rememberFocusSource()
    Card(
        onClick = { expanded = !expanded },
        interactionSource = focus,
        enabled = e.details != null,
        modifier = Modifier.fillMaxWidth().animateContentSize().dpadFocusRing(focus, RoundedCornerShape(16.dp), 1.01f),
        shape = RoundedCornerShape(16.dp),
        // Entries without details aren't expandable, but must not look greyed out.
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Row(Modifier.padding(14.dp)) {
            Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    Text(e.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.timestamp)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(e.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (expanded && e.details != null) {
                    Spacer(Modifier.size(6.dp))
                    Text(e.details, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

private fun SyncLogType.visual(): Pair<ImageVector, androidx.compose.ui.graphics.Color> = when (this) {
    SyncLogType.ROM_DOWNLOAD -> Icons.Rounded.CloudDownload to StatusMissing
    SyncLogType.ROM_UPLOAD -> Icons.Rounded.CloudUpload to StatusUploading
    SyncLogType.ROM_LINKED -> Icons.Rounded.Link to StatusSynced
    SyncLogType.SAVE_UPLOAD, SyncLogType.SAVE_DOWNLOAD -> Icons.Rounded.Save to StatusSynced
    SyncLogType.CONFLICT_DETECTED -> Icons.Rounded.MergeType to StatusError
    SyncLogType.CONFLICT_RESOLVED -> Icons.Rounded.CheckCircle to StatusUnmatched
    SyncLogType.ERROR -> Icons.Rounded.ErrorOutline to StatusError
    SyncLogType.INFO -> Icons.Rounded.Info to StatusMissing
}
