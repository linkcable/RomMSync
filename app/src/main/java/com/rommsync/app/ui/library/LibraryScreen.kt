package com.rommsync.app.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.VideogameAsset
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import com.rommsync.app.sync.formatBytes
import com.rommsync.app.ui.components.EmptyState
import com.rommsync.app.ui.components.MirrorStatus
import com.rommsync.app.ui.components.PlatformBadge
import com.rommsync.app.ui.components.StatusBadge
import com.rommsync.app.ui.components.dpadFocusRing
import com.rommsync.app.ui.components.rememberFocusSource

@Composable
fun LibraryScreen(contentPadding: PaddingValues, vm: LibraryViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val detail by vm.detail.collectAsStateWithLifecycle()

    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val selecting = s.selection != null
    BackHandler(enabled = selecting) { vm.stopSelecting() }
    Column(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        // Landscape handhelds (Thor top screen) are short: smaller tiles fit two rows of covers.
        columns = GridCells.Adaptive(minSize = if (landscape) 116.dp else 148.dp),
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = (if (selecting) 0.dp else contentPadding.calculateBottomPadding()) + 24.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (selecting) "Choose games" else "Library", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                    if (!selecting && (s.counts[MirrorStatus.MISSING_LOCALLY] ?: 0) > 0) {
                        FilledTonalButton(onClick = vm::startSelecting) {
                            Icon(Icons.Rounded.Checklist, null); Spacer(Modifier.width(6.dp)); Text("Select games")
                        }
                    }
                }
                // Status chips (while selecting, only downloadable games are shown)
                if (!selecting) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(MirrorStatus.entries.toList()) { st ->
                        FilterChip(
                            selected = s.statusFilter == st,
                            onClick = { vm.setStatus(st) },
                            label = { Text("${st.label} ${s.counts[st] ?: 0}") },
                            leadingIcon = { Icon(st.icon, null, tint = st.color, modifier = Modifier.padding(0.dp)) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = st.color.copy(alpha = 0.18f)),
                        )
                    }
                }
                // Platform chips
                if (s.platforms.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(s.platforms) { p ->
                            FilterChip(selected = s.platformFilter == p, onClick = { vm.setPlatform(p) }, label = { Text(p.uppercase()) })
                        }
                    }
                }
            }
        }
        if (s.items.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                if (selecting) EmptyState(Icons.Rounded.SportsEsports, "Nothing to download here", "Every game that matches this filter is on the device or already downloading.")
                else EmptyState(Icons.Rounded.SportsEsports, "No games here yet", "Run Sync Now to fetch your RomM library, or clear the filters.")
            }
        }
        items(s.items, key = { it.key }) { item ->
            GameCard(item, checked = s.selection?.let { item.row.romId in it }) { if (selecting) vm.toggle(item) else vm.open(item) }
        }
    }
    if (selecting) SelectionBar(s, vm, Modifier.padding(bottom = contentPadding.calculateBottomPadding()))
    }

    detail?.let { d -> GameDetailSheet(d, vm, onDismiss = { vm.open(null) }) }
}

@Composable
private fun SelectionBar(s: LibraryUiState, vm: LibraryViewModel, modifier: Modifier = Modifier) {
    val count = s.selection.orEmpty().size
    val fits = s.selectedBytes <= s.freeBytes
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("$count selected • ${s.selectedBytes.formatBytes()}", style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(
                    "${s.freeBytes.formatBytes()} free" + if (fits) "" else ": not enough space",
                    style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }
            TextButton(onClick = vm::stopSelecting) { Text("Cancel") }
            val all = s.selectable.isNotEmpty() && s.selection.orEmpty().containsAll(s.selectable)
            TextButton(onClick = vm::toggleAllShown, enabled = s.selectable.isNotEmpty()) { Text(if (all) "Clear" else "Select all") }
            Button(onClick = vm::downloadSelection, enabled = count > 0 && fits) { Text("Download") }
        }
    }
}

@Composable
private fun GameCard(item: LibraryItem, checked: Boolean?, onClick: () -> Unit) {
    val focus = rememberFocusSource()
    Card(
        onClick = onClick,
        interactionSource = focus,
        modifier = Modifier.dpadFocusRing(focus, RoundedCornerShape(18.dp), 1.05f),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Box {
            SubcomposeAsyncImage(
                model = item.coverUrl,
                contentDescription = item.row.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)),
                loading = { CoverPlaceholder() },
                error = { CoverPlaceholder() },
            )
            if (checked == null) StatusBadge(item.status, Modifier.align(Alignment.TopEnd).padding(8.dp))
            else Icon(
                if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, if (checked) "Selected" else "Not selected",
                tint = if (checked) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color.Black.copy(alpha = 0.65f), CircleShape).padding(4.dp),
            )
        }
        Column(Modifier.padding(10.dp)) {
            Text(item.row.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.row.platformSlug.isNotBlank()) PlatformBadge(item.row.platformSlug)
                Spacer(Modifier.width(6.dp))
                Text(item.row.fileSize.formatBytes(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (item.row.missingAddOns > 0) {
                Spacer(Modifier.height(4.dp))
                Text("+${item.row.missingAddOns} update/DLC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            }
        }
    }
}

@Composable
private fun CoverPlaceholder() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.VideogameAsset, null, tint = MaterialTheme.colorScheme.outline)
    }
}
