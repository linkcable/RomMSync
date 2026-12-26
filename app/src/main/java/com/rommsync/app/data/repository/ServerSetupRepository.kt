package com.rommsync.app.data.repository

import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.BaseUrlInterceptor
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.humanMessage
import com.rommsync.app.sync.ManifestSync
import com.rommsync.app.sync.SaveSyncEngine
import javax.inject.Inject
import javax.inject.Singleton

data class ConnectionTestResult(
    val ok: Boolean,
    val serverVersion: String? = null,
    val username: String? = null,
    val platformCount: Int? = null,
    val message: String,
)

@Singleton
class ServerSetupRepository @Inject constructor(
    private val prefs: SecurePrefs,
    private val api: RommApi,
    private val manifest: ManifestSync,
    private val saveEngine: SaveSyncEngine,
) {
    /**
     * Saves the credentials, then checks: reachable (heartbeat) → token valid (users/me) →
     * read scope (platforms). On failure the previous credentials are restored.
     */
    suspend fun testAndSave(rawUrl: String, token: String): ConnectionTestResult {
        val previous = prefs.current
        val url = BaseUrlInterceptor.normalizeServerUrl(rawUrl)
        prefs.update { it.copy(serverUrl = url, apiToken = token.trim(), deviceId = if (url != previous.serverUrl) null else it.deviceId) }
        return try {
            val version = RommParsers.serverInfo(api.heartbeat()).version
            val me = api.me()
            if (me.code() == 401 || me.code() == 403) {
                prefs.update { previous }
                return ConnectionTestResult(false, version, message = "Server reached (RomM $version) but the token was rejected.")
            }
            val user = me.body()?.let { with(RommParsers) { it.str("username") } }
            val platforms = runCatching { manifest.refreshPlatforms().size }.getOrNull()
            runCatching { saveEngine.ensureDevice() }
            prefs.update { it.copy(serverVersion = version) }
            ConnectionTestResult(true, version, user, platforms, "Connected to RomM ${version ?: ""}".trim())
        } catch (t: Throwable) {
            prefs.update { previous }
            ConnectionTestResult(false, message = t.humanMessage())
        }
    }
}
