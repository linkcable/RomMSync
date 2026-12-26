package com.rommsync.app.sync

import android.util.Log
import com.rommsync.app.data.local.dao.SyncLogDao
import com.rommsync.app.data.local.entity.SyncLogEntity
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.remote.humanMessage
import javax.inject.Inject
import javax.inject.Singleton

/** Writes the human-readable Activity feed (and logcat). */
@Singleton
class SyncLogger @Inject constructor(private val dao: SyncLogDao) {
    suspend fun log(type: SyncLogType, title: String, message: String, details: String? = null) {
        Log.i(TAG, "[$type] $title — $message")
        runCatching {
            dao.insert(SyncLogEntity(type = type, title = title, message = message, details = details))
            dao.trim()
        }
    }

    suspend fun error(title: String, t: Throwable) {
        Log.w(TAG, title, t)
        log(SyncLogType.ERROR, title, t.humanMessage(), details = "${t::class.java.simpleName}: ${t.message}")
    }

    private companion object { const val TAG = "RomMSync" }
}
