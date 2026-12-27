package com.limcore.vpn.data

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.limcore.vpn.BuildConfig
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.configTweaks
import com.limcore.vpn.vpn.CoreEnvironment
import com.limcore.vpn.xray.XrayConfigBuilder
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/** update.json in the releases repository. */
@Serializable
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val date: String = "",
    /** Release notes by language ("ru", "en"). */
    val notes: Map<String, String> = emptyMap(),
    /** APK per ABI ("arm64-v8a", …) plus "universal". */
    val apks: Map<String, UpdateApk> = emptyMap(),
) {
    fun notesFor(language: String) = notes[language] ?: notes["en"] ?: notes.values.firstOrNull().orEmpty()

    /** The APK built for this device's ABIs (most preferred first), else the universal one. */
    fun apkFor(abis: List<String>): UpdateApk? = abis.firstNotNullOfOrNull { apks[it] } ?: apks["universal"]
}

@Serializable
data class UpdateApk(val file: String, val size: Long = 0, val sha256: String)

sealed interface UpdateState {
    data object Idle : UpdateState
    /** A check the user asked for (About → Check for updates) is running. */
    data object Checking : UpdateState
    /** That check found nothing newer. */
    data object UpToDate : UpdateState
    data class Downloading(val manifest: UpdateManifest, val apk: UpdateApk, val progress: Float) : UpdateState
    data class Installing(val manifest: UpdateManifest, val apk: UpdateApk) : UpdateState
    data class Failed(val message: String, val manifest: UpdateManifest? = null, val apk: UpdateApk? = null) : UpdateState
}

/**
 * Updates the app from limcore.cc/updates/android/: reads its update.json,
 * downloads the APK for this device, checks its SHA-256 and hands it to the system
 * installer (which also checks that it's signed with the same key).
 *
 * As on Windows a new version installs by itself: found on start, every hour while the app is
 * open, it is downloaded at once and the system only asks to confirm the install.
 * A running connection comes back after the update ([com.limcore.vpn.vpn.BootReceiver]).
 *
 * Two channels (About → Update channel, [AppSettings.updateChannel]): stable ([SITE]) and beta
 * ([BETA_SITE]), where new versions go first. Only a higher versionCode installs (Android refuses
 * downgrades), so back on stable the installed beta stays until stable passes it.
 */
class AppUpdater(private val context: Context, private val settings: AppSettings) {
    // Serialize the UI and channel decisions. Downloads, hashing and file writes stay on IO.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var job: Job? = null

    private val _hidden = MutableStateFlow(false)

    /** Hiding download progress does not interrupt the download or the system installer. */
    val hidden: StateFlow<Boolean> = _hidden.asStateFlow()

    /** A version whose install failed or was cancelled: not retried on its own until the app restarts. */
    private var postponed = 0

    /** The install session waiting for the user, and the system confirmation it asked to show. */
    @Volatile private var sessionId = -1
    private var confirm: Intent? = null
    private var confirmShown = false

    /** MainActivity is on screen: only then may the confirmation open (no activity starts from the background). */
    private var resumed = false

    /** Every time the app comes to the screen and every hour while it's open, quietly. */
    fun checkOnOpen() {
        if (_state.value != UpdateState.Idle) return
        check()
    }

    /** A manual request joins an automatic check, or brings back the existing progress. */
    fun checkNow() {
        if (_state.value.transferActive) {
            _hidden.value = false
            return
        }
        postponed = 0
        _state.value = UpdateState.Checking
        check()
    }

    private fun check() {
        if (job?.isActive == true) return
        job = scope.launch {
            val manifest = try {
                latestManifest({ settings.updateChannel.value }) { channel ->
                    withContext(Dispatchers.IO) { fetchManifest(channel) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("update check", e)
                _state.value = if (_state.value == UpdateState.Checking) {
                    UpdateState.Failed(e.message ?: e.toString())
                } else UpdateState.Idle
                return@launch
            }
            val next = manifest.nextState(
                BuildConfig.VERSION_CODE, Build.SUPPORTED_ABIS.toList(), postponed,
                _state.value == UpdateState.Checking, context.getString(R.string.update_incompatible),
            )
            if (next is UpdateState.Downloading) downloadAndInstall(manifest, next.apk)
            else _state.value = next
        }
    }

    fun dismiss() {
        when (val current = _state.value) {
            is UpdateState.Downloading, is UpdateState.Installing -> return
            is UpdateState.Failed -> current.manifest?.let { postponed = it.versionCode }
            else -> Unit
        }
        _state.value = UpdateState.Idle
    }

    fun hide() {
        if (_state.value is UpdateState.Downloading) _hidden.value = true
    }

    /** Retries a failed or cancelled install. */
    fun install(manifest: UpdateManifest, apk: UpdateApk) {
        if (job?.isActive == true) return
        job = scope.launch { downloadAndInstall(manifest, apk) }
    }

    private suspend fun downloadAndInstall(manifest: UpdateManifest, apk: UpdateApk) {
        try {
            _hidden.value = false
            _state.value = UpdateState.Downloading(manifest, apk, 0f)
            val channel = settings.updateChannel.value
            val file = withContext(Dispatchers.IO) {
                download(apk, channel) { _state.value = UpdateState.Downloading(manifest, apk, it) }
            }
            if (channel != settings.updateChannel.value) {
                _hidden.value = false
                _state.value = UpdateState.Idle
                return
            }
            _hidden.value = false
            confirm = null
            confirmShown = false
            _state.value = UpdateState.Installing(manifest, apk)
            // The update kills the running connection with the app; it reconnects once installed.
            settings.reconnectAfterUpdate.set(VpnController.status.value.state != VpnState.DISCONNECTED)
            withContext(Dispatchers.IO) { startInstall(file) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _hidden.value = false
            if (_state.value is UpdateState.Installing) {
                val id = sessionId
                if (id >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                onInstallFailed(e.message ?: e.toString())
            } else if (_state.value is UpdateState.Downloading) {
                _state.value = UpdateState.Failed(e.message ?: e.toString(), manifest, apk)
            }
        }
    }

    /**
     * From [UpdateInstallReceiver]: the system wants the user to confirm. Opened at once while the
     * app is on screen; if it was minimized meanwhile (the start would be silently refused and the
     * dialog would wait forever), it opens when the app comes back.
     */
    fun onPendingUserAction(context: Context, intent: Intent) {
        confirm = intent
        confirmShown = false
        if (resumed) showConfirm(context)
    }

    fun onResume(activity: Activity) {
        resumed = true
        if (_state.value !is UpdateState.Installing) return
        // The installer was closed without an answer (some systems report nothing then): retry is offered.
        if (sessionId >= 0 && context.packageManager.packageInstaller.getSessionInfo(sessionId) == null) {
            onInstallFailed(context.getString(com.limcore.vpn.R.string.update_cancelled))
            return
        }
        if (!confirmShown) showConfirm(activity)
    }

    fun onPause() {
        resumed = false
    }

    /** The dialog's "Install" while waiting: opens the system confirmation again (it was minimized or swiped away). */
    fun reopenInstaller(activity: Activity) {
        if (_state.value is UpdateState.Installing) showConfirm(activity)
    }

    /** Gives up the waiting install; it can be retried. */
    fun cancelInstall() {
        if (_state.value !is UpdateState.Installing) return
        runCatching { if (sessionId >= 0) context.packageManager.packageInstaller.abandonSession(sessionId) }
        onInstallFailed(context.getString(com.limcore.vpn.R.string.update_cancelled))
    }

    private fun showConfirm(context: Context) {
        val intent = confirm ?: return
        val start = Intent(intent)
        if (context !is Activity) start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        confirmShown = runCatching { context.startActivity(start) }.isSuccess
    }

    /** From [UpdateInstallReceiver] when the system installer gives up. */
    fun onInstallFailed(message: String) {
        sessionId = -1
        confirm = null
        settings.reconnectAfterUpdate.set(false)
        val current = _state.value
        _state.value = if (current is UpdateState.Installing) {
            UpdateState.Failed(message, current.manifest, current.apk)
        } else {
            UpdateState.Failed(message)
        }
    }

    private fun channelBases(channel: UpdateChannel) = if (channel == UpdateChannel.BETA) BETA_BASES else BASES

    fun changeChannel(channel: UpdateChannel) {
        if (_state.value.transferActive) {
            _hidden.value = false
            return
        }
        if (channel == settings.updateChannel.value) return
        settings.updateChannel.set(channel)
        checkNow()
    }

    private suspend fun fetchManifest(channel: UpdateChannel): UpdateManifest {
        val file = File(context.cacheDir, MANIFEST)
        fetch(MANIFEST, file, MANIFEST_TIMEOUT_MS, bases = channelBases(channel), throughServers = true) {}
        return json.decodeFromString(UpdateManifest.serializer(), file.readText())
    }

    private suspend fun download(apk: UpdateApk, channel: UpdateChannel, onProgress: (Float) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "LimCore.apk")
        fetch(apk.file, file, APK_TIMEOUT_MS, bases = channelBases(channel), throughServers = true) { done ->
            if (apk.size > 0) onProgress((done.toFloat() / apk.size).coerceIn(0f, 1f))
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        if (!sha256.equals(apk.sha256, ignoreCase = true)) {
            file.delete()
            throw IOException("Checksum mismatch")
        }
        return file
    }

    /**
     * Downloads [path] of the releases repository into [file]. With the VPN on it goes
     * through the core first: the app itself is excluded from the tunnel, and where only
     * whitelisted sites are reachable directly, GitHub is only reachable through the VPN.
     * With [throughServers] (the update itself) it then tries a temporary core through the
     * selected server and a few more from the list, the way delay tests do: where the site is
     * blocked, the update still arrives with the VPN off, and a server that leaves in Russia
     * doesn't end the search. Also used for the release folder's other files
     * ([RussianApps] list) and, with their own [bases], for other repositories ([Promo]).
     */
    suspend fun fetch(
        path: String,
        file: File,
        timeoutMs: Int,
        bases: List<String> = BASES,
        throughServers: Boolean = false,
        onBytes: (Long) -> Unit,
    ) {
        val ways = buildList<suspend () -> Unit> {
            if (Libcore.isRunning()) bases.forEach { base -> add { viaCore(base + path, file, timeoutMs, onBytes) } }
            bases.forEach { base -> add { runInterruptible { direct(base + path, file, onBytes) } } }
            if (throughServers) {
                for (profile in serversToTry()) bases.forEach { base -> add { viaServer(profile, base + path, file, timeoutMs, onBytes) } }
            }
        }
        var error: Exception? = null
        for (way in ways) {
            try {
                return way()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e
            }
        }
        throw error ?: IOException("no way to download")
    }

    private suspend fun viaCore(url: String, file: File, timeoutMs: Int, onBytes: (Long) -> Unit) = coroutineScope {
        val progress = launch {
            while (true) {
                onBytes(Libcore.downloadedBytes())
                delay(250)
            }
        }
        try {
            runInterruptible { Libcore.download(url, file.path, timeoutMs) }
        } finally {
            progress.cancel()
        }
        onBytes(file.length())
    }

    /** The selected server first, then the list's others, up to [SERVERS_TO_TRY]. */
    private fun serversToTry(): List<Profile> {
        val data = context.app.repository.data.value
        val selected = data.profiles.firstOrNull { it.id == data.selectedProfileId }
        return (listOfNotNull(selected) + data.profiles).distinctBy { it.id }.take(SERVERS_TO_TRY)
    }

    private suspend fun viaServer(profile: Profile, url: String, file: File, timeoutMs: Int, onBytes: (Long) -> Unit) = coroutineScope {
        CoreEnvironment.prepare(context)
        val config = XrayConfigBuilder.applyTweaks(
            XrayConfigBuilder.buildForDelayTest(profile),
            context.app.configTweaks(forDelayTest = true),
        )
        val progress = launch {
            while (true) {
                onBytes(Libcore.downloadedBytes())
                delay(250)
            }
        }
        try {
            runInterruptible { Libcore.downloadVia(config, url, file.path, timeoutMs) }
        } finally {
            progress.cancel()
        }
        onBytes(file.length())
    }

    private fun direct(url: String, file: File, onBytes: (Long) -> Unit) {
        get(url).use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    onBytes(done)
                }
            }
        }
    }

    private fun startInstall(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
        }
        val sessionId = installer.createSession(params)
        this.sessionId = sessionId
        if (_state.value !is UpdateState.Installing) {
            // Cancellation can arrive while Android allocates a session.
            this.sessionId = -1
            installer.abandonSession(sessionId)
            return
        }
        installer.openSession(sessionId).use { session ->
            session.openWrite("LimCore.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, UpdateInstallReceiver::class.java).setPackage(context.packageName)
            // Mutable: the installer adds the status and the confirmation intent.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            if (this.sessionId == sessionId && _state.value is UpdateState.Installing) {
                session.commit(PendingIntent.getBroadcast(context, sessionId, intent, flags).intentSender)
            }
        }
    }

    private fun get(url: String) = (URI(url).toURL().openConnection() as HttpURLConnection).run {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "LimCore/${BuildConfig.VERSION_NAME}")
        setRequestProperty("Cache-Control", "no-cache")
        if (responseCode !in 200..299) {
            disconnect()
            throw IOException("HTTP $responseCode")
        }
        inputStream
    }

    companion object {
        /** Release files on the site, the only place new versions go. */
        const val SITE = "https://limcore.cc/updates/android/"
        private const val MANIFEST = "update.json"
        internal val BASES = listOf(SITE)
        /** The beta channel's folder (tools/publish-release.sh --beta). */
        const val BETA_SITE = "https://limcore.cc/updates/android-beta/"
        internal val BETA_BASES = listOf(BETA_SITE)
        private const val MANIFEST_TIMEOUT_MS = 20_000
        private const val APK_TIMEOUT_MS = 5 * 60_000
        private const val SERVERS_TO_TRY = 4
        private val json = Json { ignoreUnknownKeys = true }
    }
}
