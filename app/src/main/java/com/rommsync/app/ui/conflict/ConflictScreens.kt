package com.rommsync.app.ui.conflict

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rommsync.app.data.local.entity.ConflictResolution
import com.rommsync.app.sync.formatBytes
import com.rommsync.app.ui.components.EmptyState
import com.rommsync.app.ui.components.PlatformBadge
import com.rommsync.app.ui.components.dpadFocusRing
import com.rommsync.app.ui.components.rememberFocusSource
import com.rommsync.app.ui.theme.StatusMissing
import com.rommsync.app.ui.theme.StatusSynced
import com.rommsync.app.ui.theme.StatusUnmatched
import com.rommsync.app.ui.theme.StatusUploading
import java.text.DateFormat
import java.time.OffsetDateTime
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConflictListScreen(onOpen: (Long) -> Unit, onBack: () -> Unit, vm: ConflictListViewModel = hiltViewModel()) {
    val list by vm.conflicts.collectAsStateWithLifecycle()
    // A single conflict skips the list and goes straight to review.
    LaunchedEffect(list.size) { if (list.size == 1) onOpen(list.first().id) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Save conflicts") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        LazyColumn(contentPadding = PaddingValues(20.dp, pad.calculateTopPadding() + 8.dp, 20.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (list.isEmpty()) item { EmptyState(Icons.Rounded.TaskAlt, "All clear", "No saves need review.") }
            items(list, key = { it.id }) { c ->
                val focus = rememberFocusSource()
                Card(
                    onClick = { onOpen(c.id) }, interactionSource = focus,
                    modifier = Modifier.fillMaxWidth().dpadFocusRing(focus, RoundedCornerShape(18.dp), 1.01f),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c.gameTitle, style = MaterialTheme.typography.titleMedium)
                            Text("${c.saveName} • slot ${c.slot}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                }
            }
        }
    }
}

/**
 * Side-by-side Local vs. Server comparison with the three explicit choices. Every action asks for
 * confirmation and runs in WorkManager, so leaving the screen can't half-apply a choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConflictReviewScreen(onBack: () -> Unit, vm: ConflictReviewViewModel = hiltViewModel()) {
    val c by vm.conflict.collectAsStateWithLifecycle()
    val emulator by vm.emulatorName.collectAsStateWithLifecycle()
    val state by vm.resolveState.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<ConflictResolution?>(null) }

    LaunchedEffect(state) { if (state is ResolveState.Done) onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Save Conflict Needs Review") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        val conflict = c
        if (conflict == null) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                if (state is ResolveState.Working) CircularProgressIndicator()
                else EmptyState(Icons.Rounded.TaskAlt, "Resolved", "This conflict is no longer pending.")
            }
            return@Scaffold
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
        // Wide landscape (AYN Thor): compact 2×2 facts and the three choices side by side, so the
        // whole decision fits on one screen without scrolling.
        val wide = maxWidth >= 700.dp && maxWidth > maxHeight
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (wide) 10.dp else 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.SportsEsports, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(conflict.gameTitle, style = MaterialTheme.typography.headlineSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlatformBadge(conflict.platformSlug)
                        Spacer(Modifier.width(8.dp))
                        Text("${emulator ?: conflict.profileId} • ${conflict.saveName} • slot ${conflict.slot}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Shield, null, tint = StatusSynced, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Both copies changed since the last sync. Neither has been overwritten.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // ---- Side-by-side comparison -----------------------------------------------------
            val localNewer = serverMillis(conflict.serverModified)?.let { conflict.localModified > it }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SideCard(
                    title = "This device", icon = Icons.Rounded.SportsEsports, accent = StatusMissing,
                    newer = localNewer == true,
                    rows = listOf(
                        "Modified" to formatMillis(conflict.localModified),
                        "Size" to conflict.localSize.formatBytes(),
                        "Source" to vm.deviceName,
                        "MD5" to conflict.localMd5.take(10),
                    ),
                    modifier = Modifier.weight(1f).fillMaxHeight(), compact = wide,
                )
                SideCard(
                    title = "RomM server", icon = Icons.Rounded.Cloud, accent = StatusUnmatched,
                    newer = localNewer == false,
                    rows = listOf(
                        "Modified" to (serverMillis(conflict.serverModified)?.let(::formatMillis) ?: conflict.serverModified ?: "Unknown"),
                        "Size" to conflict.serverSize.formatBytes(),
                        "Source" to (conflict.serverSource ?: "Another device"),
                        "MD5" to (conflict.serverMd5?.take(10) ?: "—"),
                    ),
                    modifier = Modifier.weight(1f).fillMaxHeight(), compact = wide,
                )
            }

            // ---- Actions ---------------------------------------------------------------------
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } } // D-pad users land on the actions
            val working = state is ResolveState.Working
            val actions: @Composable (Modifier) -> Unit = { m ->
                ActionCard(
                    "Keep Local", "Upload this device's save over the server copy.",
                    Icons.Rounded.CloudUpload, StatusMissing, enabled = !working,
                    modifier = m.focusRequester(first),
                ) { confirm = ConflictResolution.KEEP_LOCAL }
            }
            val keepServer: @Composable (Modifier) -> Unit = { m ->
                ActionCard(
                    "Keep Server", "Back up this save, then install the server copy.",
                    Icons.Rounded.CloudDownload, StatusUnmatched, enabled = !working, modifier = m,
                ) { confirm = ConflictResolution.KEEP_SERVER }
            }
            val keepBoth: @Composable (Modifier) -> Unit = { m ->
                ActionCard(
                    "Keep Both", "Keep this save as a backup, then install the server copy.",
                    Icons.AutoMirrored.Rounded.CallSplit, StatusUploading, enabled = !working, modifier = m,
                ) { confirm = ConflictResolution.KEEP_BOTH }
            }
            if (wide) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    actions(Modifier.weight(1f).fillMaxHeight())
                    keepServer(Modifier.weight(1f).fillMaxHeight())
                    keepBoth(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                actions(Modifier)
                keepServer(Modifier)
                keepBoth(Modifier)
            }

            when (val st = state) {
                ResolveState.Working -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text("Applying…")
                }
                is ResolveState.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                else -> Unit
            }
            Spacer(Modifier.height(24.dp))
        }
        }
    }

    confirm?.let { choice ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(when (choice) { ConflictResolution.KEEP_LOCAL -> "Overwrite the server save?"; ConflictResolution.KEEP_SERVER -> "Replace this device's save?"; ConflictResolution.KEEP_BOTH -> "Keep both copies?" }) },
            text = {
                Text(when (choice) {
                    ConflictResolution.KEEP_LOCAL -> "The server copy will be replaced with this device's save. Other devices will get this version on their next sync."
                    ConflictResolution.KEEP_SERVER -> "This device's save will be backed up to RomMSync/Backups, then replaced with the server copy."
                    ConflictResolution.KEEP_BOTH -> "This device's save will be kept in RomMSync/Backups and uploaded to a backup slot. The server copy becomes the active save."
                })
            },
            confirmButton = { TextButton(onClick = { vm.resolve(choice); confirm = null }) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SideCard(title: String, icon: ImageVector, accent: Color, newer: Boolean, rows: List<Pair<String, String>>, modifier: Modifier, compact: Boolean = false) {
    Card(modifier, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(if (compact) 14.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = accent)
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (newer) Text("NEWER", style = MaterialTheme.typography.labelSmall, color = accent, fontWeight = FontWeight.Bold)
            }
            // Compact mode lays the four facts out as a 2×2 grid.
            rows.chunked(if (compact) 2 else 1).forEach { line ->
                Row {
                    line.forEach { (k, v) ->
                        Column(Modifier.weight(1f)) {
                            Text(k, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(v, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                fontFamily = if (k == "MD5") FontFamily.Monospace else null)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionCard(title: String, body: String, icon: ImageVector, accent: Color, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    // `modifier` may carry weight/fillMaxHeight from the wide Row layout.
    val focus = rememberFocusSource()
    Card(
        onClick = onClick, enabled = enabled, interactionSource = focus,
        modifier = modifier.fillMaxWidth().dpadFocusRing(focus, RoundedCornerShape(18.dp), 1.02f),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.12f)),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun formatMillis(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

private fun serverMillis(iso: String?): Long? = iso?.let {
    runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.LocalDateTime.parse(it).atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
}

