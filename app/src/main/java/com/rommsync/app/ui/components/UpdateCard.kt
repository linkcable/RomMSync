package com.rommsync.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rommsync.app.sync.formatBytes
import com.rommsync.app.update.AppRelease
import com.rommsync.app.update.UpdateState

/** Home banner for a new version. Shows nothing unless there's one the user hasn't put off. */
@Composable
fun UpdateBanner(state: UpdateState, dismissed: String?, onUpdate: (AppRelease) -> Unit, onDismiss: (AppRelease) -> Unit, modifier: Modifier = Modifier) {
    val release = when (state) {
        is UpdateState.Available -> state.release.takeIf { it.version != dismissed }
        is UpdateState.Downloading -> state.release
        is UpdateState.Installing -> state.release
        is UpdateState.Failed -> state.release
        else -> null
    } ?: return
    Card(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("RomMSync ${release.version} is available", style = MaterialTheme.typography.titleSmall)
            UpdateProgress(state)
            if (state is UpdateState.Available || state is UpdateState.Failed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onUpdate(release) }) { Text("Update (${release.size.formatBytes()})") }
                if (state is UpdateState.Available) TextButton(onClick = { onDismiss(release) }) { Text("Later") }
            }
        }
    }
}

/** What the updater is doing, in one or two lines. */
@Composable
fun UpdateProgress(state: UpdateState, notesLines: Int = 2) {
    val small = MaterialTheme.typography.bodySmall
    when (state) {
        is UpdateState.Available -> Text(state.release.notes, style = small, maxLines = notesLines, overflow = TextOverflow.Ellipsis)
        is UpdateState.Downloading -> {
            Text("Downloading… ${(state.progress * 100).toInt()}%", style = small)
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
        }
        is UpdateState.Installing -> Text("Confirm the update when Android asks. Transfers continue after you reopen the app.", style = small)
        is UpdateState.Failed -> Text(state.message, style = small, color = MaterialTheme.colorScheme.error)
        UpdateState.Checking -> Text("Checking…", style = small)
        UpdateState.UpToDate -> Text("You have the newest version.", style = small)
        UpdateState.Idle -> Unit
    }
}
