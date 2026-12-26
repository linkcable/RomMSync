package com.rommsync.app.ui.dualscreen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rommsync.app.data.repository.ServerState
import com.rommsync.app.sync.formatBytes
import com.rommsync.app.ui.components.EmptyState
import com.rommsync.app.ui.components.StatusPill
import com.rommsync.app.ui.components.SyncNowButton
import com.rommsync.app.ui.components.StopSyncButton
import com.rommsync.app.ui.components.SyncSavesButton
import com.rommsync.app.ui.components.BulkApprovalCard
import androidx.compose.foundation.layout.height
import com.rommsync.app.ui.components.TransferRow
import com.rommsync.app.ui.components.relativeTime
import com.rommsync.app.ui.dashboard.DashboardViewModel
import com.rommsync.app.ui.theme.StatusError
import com.rommsync.app.ui.theme.StatusSynced
import com.rommsync.app.ui.theme.StatusUploading

/**
 * Bottom-screen layout for the AYN Thor (≈3.9", near-square). Everything here is touch-first
 * because the Thor's lower panel is a touchscreen while the controller drives the top screen.
 *
 * Layout: status strip → conflict banner (only when needed) → Sync ring + stats → live queue.
 */
@Composable
fun CompanionPanel(onOpenConflicts: () -> Unit, vm: DashboardViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    // A Presentation has no Scaffold, so a Surface must supply the background *and* content colour.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("RomMSync", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            val (label, color) = when (s.server.state) {
                ServerState.ONLINE -> "Online" to StatusSynced
                ServerState.OFFLINE, ServerState.AUTH_FAILED -> "Offline" to StatusError
                else -> "Checking" to StatusUploading
            }
            StatusPill(label, color, pulsing = s.server.state == ServerState.CHECKING)
        }

        AnimatedVisibility(s.conflicts > 0) {
            Card(
                onClick = onOpenConflicts,
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${s.conflicts} save conflict${if (s.conflicts == 1) "" else "s"} — tap to review on the top screen",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }

        s.pendingBulk?.let { (dl, ul, bytes) -> BulkApprovalCard(dl, ul, bytes, onApprove = vm::approveBulk, onDismiss = vm::dismissBulk) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SyncNowButton(running = s.syncing, phase = s.phase, onClick = vm::syncNow, size = 132.dp)
                Spacer(Modifier.height(8.dp)); SyncSavesButton(vm::syncSaves)
                if (s.active) { Spacer(Modifier.height(6.dp)); StopSyncButton(vm::stopAll) }
            }
            Spacer(Modifier.width(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MiniStat("${s.stats.mirrored}/${s.stats.total}", "games mirrored")
                MiniStat(s.stats.mirroredBytes.formatBytes(), "on device")
                MiniStat(relativeTime(s.settings.lastSyncAt), "last sync")
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Transfers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (s.hasFailed) com.rommsync.app.ui.components.ClearFailedButton(vm::clearFailed)
        }
        if (s.transfers.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyState(Icons.Rounded.CloudDone, "Idle", "Queue is empty.")
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(s.transfers, key = { it.key }) { t ->
                    TransferRow(t, onPause = { vm.pause(t) }, onResume = { vm.resume(t) }, onCancel = { vm.cancel(t) }, compact = true)
                }
            }
        }
    }
    }
}

@Composable
private fun MiniStat(value: String, label: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
