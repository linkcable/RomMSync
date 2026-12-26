package com.rommsync.app.data.prefs

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import android.util.Log
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class ThemeMode { DARK, LIGHT, SYSTEM }

/**
 * Dual-screen behaviour for handhelds with a second display (AYN Thor).
 * DUAL: companion panel on the secondary screen when one is connected; SINGLE: everything on the
 * main screen.
 */
enum class ScreenMode { DUAL, SINGLE }

/** Immutable snapshot of all user settings. */
data class AppSettings(
    val serverUrl: String = "",
    val apiToken: String = "",
    val deviceId: String? = null,
    val onboardingComplete: Boolean = false,
    val wifiOnly: Boolean = true,
    val syncIntervalHours: Int = 6,
    val romRoot: String = DEFAULT_ROM_ROOT,
    /**
     * False until the user explicitly picks a ROMs folder. ROM mirroring is blocked until then, so
     * a wrong default can never trigger a full-library download (0.0.1 bug).
     */
    val romRootConfirmed: Boolean = false,
    /** One-shot approval for a sync that would download more than the bulk threshold. */
    val bulkDownloadApproved: Boolean = false,
    /** Set when a sync was held back for approval: "count|bytes". */
    val pendingBulkDownload: String? = null,
    /** Transfer keys (`dl-<id>`, `ul-<hash>`) the user approved; they never need approval again. */
    val approvedTransferKeys: Set<String> = emptySet(),
    /** Keys held back in the current approval request. */
    val pendingTransferKeys: Set<String> = emptySet(),
    /** WorkManager ids of failed transfers the user cleared from the queue. A retry gets a new id. */
    val dismissedFailures: Set<String> = emptySet(),
    /** How many ROM transfers run at once; the rest wait in order. */
    val maxConcurrentTransfers: Int = 3,
    val mirrorRomsEnabled: Boolean = true,
    /** Syncs download only [selectedRomIds] instead of the whole library. */
    val downloadOnlySelected: Boolean = false,
    /**
     * Games picked in the Library that aren't on the device yet. An id is dropped once its game
     * arrives, so deleting the game later doesn't bring it back.
     */
    val selectedRomIds: Set<Long> = emptySet(),
    val uploadNewRoms: Boolean = true,
    /**
     * Saves sync only when the user taps Sync Saves, unless this is on, in which case a save sync
     * also follows every ROM sync (including background ones). New key so 0.0.1's default-on
     * value doesn't carry over.
     */
    val autoSyncSaves: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val screenMode: ScreenMode = ScreenMode.DUAL,
    val lastSyncAt: Long? = null,
    val serverVersion: String? = null,
    /** When, and by which app version, every game's file list was last fetched ([com.rommsync.app.sync.ManifestSync]). */
    val fullIndexAt: Long = 0L,
    val fullIndexBy: Int = 0,
    /** Look for new versions on GitHub once a day. */
    val checkForUpdates: Boolean = true,
    /** Version whose Home banner was put off, and the last one a notification was shown for. */
    val dismissedUpdate: String? = null,
    val notifiedUpdate: String? = null,
) {
    val isConfigured: Boolean get() = serverUrl.isNotBlank() && apiToken.isNotBlank()

    companion object {
        val DEFAULT_ROM_ROOT: String =
            File(Environment.getExternalStorageDirectory(), "ROMs").absolutePath
    }
}

/**
 * Settings store. The server URL and API token are encrypted at rest with an AES-256 key held in
 * the Android Keystore (EncryptedSharedPreferences). Everything is exposed as a [StateFlow] so
 * the UI and workers always see the latest values.
 */
@Singleton
class SecurePrefs @Inject constructor(@ApplicationContext private val context: Context) {

    private val prefs: SharedPreferences = openEncrypted()

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings get() = _settings.value

    /** Synchronized: workers and the UI update different fields at the same time. */
    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        prefs.edit {
            putString(K_URL, next.serverUrl)
            putString(K_TOKEN, next.apiToken)
            putString(K_DEVICE, next.deviceId)
            putBoolean(K_ONBOARDED, next.onboardingComplete)
            putBoolean(K_WIFI, next.wifiOnly)
            putInt(K_INTERVAL, next.syncIntervalHours)
            putString(K_ROM_ROOT, next.romRoot)
            putBoolean(K_ROOT_OK, next.romRootConfirmed)
            putBoolean(K_BULK_OK, next.bulkDownloadApproved)
            putString(K_BULK_PENDING, next.pendingBulkDownload)
            putInt(K_MAX_TRANSFERS, next.maxConcurrentTransfers)
            putString(K_APPROVED, next.approvedTransferKeys.joinToString(","))
            putString(K_PENDING_KEYS, next.pendingTransferKeys.joinToString(","))
            putString(K_DISMISSED, next.dismissedFailures.joinToString(","))
            putBoolean(K_MIRROR, next.mirrorRomsEnabled)
            putBoolean(K_ONLY_SELECTED, next.downloadOnlySelected)
            putString(K_SELECTED, next.selectedRomIds.joinToString(","))
            putBoolean(K_UPLOAD, next.uploadNewRoms)
            putBoolean(K_AUTO_SAVES, next.autoSyncSaves)
            putString(K_THEME, next.themeMode.name)
            putBoolean(K_DYNAMIC, next.dynamicColor)
            putString(K_SCREEN, next.screenMode.name)
            putLong(K_LAST_SYNC, next.lastSyncAt ?: -1L)
            putString(K_VERSION, next.serverVersion)
            putLong(K_FULL_INDEX, next.fullIndexAt)
            putInt(K_FULL_INDEX_BY, next.fullIndexBy)
            putBoolean(K_CHECK_UPDATES, next.checkForUpdates)
            putString(K_DISMISSED_UPDATE, next.dismissedUpdate)
            putString(K_NOTIFIED_UPDATE, next.notifiedUpdate)
        }
        _settings.value = next
    }

    private fun read(): AppSettings = AppSettings(
        serverUrl = prefs.getString(K_URL, "").orEmpty(),
        apiToken = prefs.getString(K_TOKEN, "").orEmpty(),
        deviceId = prefs.getString(K_DEVICE, null),
        onboardingComplete = prefs.getBoolean(K_ONBOARDED, false),
        wifiOnly = prefs.getBoolean(K_WIFI, true),
        syncIntervalHours = prefs.getInt(K_INTERVAL, 6),
        romRoot = prefs.getString(K_ROM_ROOT, null) ?: AppSettings.DEFAULT_ROM_ROOT,
        romRootConfirmed = prefs.getBoolean(K_ROOT_OK, false),
        bulkDownloadApproved = prefs.getBoolean(K_BULK_OK, false),
        pendingBulkDownload = prefs.getString(K_BULK_PENDING, null),
        maxConcurrentTransfers = prefs.getInt(K_MAX_TRANSFERS, 3).coerceIn(1, 5),
        approvedTransferKeys = prefs.getString(K_APPROVED, "").orEmpty().split(',').filter { it.isNotBlank() }.toSet(),
        pendingTransferKeys = prefs.getString(K_PENDING_KEYS, "").orEmpty().split(',').filter { it.isNotBlank() }.toSet(),
        dismissedFailures = prefs.getString(K_DISMISSED, "").orEmpty().split(',').filter { it.isNotBlank() }.toSet(),
        mirrorRomsEnabled = prefs.getBoolean(K_MIRROR, true),
        downloadOnlySelected = prefs.getBoolean(K_ONLY_SELECTED, false),
        selectedRomIds = prefs.getString(K_SELECTED, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.toSet(),
        uploadNewRoms = prefs.getBoolean(K_UPLOAD, true),
        autoSyncSaves = prefs.getBoolean(K_AUTO_SAVES, false),
        themeMode = runCatching { ThemeMode.valueOf(prefs.getString(K_THEME, null)!!) }.getOrDefault(ThemeMode.DARK),
        dynamicColor = prefs.getBoolean(K_DYNAMIC, false),
        screenMode = runCatching { ScreenMode.valueOf(prefs.getString(K_SCREEN, null)!!) }.getOrDefault(ScreenMode.DUAL),
        lastSyncAt = prefs.getLong(K_LAST_SYNC, -1L).takeIf { it > 0 },
        serverVersion = prefs.getString(K_VERSION, null),
        fullIndexAt = prefs.getLong(K_FULL_INDEX, 0L),
        fullIndexBy = prefs.getInt(K_FULL_INDEX_BY, 0),
        checkForUpdates = prefs.getBoolean(K_CHECK_UPDATES, true),
        dismissedUpdate = prefs.getString(K_DISMISSED_UPDATE, null),
        notifiedUpdate = prefs.getString(K_NOTIFIED_UPDATE, null),
    )

    /**
     * Some OEM Keystore implementations corrupt keys after OS updates. If the encrypted file
     * can't be opened we wipe it and start fresh rather than crash-looping; the user simply has
     * to re-enter the token.
     */
    private fun openEncrypted(): SharedPreferences {
        fun create(): SharedPreferences {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                context, FILE, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
        return try {
            create()
        } catch (e: Exception) {
            Log.e(TAG, "Encrypted prefs unreadable, resetting", e)
            context.deleteSharedPreferences(FILE)
            create()
        }
    }

    private companion object {
        const val TAG = "SecurePrefs"
        const val FILE = "rommsync_secure"
        const val K_URL = "server_url"
        const val K_TOKEN = "api_token"
        const val K_DEVICE = "device_id"
        const val K_ONBOARDED = "onboarded"
        const val K_WIFI = "wifi_only"
        const val K_INTERVAL = "interval_h"
        const val K_ROM_ROOT = "rom_root"
        const val K_ROOT_OK = "rom_root_confirmed"
        const val K_BULK_OK = "bulk_download_approved"
        const val K_BULK_PENDING = "bulk_download_pending"
        const val K_MAX_TRANSFERS = "max_concurrent_transfers"
        const val K_APPROVED = "approved_transfer_keys"
        const val K_PENDING_KEYS = "pending_transfer_keys"
        const val K_DISMISSED = "dismissed_failures"
        const val K_MIRROR = "mirror_roms"
        const val K_ONLY_SELECTED = "download_only_selected"
        const val K_SELECTED = "selected_rom_ids"
        const val K_UPLOAD = "upload_new"
        const val K_AUTO_SAVES = "auto_save_sync"
        const val K_THEME = "theme"
        const val K_DYNAMIC = "dynamic_color"
        const val K_SCREEN = "screen_mode"
        const val K_LAST_SYNC = "last_sync"
        const val K_FULL_INDEX = "full_index_at"
        const val K_FULL_INDEX_BY = "full_index_by"
        const val K_VERSION = "server_version"
        const val K_CHECK_UPDATES = "check_updates"
        const val K_DISMISSED_UPDATE = "dismissed_update"
        const val K_NOTIFIED_UPDATE = "notified_update"
    }
}
