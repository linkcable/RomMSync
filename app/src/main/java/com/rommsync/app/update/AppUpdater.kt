package com.rommsync.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import com.rommsync.app.BuildConfig
import com.rommsync.app.data.prefs.SecurePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease, val progress: Float) : UpdateState
    /** Handed to Android, which asks the user to confirm. */
    data class Installing(val release: AppRelease) : UpdateState
    /** [release] is set when the update can be tried again. */
    data class Failed(val message: String, val release: AppRelease? = null) : UpdateState
}

/**
 * Updates the app from its GitHub releases. Uses its own HTTP client: the app's normal one adds the
 * RomM token. An APK is only installed if its checksum, package name, version and signing key match,
 * and Android still asks the user to confirm.
 */
@Singleton
class AppUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: SecurePrefs,
) {
    private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = Mutex()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    fun checkNow() { scope.launch { check() } }

    /** Returns a newer release, if there is one. Automatic checks are [quiet]: they don't report errors. */
    suspend fun check(quiet: Boolean = false): AppRelease? = withContext(Dispatchers.IO) {
        if (!busy.tryLock()) return@withContext null
        val before = _state.value
        try {
            if (!quiet) _state.value = UpdateState.Checking
            val request = Request.Builder().url(BuildConfig.UPDATE_URL).header("Accept", "application/vnd.github+json").build()
            val body = client.newCall(request).execute().use { r ->
                if (!r.isSuccessful) throw IOException(if (r.code == 403 || r.code == 429) "GitHub is limiting requests from this network. Try again in an hour." else "GitHub answered with an error (HTTP ${r.code}).")
                r.body!!.string()
            }
            AppReleases.newest(body, BuildConfig.VERSION_NAME).also {
                _state.value = if (it != null) UpdateState.Available(it) else UpdateState.UpToDate
            }
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed", e)
            _state.value = if (quiet) before else UpdateState.Failed(readable(e, "Couldn't check for updates"))
            null
        } finally {
            busy.unlock()
        }
    }

    fun canInstall() = context.packageManager.canRequestPackageInstalls()

    /** Android's "Install unknown apps" switch for this app. */
    fun installPermissionIntent() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun update(release: AppRelease) {
        if (!canInstall()) { context.startActivity(installPermissionIntent()); return }
        scope.launch {
            if (!busy.tryLock()) return@launch
            try {
                val apk = download(release)
                verify(apk, release)
                _state.value = UpdateState.Installing(release)
                install(apk)
            } catch (e: Exception) {
                Log.w(TAG, "Update failed", e)
                _state.value = UpdateState.Failed(readable(e, "The update failed"), release)
            } finally {
                busy.unlock()
            }
        }
    }

    private suspend fun download(release: AppRelease): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "RomMSync-${release.version}.apk")
        dir.listFiles()?.filter { it != apk }?.forEach { it.delete() }
        if (apk.length() == release.size && sha256(apk) == release.sha256) return apk
        if (dir.usableSpace < release.size * 3) throw UpdateException("Not enough free space on internal storage for the update.")
        _state.value = UpdateState.Downloading(release, 0f)
        client.newCall(Request.Builder().url(release.url).build()).execute().use { r ->
            if (!r.isSuccessful) throw UpdateException("The download failed (HTTP ${r.code}).")
            r.body!!.byteStream().use { input ->
                apk.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    var done = 0L; var shown = 0L
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n); done += n
                        if (done > release.size) throw UpdateException("The download doesn't match the release, so it wasn't installed.")
                        if (done - shown > 512 * 1024) { shown = done; _state.value = UpdateState.Downloading(release, done.toFloat() / release.size) }
                    }
                }
            }
        }
        return apk
    }

    private fun verify(apk: File, release: AppRelease) {
        fun reject(why: String): Nothing { apk.delete(); throw UpdateException(why) }
        if (apk.length() != release.size || sha256(apk) != release.sha256) reject("The download doesn't match the release, so it wasn't installed.")
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: reject("The download isn't a valid app, so it wasn't installed.")
        val mine = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (info.packageName != context.packageName || info.longVersionCode <= mine.longVersionCode) reject("The download isn't a newer RomMSync, so it wasn't installed.")
        val a = info.signingInfo?.apkContentsSigners?.toSet(); val b = mine.signingInfo?.apkContentsSigners?.toSet()
        if (a.isNullOrEmpty() || a != b) reject("The download wasn't signed by RomMSync's developer, so it wasn't installed.")
    }

    private fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out, 256 * 1024) }
                session.fsync(out)
            }
            val result = PendingIntent.getBroadcast(
                context, id, Intent(context, UpdateReceiver::class.java).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, // the installer adds the result
            )
            session.commit(result.intentSender)
        }
    }

    internal fun onInstallResult(status: Int, message: String?) {
        val release = (_state.value as? UpdateState.Installing)?.release
        _state.value = when {
            status == PackageInstaller.STATUS_FAILURE_ABORTED && release != null -> UpdateState.Available(release) // user said no
            else -> UpdateState.Failed("Android couldn't install the update${message?.let { " ($it)" }.orEmpty()}.", release)
        }
    }

    /** Hides the Home banner for this version; Settings still offers it. */
    fun dismiss(release: AppRelease) = prefs.update { it.copy(dismissedUpdate = release.version) }

    private fun readable(e: Exception, what: String) = when (e) {
        is UpdateException -> e.message!!
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "$what: can't reach GitHub. Check the internet connection."
        else -> "$what: ${e.message ?: e::class.java.simpleName}"
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(256 * 1024); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private class UpdateException(message: String) : IOException(message)

    private companion object { const val TAG = "AppUpdater" }
}
