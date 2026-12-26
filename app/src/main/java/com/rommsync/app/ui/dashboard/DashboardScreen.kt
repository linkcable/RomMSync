package com.rommsync.app.ui.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rommsync.app.data.remote.BaseUrlInterceptor
import com.rommsync.app.data.repository.ServerState
import com.rommsync.app.sync.formatBytes
import com.rommsync.app.ui.components.EmptyState
import com.rommsync.app.ui.components.SectionHeader
import com.rommsync.app.ui.components.StatusPill
import com.rommsync.app.ui.components.SyncNowButton
import com.rommsync.app.ui.components.StopSyncButton
import com.rommsync.app.ui.components.SyncSavesButton
import com.rommsync.app.ui.components.BulkApprovalCard
import com.rommsync.app.ui.components.ClearFailedButton
import com.rommsync.app.ui.components.TransferRow
import com.rommsync.app.ui.components.UpdateBanner
import com.rommsync.app.ui.components.dpadFocusRing
import com.rommsync.app.ui.components.relativeTime
import com.rommsync.app.ui.components.rememberFocusSource
import com.rommsync.app.ui.theme.StatusError
import com.rommsync.app.ui.theme.StatusSynced
import com.rommsync.app.ui.theme.StatusUploading

/**
 * @param companionActive true when the AYN Thor bottom screen is showing the companion panel;
 *   the Sync button and queue then live down there and this screen shows the library summary.
 */
@Composable
fun DashboardScreen(
    contentPadding: PaddingValues,
    onOpenConflicts: () -> Unit,
    companionActive: Boolean,
    vm: DashboardViewModel = hiltViewModel(),
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    LazyColumn(
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            AnimatedVisibility(s.conflicts > 0, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                ConflictBanner(s.conflicts, onOpenConflicts)
            }
        }
        item { UpdateBanner(update, s.settings.dismissedUpdate, vm::installUpdate, vm::dismissUpdate) }
        s.pendingBulk?.let { (dl, ul, bytes) ->
            item { BulkApprovalCard(dl, ul, bytes, onApprove = vm::approveBulk, onDismiss = vm::dismissBulk) }
        }
        if (s.settings.mirrorRomsEnabled && !s.settings.romRootConfirmed) {
            item {
                Text("ROM mirroring is paused until you choose your ROMs folder.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.tertiary)
            }
        }
        item { HeroCard(s, onRetry = vm::refreshServer) }
        if (!companionActive && landscape) {
            // Single-screen landscape: ring on the left, live queue beside it, both above the fold.
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Column(Modifier.padding(end = 24.dp, top = 8.dp).width(180.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        SyncNowButton(running = s.syncing, phase = s.phase, onClick = vm::syncNow, size = 156.dp)
                        Spacer(Modifier.height(10.dp)); SyncSavesButton(vm::syncSaves)
                        if (s.active) { Spacer(Modifier.height(8.dp)); StopSyncButton(vm::stopAll) }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeader("Transfer queue") {
                                if (s.hasFailed) ClearFailedButton(vm::clearFailed)
                            if (s.transfers.isNotEmpty()) Text("${s.transfers.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        if (s.transfers.isEmpty()) {
                            Text("Nothing transferring. New ROMs on either side are queued here automatically.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        s.transfers.take(4).forEach { t ->
                            TransferRow(t, onPause = { vm.pause(t) }, onResume = { vm.resume(t) }, onCancel = { vm.cancel(t) }, compact = true)
                        }
                        if (s.transfers.size > 4) {
                            Text("+ ${s.transfers.size - 4} more queued", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        } else if (!companionActive) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    SyncNowButton(running = s.syncing, phase = s.phase, onClick = vm::syncNow)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SyncSavesButton(vm::syncSaves)
                        if (s.active) StopSyncButton(vm::stopAll)
                    }
                }
            }
            item {
                SectionHeader("Transfer queue") {
                                if (s.hasFailed) ClearFailedButton(vm::clearFailed)
                    if (s.transfers.isNotEmpty()) Text("${s.transfers.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (s.transfers.isEmpty()) {
                item { EmptyState(Icons.Rounded.CloudDone, "Nothing transferring", "New ROMs on either side are queued here automatically.") }
            } else {
                items(s.transfers, key = { it.key }) { t ->
                    TransferRow(t, onPause = { vm.pause(t) }, onResume = { vm.resume(t) }, onCancel = { vm.cancel(t) })
                }
            }
        } else {
            item {
                Text(
                    "Sync controls and the transfer queue are on the bottom screen.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (s.recent.isNotEmpty()) {
            item { SectionHeader("Recent activity") }
            items(s.recent, key = { "log${it.id}" }) { RecentRow(it) }
        }
    }
}

@Composable
private fun RecentRow(e: com.rommsync.app.data.local.entity.SyncLogEntity) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        val color = when (e.type) {
            com.rommsync.app.data.local.entity.SyncLogType.ERROR,
            com.rommsync.app.data.local.entity.SyncLogType.CONFLICT_DETECTED -> StatusError
            com.rommsync.app.data.local.entity.SyncLogType.ROM_UPLOAD -> StatusUploading
            else -> StatusSynced
        }
        androidx.compose.foundation.layout.Box(
            Modifier.padding(end = 12.dp).size(8.dp).clip(androidx.compose.foundation.shape.CircleShape)
                .background(color),
        )
        Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(0.35f))
        Text(e.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(0.65f))
        Text(relativeTime(e.timestamp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun ConflictBanner(count: Int, onClick: () -> Unit) {
    val focus = rememberFocusSource()
    Card(
        onClick = onClick,
        interactionSource = focus,
        modifier = Modifier.fillMaxWidth().dpadFocusRing(focus, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (count == 1) "1 save conflict needs review" else "$count save conflicts need review",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text("Nothing was overwritten. Choose which copy to keep.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f))
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

@Composable
private fun HeroCard(s: DashboardState, onRetry: () -> Unit) {
    val focus = rememberFocusSource()
    Card(
        onClick = onRetry,
        interactionSource = focus,
        modifier = Modifier.fillMaxWidth().dpadFocusRing(focus, RoundedCornerShape(24.dp), 1.01f),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("RomM Server", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        BaseUrlInterceptor.normalizeServerUrl(s.settings.serverUrl).removePrefix("https://").removePrefix("http://"),
                        style = MaterialTheme.typography.titleLarge, maxLines = 1,
                    )
                }
                val (label, color) = when (s.server.state) {
                    ServerState.ONLINE -> "Online${s.server.version?.let { " • v$it" } ?: ""}" to StatusSynced
                    ServerState.CHECKING, ServerState.UNKNOWN -> "Checking" to StatusUploading
                    ServerState.AUTH_FAILED -> "Token rejected" to StatusError
                    ServerState.OFFLINE -> "Offline" to StatusError
                }
                StatusPill(label, color, pulsing = s.server.state == ServerState.CHECKING)
            }
            s.server.message?.takeIf { s.server.state != ServerState.ONLINE }?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat("Mirrored", "${s.stats.mirrored}/${s.stats.total}", Modifier.weight(1f))
                Stat("Storage", s.stats.mirroredBytes.formatBytes(), Modifier.weight(1f))
                Stat("Last sync", relativeTime(s.settings.lastSyncAt), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
