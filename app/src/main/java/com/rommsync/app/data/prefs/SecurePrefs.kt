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
    val mirrorRomsEnabled: Boolean = true,
    val uploadNewRoms: Boolean = true,
    val saveSyncEnabled: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val screenMode: ScreenMode = ScreenMode.DUAL,
    val lastSyncAt: Long? = null,
    val serverVersion: String? = null,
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
            putBoolean(K_MIRROR, next.mirrorRomsEnabled)
            putBoolean(K_UPLOAD, next.uploadNewRoms)
            putBoolean(K_SAVES, next.saveSyncEnabled)
            putString(K_THEME, next.themeMode.name)
            putBoolean(K_DYNAMIC, next.dynamicColor)
            putString(K_SCREEN, next.screenMode.name)
            putLong(K_LAST_SYNC, next.lastSyncAt ?: -1L)
            putString(K_VERSION, next.serverVersion)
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
        mirrorRomsEnabled = prefs.getBoolean(K_MIRROR, true),
        uploadNewRoms = prefs.getBoolean(K_UPLOAD, true),
        saveSyncEnabled = prefs.getBoolean(K_SAVES, true),
        themeMode = runCatching { ThemeMode.valueOf(prefs.getString(K_THEME, null)!!) }.getOrDefault(ThemeMode.DARK),
        dynamicColor = prefs.getBoolean(K_DYNAMIC, false),
        screenMode = runCatching { ScreenMode.valueOf(prefs.getString(K_SCREEN, null)!!) }.getOrDefault(ScreenMode.DUAL),
        lastSyncAt = prefs.getLong(K_LAST_SYNC, -1L).takeIf { it > 0 },
        serverVersion = prefs.getString(K_VERSION, null),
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
        const val K_MIRROR = "mirror_roms"
        const val K_UPLOAD = "upload_new"
        const val K_SAVES = "save_sync"
        const val K_THEME = "theme"
        const val K_DYNAMIC = "dynamic_color"
        const val K_SCREEN = "screen_mode"
        const val K_LAST_SYNC = "last_sync"
        const val K_VERSION = "server_version"
    }
}
