package com.rommsync.app.ui.activity

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.prefs.ScreenMode
import com.rommsync.app.data.prefs.ThemeMode
import com.rommsync.app.sync.storage.StorageResolver
import com.rommsync.app.ui.components.UpdateProgress
import com.rommsync.app.ui.theme.StatusError
import com.rommsync.app.ui.theme.StatusSynced
import com.rommsync.app.update.UpdateState

private val INTERVALS = listOf(0 to "Manual", 1 to "1 h", 3 to "3 h", 6 to "6 h", 12 to "12 h", 24 to "24 h")

@Composable
fun SettingsContent(vm: ActivityViewModel, padding: PaddingValues) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val folders by vm.platformFolders.collectAsStateWithLifecycle()
    val test by vm.testResult.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Re-read permission state whenever the user returns from system settings.
    var permTick by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { permTick++ } }
    val allFiles = remember(permTick) { vm.hasAllFilesAccess() }
    val notifOk = remember(permTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permTick++ }

    var pickingFor by remember { mutableStateOf<PlatformEntity?>(null) }
    var pickingRoot by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val path = uri?.let(StorageResolver::treeUriToPath)
        if (path != null) {
            if (pickingRoot) vm.update { it.copy(romRoot = path, romRootConfirmed = true) } else pickingFor?.let { vm.setPlatformDir(it, path) }
        }
        pickingFor = null; pickingRoot = false
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = padding.calculateBottomPadding() + 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SettingsCard("Server") {
                var url by rememberSaveable(s.serverUrl) { mutableStateOf(s.serverUrl) }
                var token by rememberSaveable(s.apiToken) { mutableStateOf(s.apiToken) }
                var show by rememberSaveable { mutableStateOf(false) }
                OutlinedTextField(url, { url = it }, label = { Text("RomM URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(
                    token, { token = it }, label = { Text("Client API Token (rmm_…)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show token") } },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = !testing && url.isNotBlank() && token.isNotBlank(), onClick = { vm.testServer(url, token) }) { Text("Test & Save") }
                    Spacer(Modifier.width(12.dp))
                    if (testing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    test?.let { Health(it.ok, it.message) }
                }
                s.deviceId?.let { Text("Registered device id: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        item {
            SettingsCard("Sync") {
                ToggleRow("Wi-Fi only", "Large ROM transfers wait for an unmetered network", s.wifiOnly) { v -> vm.update { it.copy(wifiOnly = v) } }
                ToggleRow("Mirror ROMs", "Keep this device's ROMs in step with the server", s.mirrorRomsEnabled) { v -> vm.update { it.copy(mirrorRomsEnabled = v) } }
                ToggleRow("Only download games I choose", "Pick them in the Library with Select games. Off: every sync downloads the whole library", s.downloadOnlySelected, vm::setDownloadOnlySelected)
                ToggleRow("Upload new local ROMs", "Push ROMs the server doesn't have (deduplicated by hash)", s.uploadNewRoms) { v -> vm.update { it.copy(uploadNewRoms = v) } }
                ToggleRow("Auto-sync saves after ROMs", "Off: saves only sync when you tap Sync Saves", s.autoSyncSaves) { v -> vm.update { it.copy(autoSyncSaves = v) } }
                Text("Simultaneous transfers", style = MaterialTheme.typography.labelLarge)
                Text("How many ROMs download or upload at once. The rest wait their turn, so each one gets more bandwidth.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items((1..5).toList()) { n ->
                        FilterChip(selected = s.maxConcurrentTransfers == n, onClick = { vm.update { it.copy(maxConcurrentTransfers = n) } }, label = { Text("$n") })
                    }
                }
                Text("Background sync interval", style = MaterialTheme.typography.labelLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(INTERVALS) { (h, label) ->
                        FilterChip(selected = s.syncIntervalHours == h, onClick = { vm.update { it.copy(syncIntervalHours = h) } }, label = { Text(label) })
                    }
                }
            }
        }
        item {
            SettingsCard("Display") {
                Text("Screens (AYN Thor & other dual-screen handhelds)", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ScreenMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(selected = s.screenMode == m, onClick = { vm.update { it.copy(screenMode = m) } },
                            shape = SegmentedButtonDefaults.itemShape(i, ScreenMode.entries.size)) {
                            Text(if (m == ScreenMode.DUAL) "Dual screen" else "Single screen")
                        }
                    }
                }
                Text(
                    "Dual: Sync Now, the transfer queue and conflict alerts move to the bottom screen while you browse on the top screen.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Theme", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(selected = s.themeMode == m, onClick = { vm.update { it.copy(themeMode = m) } },
                            shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size)) {
                            Text(when (m) { ThemeMode.DARK -> "OLED Dark"; ThemeMode.LIGHT -> "Light"; ThemeMode.SYSTEM -> "System" })
                        }
                    }
                }
                ToggleRow("Material You accents", "Use wallpaper colours (Android 12+)", s.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } }
            }
        }
        item {
            val update by vm.update.collectAsStateWithLifecycle()
            SettingsCard("App updates") {
                Text("Installed: RomMSync ${com.rommsync.app.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleSmall)
                val release = (update as? UpdateState.Available)?.release ?: (update as? UpdateState.Failed)?.release
                release?.let { Text("Available: ${it.version}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                UpdateProgress(update, notesLines = 40)
                val busy = update is UpdateState.Checking || update is UpdateState.Downloading || update is UpdateState.Installing
                if (release != null) Button(onClick = { vm.installUpdate(release) }) { Text("Update") }
                else FilledTonalButton(onClick = vm::checkForUpdate, enabled = !busy) { Text("Check now") }
                ToggleRow("Check for updates daily", "Asks GitHub for new versions. Nothing installs until you tap Update", s.checkForUpdates) { v -> vm.update { it.copy(checkForUpdates = v) } }
            }
        }
        item {
            SettingsCard("Storage & permissions") {
                PermissionRow("All Files Access", allFiles, "Needed to read ROM and save folders") {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
                PermissionRow("Notifications", notifOk, "Conflict alerts and transfer progress") {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        item {
            SettingsCard("ROM folders") {
                Text("Default: <ROM root>/<platform folder>, matching RomM's layout.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("ROM root", style = MaterialTheme.typography.titleSmall)
                        Text(s.romRoot, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FilledTonalButton(onClick = { pickingRoot = true; picker.launch(null) }) { Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("Change") }
                }
                folders.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.platform.name, style = MaterialTheme.typography.titleSmall)
                            Text(f.path + if (!f.exists) "  (will be created)" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { pickingFor = f.platform; picker.launch(null) }) { Icon(Icons.Rounded.FolderOpen, "Choose folder for ${f.platform.name}") }
                        Switch(f.platform.mirrorEnabled, { vm.setPlatformMirror(f.platform, it) })
                    }
                }
                if (folders.isEmpty()) Text("Connect to a server to list platforms.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

@Composable
private fun PermissionRow(title: String, granted: Boolean, why: String, onGrant: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (granted) StatusSynced else StatusError)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!granted) FilledTonalButton(onClick = onGrant) { Text("Grant") }
    }
}

@Composable
private fun Health(ok: Boolean, message: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (ok) StatusSynced else StatusError, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
