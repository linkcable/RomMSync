package com.rommsync.app.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rommsync.app.data.local.dao.EmulatorProfileDao
import com.rommsync.app.data.local.dao.LibraryRow
import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.dao.SyncStateDao
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.MatchStrategy
import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.SaveType
import com.rommsync.app.data.local.entity.SyncStateEntity
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.BaseUrlInterceptor
import com.rommsync.app.sync.TransferDirection
import com.rommsync.app.sync.TransferState
import com.rommsync.app.sync.storage.StorageNode
import com.rommsync.app.sync.storage.StorageResolver
import com.rommsync.app.sync.worker.SyncScheduler
import com.rommsync.app.ui.components.MirrorStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class LibraryItem(val row: LibraryRow, val status: MirrorStatus, val coverUrl: String?) {
    val key: String get() = row.romId?.let { "r$it" } ?: "l${row.localPath}"
    val selectable: Boolean get() = status == MirrorStatus.MISSING_LOCALLY && row.romId != null
}

data class LibraryUiState(
    val items: List<LibraryItem> = emptyList(),
    val platforms: List<String> = emptyList(),
    val platformFilter: String? = null,
    val statusFilter: MirrorStatus? = null,
    val counts: Map<MirrorStatus, Int> = emptyMap(),
    /** ROM ids ticked in selection mode; null when not selecting. */
    val selection: Set<Long>? = null,
    val selectedBytes: Long = 0,
    val freeBytes: Long = 0,
) {
    val selectable: List<Long> get() = items.filter { it.selectable }.mapNotNull { it.row.romId }
}

/** Candidate save on disk offered in "Link Save Manually". */
data class SaveCandidate(val node: StorageNode, val label: String)

data class DetailState(
    val item: LibraryItem,
    val saveLinks: List<SyncStateEntity> = emptyList(),
    val profiles: List<EmulatorProfileEntity> = emptyList(),
    /** Switch updates and DLC this game has on the server. */
    val addOns: List<RomFileEntity> = emptyList(),
    val addOnsDownloading: Boolean = false,
) {
    val missingAddOns: List<RomFileEntity> get() = addOns.filter { it.localPath == null && !it.superseded }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val romDao: RomManifestDao,
    private val localDao: LocalRomDao,
    private val profileDao: EmulatorProfileDao,
    private val stateDao: SyncStateDao,
    private val storage: StorageResolver,
    private val scheduler: SyncScheduler,
    private val prefs: SecurePrefs,
) : ViewModel() {

    private val platformFilter = MutableStateFlow<String?>(null)
    private val statusFilter = MutableStateFlow<MirrorStatus?>(null)

    private val allItems = combine(romDao.observeLibrary(), scheduler.observeTransfers()) { rows, transfers ->
        val downloading = transfers.filter { it.state == TransferState.RUNNING || it.state == TransferState.QUEUED }
            .filter { it.direction == TransferDirection.DOWNLOAD }.mapNotNull { it.romId }.toSet()
        val uploadingPaths = transfers.mapNotNull { it.localPath }.toSet()
        rows.map { r ->
            var status = MirrorStatus.of(r.status)
            if (r.localPath != null && r.localPath in uploadingPaths) status = MirrorStatus.UPLOADING
            if (status == MirrorStatus.MISSING_LOCALLY && r.romId in downloading) status = MirrorStatus.DOWNLOADING
            LibraryItem(r, status, absoluteCover(r.coverUrl))
        }
    }

    private val selection = MutableStateFlow<Set<Long>?>(null)
    private val freeBytes = MutableStateFlow(0L)

    val state: StateFlow<LibraryUiState> = combine(allItems, platformFilter, statusFilter, selection, freeBytes) { items, pf, sf, sel, free ->
        // Something picked may have arrived or started downloading meanwhile.
        val picked = sel?.let { items.filter { i -> i.selectable && i.row.romId in it } }
        LibraryUiState(
            items = items.filter { (pf == null || it.row.platformSlug == pf) && (sf == null || it.status == sf) },
            platforms = items.map { it.row.platformSlug }.filter { it.isNotBlank() }.distinct().sorted(),
            platformFilter = pf,
            statusFilter = sf,
            counts = items.filter { pf == null || it.row.platformSlug == pf }.groupingBy { it.status }.eachCount(),
            selection = picked?.mapNotNull { it.row.romId }?.toSet(),
            selectedBytes = picked?.sumOf { it.row.fileSize } ?: 0,
            freeBytes = free,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    private val selected = MutableStateFlow<LibraryItem?>(null)
    val detail: StateFlow<DetailState?> = selected.flatMapLatest { item ->
        if (item == null) return@flatMapLatest flowOf(null)
        val romId = item.row.romId
        val links = if (romId != null) stateDao.observeForRom(romId) else flowOf(emptyList())
        val addOns = if (romId != null) romDao.observeAddOns(romId) else flowOf(emptyList())
        val downloading = scheduler.observeTransfers().map { all ->
            all.any { romId != null && it.key == scheduler.keyForAddOns(romId) && (it.state == TransferState.RUNNING || it.state == TransferState.QUEUED) }
        }.distinctUntilChanged()
        combine(links, profileDao.observeAll(), addOns, downloading) { l, p, a, busy ->
            DetailState(item, l, p.filter { it.platformSlug == item.row.platformSlug }, a, busy)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _candidates = MutableStateFlow<List<SaveCandidate>>(emptyList())
    val candidates: StateFlow<List<SaveCandidate>> = _candidates

    fun setPlatform(slug: String?) = platformFilter.update { if (it == slug) null else slug }
    fun setStatus(status: MirrorStatus?) = statusFilter.update { if (it == status) null else status }
    fun open(item: LibraryItem?) { selected.value = item; _candidates.value = emptyList() }

    /** Starts picking games; shows the ones that can be downloaded. */
    fun startSelecting() {
        statusFilter.value = MirrorStatus.MISSING_LOCALLY
        selection.value = emptySet()
        viewModelScope.launch(Dispatchers.IO) { freeBytes.value = File(prefs.current.romRoot).usableSpace }
    }

    fun stopSelecting() { selection.value = null; statusFilter.value = null }

    fun toggle(item: LibraryItem) {
        val id = item.row.romId?.takeIf { item.selectable } ?: return
        selection.update { s -> s?.let { if (id in it) it - id else it + id } }
    }

    /** Ticks everything the current filters show, or clears those ticks if all are set. */
    fun toggleAllShown() {
        val shown = state.value.selectable.toSet()
        selection.update { s -> s?.let { if (it.containsAll(shown)) it - shown else it + shown } }
    }

    fun downloadSelection() {
        val ids = state.value.selection.orEmpty()
        stopSelecting()
        viewModelScope.launch { scheduler.downloadSelected(ids.mapNotNull { romDao.byId(it) }) }
    }

    /** Force Re-sync: re-download if missing, re-hash + re-match if present, re-upload if unmatched. */
    fun forceResync(item: LibraryItem) = viewModelScope.launch {
        val r = item.row
        when {
            r.romId != null && r.localPath == null -> romDao.byId(r.romId)?.let { scheduler.downloadSelected(listOf(it)) }
            r.localPath != null && r.romId == null -> localDao.byPath(r.localPath)?.let(scheduler::enqueueUpload)
            r.localPath != null -> {
                localDao.delete(r.localPath) // drop cached hashes so the next scan re-verifies
                scheduler.scheduleLocalScan()
            }
        }
    }

    fun downloadAddOns(d: DetailState) = viewModelScope.launch {
        d.item.row.romId?.let { romDao.byId(it) }?.let { scheduler.enqueueAddOns(it, d.missingAddOns.sumOf { f -> f.sizeBytes }) }
    }

    /** Lists files/folders in the profile's save root that could belong to this game. */
    fun loadCandidates(profile: EmulatorProfileEntity) = viewModelScope.launch {
        _candidates.value = withContext(Dispatchers.IO) {
            val root = storage.resolve(profile.saveRootPath)?.takeIf { it.exists() } ?: return@withContext emptyList()
            var level = listOf(root)
            repeat(profile.searchDepth.coerceIn(1, 6) - 1) { level = level.flatMap { n -> n.children().filter { it.isDirectory } } }
            level.flatMap { it.children() }
                .filter { if (profile.saveType == SaveType.DIRECTORY) it.isDirectory else !it.isDirectory }
                .filterNot { it.name.startsWith(".") }
                .sortedByDescending { it.lastModified }
                .take(200)
                .map { SaveCandidate(it, it.name) }
        }
    }

    fun linkSave(item: LibraryItem, profile: EmulatorProfileEntity, candidate: SaveCandidate) = viewModelScope.launch {
        val romId = item.row.romId ?: return@launch
        val saveName = if (profile.saveType == SaveType.DIRECTORY) "${candidate.node.name}.zip" else candidate.node.name
        stateDao.upsertByKey(SyncStateEntity(
            profileId = profile.profileId, romId = romId, slot = profile.slot, saveName = saveName,
            localPath = candidate.node.id, lastSyncedMd5 = null, serverSaveId = null, lastSyncedAt = null,
            manualLink = true,
        ))
        if (profile.matchStrategy != MatchStrategy.MANUAL_LINK || profile.enabled) scheduler.syncSaves()
    }

    fun unlinkSave(link: SyncStateEntity) = viewModelScope.launch { stateDao.delete(link.id) }

    private fun absoluteCover(path: String?): String? {
        if (path.isNullOrBlank()) return null
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val base = BaseUrlInterceptor.normalizeServerUrl(prefs.current.serverUrl)
        // Newer RomM returns `/assets/romm/resources/...`; older versions return the bare resource path.
        val rel = when {
            path.startsWith("/assets") -> path
            path.startsWith("assets") -> "/$path"
            else -> "/assets/romm/resources/" + path.trimStart('/')
        }
        return base + rel
    }

    fun fileName(path: String) = File(path).name
}
