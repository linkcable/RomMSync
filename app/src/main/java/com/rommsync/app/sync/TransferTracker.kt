package com.rommsync.app.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

enum class TransferDirection { DOWNLOAD, UPLOAD }
enum class TransferState { QUEUED, RUNNING, PAUSED, FAILED }

data class TransferItem(
    /** Unique WorkManager work name; also the key used for pause/cancel. */
    val key: String,
    val title: String,
    val platformSlug: String,
    val direction: TransferDirection,
    val bytesDone: Long = 0,
    val totalBytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val state: TransferState = TransferState.QUEUED,
    /** Why it failed or, for a queued transfer, why it waits before trying again. */
    val error: String? = null,
    val romId: Long? = null,
    val localPath: String? = null,
) {
    val progress: Float get() = if (totalBytes > 0) (bytesDone.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

/**
 * In-process live view of ROM transfers for the dashboard queue. WorkManager remains the source
 * of truth for *what* runs; this only adds byte-level progress and speed, which WorkManager's
 * progress Data can't carry at a high rate.
 */
@Singleton
class TransferTracker @Inject constructor() {
    private val _items = MutableStateFlow<Map<String, TransferItem>>(emptyMap())
    val items: StateFlow<Map<String, TransferItem>> = _items.asStateFlow()

    private val _syncRunning = MutableStateFlow(false)
    /** True while a reconciliation or save-sync pass is running (drives the Sync Now ring). */
    val syncRunning: StateFlow<Boolean> = _syncRunning.asStateFlow()

    private val _syncPhase = MutableStateFlow<String?>(null)
    val syncPhase: StateFlow<String?> = _syncPhase.asStateFlow()

    fun setSyncRunning(running: Boolean, phase: String? = null) {
        _syncRunning.value = running
        _syncPhase.value = if (running) phase else null
    }

    fun setPhase(phase: String) { _syncPhase.value = phase }

    fun upsert(item: TransferItem) = _items.update { it + (item.key to item) }

    fun update(key: String, transform: (TransferItem) -> TransferItem) =
        _items.update { map -> map[key]?.let { map + (key to transform(it)) } ?: map }

    fun remove(key: String) = _items.update { it - key }

    fun clear() { _items.value = emptyMap() }

    private val _retryReasons = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Why transfers that wait for another try stopped, by key. */
    val retryReasons: StateFlow<Map<String, String>> = _retryReasons.asStateFlow()

    fun setRetryReason(key: String, reason: String) = _retryReasons.update { it + (key to reason) }

    companion object {
        /**
         * Transfers waiting to try again don't hold up the queue. Beyond [max] of them they do count:
         * otherwise, while the server is down, the whole queue would fail and later restart at once.
         */
        fun freeSlots(max: Int, running: Int, waiting: Int): Int = max - running - maxOf(0, waiting - max)
    }

    /** Speed meter: exponential moving average over progress callbacks. */
    class SpeedMeter {
        private var lastBytes = 0L
        private var lastTime = System.nanoTime()
        private var ema = 0.0
        fun sample(totalBytes: Long): Long {
            val now = System.nanoTime()
            val dt = (now - lastTime) / 1e9
            if (dt >= 0.5) {
                val inst = (totalBytes - lastBytes) / dt
                ema = if (ema == 0.0) inst else ema * 0.7 + inst * 0.3
                lastBytes = totalBytes
                lastTime = now
            }
            return ema.toLong()
        }
    }
}
