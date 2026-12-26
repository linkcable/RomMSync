package com.rommsync.app.ui.library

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.VideogameAsset
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    LazyVerticalGrid(
        // Landscape handhelds (Thor top screen) are short: smaller tiles fit two rows of covers.
        columns = GridCells.Adaptive(minSize = if (landscape) 116.dp else 148.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Library", style = MaterialTheme.typography.headlineMedium)
                // Status chips
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                EmptyState(Icons.Rounded.SportsEsports, "No games here yet", "Run Sync Now to fetch your RomM library, or clear the filters.")
            }
        }
        items(s.items, key = { it.key }) { item -> GameCard(item) { vm.open(item) } }
    }

    detail?.let { d -> GameDetailSheet(d, vm, onDismiss = { vm.open(null) }) }
}

@Composable
private fun GameCard(item: LibraryItem, onClick: () -> Unit) {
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
            StatusBadge(item.status, Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
        Column(Modifier.padding(10.dp)) {
            Text(item.row.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.row.platformSlug.isNotBlank()) PlatformBadge(item.row.platformSlug)
                Spacer(Modifier.width(6.dp))
                Text(item.row.fileSize.formatBytes(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
