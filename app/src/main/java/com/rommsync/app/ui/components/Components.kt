package com.rommsync.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rommsync.app.sync.TransferDirection
import com.rommsync.app.sync.TransferItem
import com.rommsync.app.sync.TransferState
import com.rommsync.app.sync.formatBytes
import com.rommsync.app.ui.theme.StatusError
import com.rommsync.app.ui.theme.StatusMissing
import com.rommsync.app.ui.theme.StatusSynced
import com.rommsync.app.ui.theme.StatusUnmatched
import com.rommsync.app.ui.theme.StatusUploading

/** Library status → colour/icon/label. */
enum class MirrorStatus(val label: String, val color: Color, val icon: ImageVector) {
    SYNCED("Synced", StatusSynced, Icons.Rounded.CheckCircle),
    MISSING_LOCALLY("Not Downloaded", StatusMissing, Icons.Rounded.CloudDownload),
    DOWNLOADING("Downloading", StatusMissing, Icons.Rounded.Downloading),
    UPLOADING("Uploading", StatusUploading, Icons.Rounded.CloudUpload),
    UNMATCHED("Unmatched", StatusUnmatched, Icons.Rounded.HelpOutline),
    SERVER_MISSING("Missing on Server", StatusError, Icons.Rounded.CloudOff);

    companion object {
        fun of(raw: String) = entries.firstOrNull { it.name == raw } ?: UNMATCHED
    }
}

@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier, pulsing: Boolean = false) {
    val alpha = if (pulsing) {
        val t = rememberInfiniteTransition(label = "pill")
        t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pillAlpha").value
    } else 1f
    Row(
        modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color.copy(alpha = alpha)))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
fun StatusBadge(status: MirrorStatus, modifier: Modifier = Modifier) {
    Surface(modifier, shape = CircleShape, color = Color.Black.copy(alpha = 0.65f)) {
        Icon(status.icon, contentDescription = status.label, tint = status.color, modifier = Modifier.padding(4.dp).size(18.dp))
    }
}

@Composable
fun PlatformBadge(slug: String, modifier: Modifier = Modifier) {
    Text(
        slug.uppercase(),
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/**
 * The big circular "Sync Now" control. While syncing, a sweeping arc rotates around it; the
 * button stays focusable/clickable (a second press is ignored by unique work).
 */
@Composable
fun SyncNowButton(running: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 148.dp, phase: String? = null) {
    val focus = rememberFocusSource()
    val transition = rememberInfiniteTransition(label = "ring")
    val rotation by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "rot")
    val sweep by transition.animateFloat(40f, 280f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "sweep")
    val primary = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(size)
                .dpadFocusRing(focus, CircleShape, 1.06f)
                .clip(CircleShape)
                .clickable(interactionSource = focus, indication = androidx.compose.material3.ripple(), onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                val stroke = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round)
                drawArc(track, 0f, 360f, false, style = stroke)
                if (running) drawArc(primary, rotation, sweep, false, style = stroke)
                else drawArc(primary, -90f, 360f, false, style = stroke)
            }
            Box(
                Modifier.size(size - 34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Sync, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(34.dp))
                    Text(
                        if (running) "Syncing" else "Sync ROMs",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
        if (running && phase != null) {
            Spacer(Modifier.height(8.dp))
            Text(phase, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Runs save sync on demand (saves are kept separate from ROM syncs). */
@Composable
fun SyncSavesButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    androidx.compose.material3.FilledTonalButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Icon(androidx.compose.material.icons.Icons.Rounded.Save, null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Sync Saves")
    }
}

/** Cancels the running sync and all queued transfers. Partial downloads resume next time. */
@Composable
fun StopSyncButton(onStop: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.material3.OutlinedButton(
        onClick = onStop,
        modifier = modifier,
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
    ) {
        Icon(androidx.compose.material.icons.Icons.Rounded.Stop, null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Stop syncing")
    }
}

/** Shown when a sync pass would transfer a lot; nothing moves until the user approves. */
@Composable
fun BulkApprovalCard(downloads: Int, uploads: Int, bytes: Long, onApprove: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.material3.Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = StatusUploading.copy(alpha = 0.14f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Large sync waiting for your OK", style = MaterialTheme.typography.titleSmall)
            val parts = listOfNotNull(
                downloads.takeIf { it > 0 }?.let { "$it to download" },
                uploads.takeIf { it > 0 }?.let { "$it to upload" },
            ).joinToString(" and ")
            Text("$parts (${bytes.formatBytes()}). Check the Library first if that looks wrong; nothing transfers until you approve.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Button(onClick = onApprove) { Text("Sync all") }
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Not now") }
            }
        }
    }
}

/** One row of the live transfer queue. */
@Composable
fun TransferRow(item: TransferItem, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val color = when (item.state) {
        TransferState.FAILED -> StatusError
        TransferState.PAUSED -> MaterialTheme.colorScheme.outline
        else -> if (item.direction == TransferDirection.DOWNLOAD) StatusMissing else StatusUploading
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = if (compact) 8.dp else 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (item.direction == TransferDirection.DOWNLOAD) Icons.Rounded.CloudDownload else Icons.Rounded.CloudUpload,
                    null, tint = color, modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val detail = when (item.state) {
                        TransferState.RUNNING ->
                            if (item.direction == TransferDirection.UPLOAD && item.totalBytes > 0 && item.bytesDone >= item.totalBytes)
                                "Uploaded • waiting for RomM to index it"
                            else "${item.bytesDone.formatBytes()} / ${item.totalBytes.formatBytes()}" +
                                if (item.bytesPerSecond > 0) " • ${item.bytesPerSecond.formatBytes()}/s" else ""
                        TransferState.QUEUED -> if (item.error != null) "Waiting to try again • ${item.error}" else "Queued • ${item.totalBytes.formatBytes()}"
                        TransferState.PAUSED -> "Paused • ${item.bytesDone.formatBytes()} kept"
                        TransferState.FAILED -> item.error ?: "Failed"
                    }
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (item.state == TransferState.PAUSED || item.state == TransferState.FAILED || (item.state == TransferState.QUEUED && item.error != null)) {
                    IconButton(onClick = onResume) { Icon(Icons.Rounded.PlayArrow, "Resume") }
                } else {
                    IconButton(onClick = onPause) { Icon(Icons.Rounded.Pause, "Pause") }
                }
                IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel") }
            }
            if (item.state == TransferState.RUNNING || item.state == TransferState.PAUSED) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { item.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = color,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    drawStopIndicator = {},
                )
            }
        }
    }
}

@Composable
fun ClearFailedButton(onClick: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick) { Text("Clear failed") }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, action: @Composable (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.outline)
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}

fun relativeTime(ts: Long?): String {
    if (ts == null) return "Never"
    val diff = System.currentTimeMillis() - ts
    return when {
        diff < 60_000 -> "Just now"
        diff < 3_600_000 -> "${diff / 60_000} min ago"
        diff < 86_400_000 -> "${diff / 3_600_000} h ago"
        else -> "${diff / 86_400_000} d ago"
    }
}
