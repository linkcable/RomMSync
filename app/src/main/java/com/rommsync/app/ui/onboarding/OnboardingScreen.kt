package com.rommsync.app.ui.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rommsync.app.ui.theme.StatusError
import com.rommsync.app.ui.theme.StatusSynced

/** True on wide landscape screens (AYN Thor top screen): header and form sit side by side. */
private val LocalWide = compositionLocalOf { false }

@Composable
fun OnboardingScreen(onDone: () -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 720.dp && maxWidth > maxHeight
        CompositionLocalProvider(LocalWide provides wide) {
            Column(Modifier.widthIn(max = if (wide) 1100.dp else 640.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = if (wide) 12.dp else 24.dp)) {
                StepDots(s.step)
                Spacer(Modifier.height(if (wide) 12.dp else 20.dp))
                AnimatedContent(
                    targetState = s.step,
                    transitionSpec = { (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 } + fadeOut()) },
                    label = "step",
                ) { step ->
                    when (step) {
                        0 -> ServerStep(s, vm)
                        1 -> StorageStep(vm)
                        2 -> RomFolderStep(vm)
                        else -> FinishStep(s, vm, onDone)
                    }
                }
            }
        }
    }
}

/** Header beside the form when wide, above it when narrow. Only the form column scrolls. */
@Composable
private fun StepLayout(header: @Composable ColumnScope.() -> Unit, body: @Composable ColumnScope.() -> Unit) {
    if (LocalWide.current) {
        Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) {
            Column(Modifier.weight(0.42f).padding(top = 8.dp), content = header)
            Column(Modifier.weight(0.58f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
        }
    } else {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            header()
            body()
        }
    }
}

private fun isPrivateHost(url: String): Boolean {
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
    return host.endsWith(".ts.net") || host.endsWith(".local") || host == "localhost" ||
        host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("100.") ||
        Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
}

@Composable
private fun StepDots(step: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(4) { i ->
            Box(Modifier.size(width = if (i == step) 28.dp else 10.dp, height = 10.dp).clip(CircleShape)
                .background(if (i <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest))
        }
    }
}

@Composable
private fun Header(icon: ImageVector, title: String, body: String) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
    Spacer(Modifier.height(12.dp))
    Text(title, style = MaterialTheme.typography.headlineMedium)
    Spacer(Modifier.height(6.dp))
    Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun ServerStep(s: OnboardingState, vm: OnboardingViewModel) {
    StepLayout(header = {
        Header(Icons.Rounded.Dns, "Connect to RomM", "Use your server's address: LAN, reverse proxy or Tailscale (e.g. https://romm.tailnet.ts.net). Create a Client API Token in RomM under Profile → API tokens.")
    }) {
        OutlinedTextField(s.url, vm::setUrl, label = { Text("Server URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
        OutlinedTextField(s.token, vm::setToken, label = { Text("Client API Token") }, placeholder = { Text("rmm_…") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
        if (s.url.startsWith("http://") && !isPrivateHost(s.url)) {
            Text("Plain HTTP sends your token unencrypted. Prefer HTTPS or Tailscale outside your home network.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::testConnection, enabled = !s.testing && s.url.isNotBlank() && s.token.isNotBlank()) { Text("Test Connection") }
            Spacer(Modifier.width(12.dp))
            if (s.testing) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        s.result?.let { r ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (r.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (r.ok) StatusSynced else StatusError)
                        Spacer(Modifier.width(8.dp))
                        Text(r.message, style = MaterialTheme.typography.titleSmall)
                    }
                    r.username?.let { Text("Signed in as $it", style = MaterialTheme.typography.bodySmall) }
                    r.platformCount?.let { Text("$it platforms found", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { vm.goTo(1) }, enabled = s.result?.ok == true, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
    }
}

@Composable
private fun StorageStep(vm: OnboardingViewModel) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { tick++ } }
    val granted = remember(tick) { vm.hasAllFilesAccess() }
    StepLayout(header = {
        Header(
            Icons.Rounded.FolderShared, "Storage access",
            "RomMSync mirrors ROMs into your ROM folders and reads emulator save folders. Android only allows that with \"All files access\".",
        )
    }) {
        Bullet("Reads and writes only the ROM folders and save folders you configure.")
        Bullet("Never deletes ROMs. Saves are backed up before they're replaced.")
        Bullet("Emulators that keep saves in Android/data/ use a folder you pick yourself (SAF) instead.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null, tint = if (granted) StatusSynced else StatusError)
            Spacer(Modifier.width(8.dp))
            Text(if (granted) "All files access granted" else "Not granted yet", style = MaterialTheme.typography.titleSmall)
        }
        if (!granted) {
            Button(onClick = {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
            }, modifier = Modifier.fillMaxWidth()) { Text("Grant All Files Access") }
        }
        Button(onClick = { vm.goTo(2) }, modifier = Modifier.fillMaxWidth(), enabled = granted) { Text("Continue") }
        TextButton(onClick = { vm.goTo(2) }, modifier = Modifier.fillMaxWidth()) { Text("Skip: I'll only use SAF folders") }
    }
}

/**
 * Required: the ROMs folder. Without an explicit choice the app would have to guess, and a wrong
 * guess means re-downloading the whole library (the 0.0.1 bug).
 */
@Composable
private fun RomFolderStep(vm: OnboardingViewModel) {
    val romVm: com.rommsync.app.ui.romroot.RomRootViewModel = hiltViewModel()
    val rs by romVm.state.collectAsStateWithLifecycle()
    StepLayout(header = {
        Header(
            Icons.Rounded.FolderOpen, "Your ROMs folder",
            "Choose the folder that holds your system folders (gba, switch, ps2…). Games already there are matched to your RomM library instead of being downloaded again.",
        )
    }) {
        com.rommsync.app.ui.romroot.RomRootPicker(romVm)
        Button(onClick = { romVm.confirm(); vm.goTo(3) }, enabled = rs.selected != null, modifier = Modifier.fillMaxWidth()) {
            Text(if (rs.selected == null) "Choose a folder to continue" else "Use this folder")
        }
        TextButton(onClick = { romVm.skipRomMirroring(); vm.goTo(3) }, modifier = Modifier.fillMaxWidth()) {
            Text("Only sync saves (no ROM mirroring)")
        }
    }
}

@Composable
private fun FinishStep(s: OnboardingState, vm: OnboardingViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val notifOk = remember(tick) { ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    StepLayout(header = {
        Header(Icons.Rounded.NotificationsActive, "Almost done", "Allow notifications so save conflicts reach you, then start the first sync.")
    }) {
        if (!notifOk) {
            Button(onClick = { notif.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.fillMaxWidth()) { Text("Allow notifications") }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, null, tint = StatusSynced); Spacer(Modifier.width(8.dp)); Text("Notifications on")
            }
        }
        Text("Saves are synced separately: after your ROMs are in place, set up your emulators in the Emulators tab and tap Sync Saves.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { vm.finish(onlySelected = true); onDone() }, modifier = Modifier.fillMaxWidth()) { Text("Let me choose which games to download") }
        FilledTonalButton(onClick = { vm.finish(onlySelected = false); onDone() }, modifier = Modifier.fillMaxWidth()) { Text("Download my whole library") }
    }
}

@Composable
private fun Bullet(text: String) {
    Row {
        Text("•  ", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
