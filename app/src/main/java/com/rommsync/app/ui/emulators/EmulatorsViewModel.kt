package com.rommsync.app.ui.emulators

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rommsync.app.data.local.dao.EmulatorProfileDao
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.MatchStrategy
import com.rommsync.app.data.local.entity.SaveType
import com.rommsync.app.sync.ProfileSeeder
import com.rommsync.app.sync.storage.StorageResolver
import com.rommsync.app.sync.worker.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Profile plus a live health check of its folder. */
data class ProfileRow(val profile: EmulatorProfileEntity, val folderOk: Boolean, val problem: String?)

@HiltViewModel
class EmulatorsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: EmulatorProfileDao,
    platformDao: PlatformDao,
    private val storage: StorageResolver,
    private val seeder: ProfileSeeder,
    private val scheduler: SyncScheduler,
) : ViewModel() {

    private val refresh = MutableStateFlow(0)

    val profiles: StateFlow<List<ProfileRow>> = combine(dao.observeAll(), refresh) { list, _ ->
        withContext(Dispatchers.IO) { list.map(::health) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Platform slugs from the server, offered in the editor's dropdown. */
    val platformSlugs: StateFlow<List<String>> = platformDao.observeAll().map { p -> p.map { it.slug }.sorted() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    fun clearMessage() { _message.value = null }

    private fun health(p: EmulatorProfileEntity): ProfileRow {
        val problem = when {
            p.saveRootPath.startsWith("content://") && !storage.hasSafPermission(p.saveRootPath) -> "Folder permission was revoked. Pick the folder again."
            !p.saveRootPath.startsWith("content://") && p.saveRootPath.contains("/Android/data/") ->
                "Android blocks Android/data/ paths. Use the folder picker to grant access."
            !p.saveRootPath.startsWith("content://") && !Environment.isExternalStorageManager() -> "All Files Access is off."
            storage.resolve(p.saveRootPath)?.exists() != true -> "Folder not found. Check the path."
            else -> null
        }
        return ProfileRow(p, problem == null, problem)
    }

    fun toggle(p: EmulatorProfileEntity, enabled: Boolean) = viewModelScope.launch {
        dao.setEnabled(p.profileId, enabled)
        if (enabled) scheduler.syncSaves()
    }

    fun save(p: EmulatorProfileEntity) = viewModelScope.launch {
        dao.upsert(p)
        refresh.value++
        if (p.enabled) scheduler.syncSaves()
    }

    fun delete(p: EmulatorProfileEntity) = viewModelScope.launch { dao.delete(p.profileId) }

    /**
     * Handles a folder chosen with ACTION_OPEN_DOCUMENT_TREE. With All Files Access, ordinary
     * folders are stored as plain paths (faster, survive reinstall); `Android/data` and other
     * protected folders keep the persisted SAF grant.
     */
    fun resolvePickedFolder(uri: Uri): String {
        val path = StorageResolver.treeUriToPath(uri)
        val usePath = path != null && Environment.isExternalStorageManager() && !path.contains("/Android/data/") && !path.contains("/Android/obb/")
        if (usePath) return path!!
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.onFailure { _message.value = "Couldn't keep access to that folder: ${it.message}" }
        return uri.toString()
    }

    fun exportJson(onReady: (String) -> Unit) = viewModelScope.launch {
        onReady(seeder.export(profiles.value.map { it.profile }))
    }

    fun importJson(text: String) = viewModelScope.launch {
        runCatching { seeder.parse(text) }
            .onSuccess { list -> list.forEach { dao.upsert(it) }; _message.value = "Imported ${list.size} profiles" }
            .onFailure { _message.value = "Invalid profile JSON: ${it.message}" }
    }

    fun newProfile() = EmulatorProfileEntity(
        profileId = "custom-${System.currentTimeMillis()}",
        displayName = "",
        platformSlug = "",
        saveRootPath = "",
        saveType = SaveType.SINGLE_FILE,
        matchStrategy = MatchStrategy.FILENAME_STEM,
        emulatorTag = "",
        enabled = true,
    )
}
