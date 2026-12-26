package com.rommsync.app.ui.conflict

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.rommsync.app.data.local.dao.EmulatorProfileDao
import com.rommsync.app.data.local.dao.PendingConflictDao
import com.rommsync.app.data.local.entity.ConflictResolution
import com.rommsync.app.data.local.entity.PendingConflictEntity
import com.rommsync.app.sync.worker.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

sealed interface ResolveState {
    data object Idle : ResolveState
    data object Working : ResolveState
    data object Done : ResolveState
    data class Failed(val message: String) : ResolveState
}

@HiltViewModel
class ConflictListViewModel @Inject constructor(dao: PendingConflictDao) : ViewModel() {
    val conflicts: StateFlow<List<PendingConflictEntity>> = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ConflictReviewViewModel @Inject constructor(
    savedState: SavedStateHandle,
    dao: PendingConflictDao,
    profileDao: EmulatorProfileDao,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    private val conflictId: Long = savedState.get<Long>("id") ?: savedState.get<String>("id")?.toLongOrNull() ?: -1L

    val conflict: StateFlow<PendingConflictEntity?> = dao.observeById(conflictId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val emulatorName: StateFlow<String?> = conflict.map { c -> c?.let { profileDao.byId(it.profileId)?.displayName } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val deviceName: String = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim()
    private val submitted = MutableStateFlow(false)

    /** Mirrors the background ConflictResolutionWorker so the screen can show progress/errors. */
    val resolveState: StateFlow<ResolveState> = submitted.flatMapLatest { started ->
        if (!started) flowOf(ResolveState.Idle)
        else scheduler.observeConflictWork(conflictId).map { info ->
            when (info?.state) {
                null, WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> ResolveState.Working
                WorkInfo.State.SUCCEEDED -> ResolveState.Done
                WorkInfo.State.FAILED, WorkInfo.State.CANCELLED ->
                    ResolveState.Failed(info.outputData.getString(SyncScheduler.KEY_ERROR) ?: "Could not apply your choice")
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ResolveState.Idle)

    fun resolve(choice: ConflictResolution) {
        scheduler.resolveConflict(conflictId, choice)
        submitted.value = true
    }
}
