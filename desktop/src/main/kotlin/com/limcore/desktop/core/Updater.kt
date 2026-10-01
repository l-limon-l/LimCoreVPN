package com.limcore.desktop.core

import com.limcore.desktop.DesktopApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/** update.json of the public Windows releases repository. */
@Serializable
data class WindowsRelease(
    val version: String,
    val date: String = "",
    /** Release notes by language ("ru", "en"). */
    val notes: Map<String, String> = emptyMap(),
    /** The installer, a file next to update.json. */
    val file: String,
    val size: Long = 0,
    val sha256: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: WindowsRelease) : UpdateState
    data class Downloading(val release: WindowsRelease, val progress: Float) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Updates from github.com/l-limon-l/LimCore-Desktop, the way the Android app does from
 * LimCore-Android: reads update.json, downloads the installer, checks its SHA-256 and runs it.
 */
object Updater {
    const val REPOSITORY = "l-limon-l/LimCore-Desktop"
    const val PAGE = "https://github.com/$REPOSITORY"

    /** Parallel connections for the installer, and the size worth splitting from. */
    private const val PARTS = 4
    private const val PARALLEL_FROM = 4L * 1024 * 1024

    /** raw.githubusercontent.com is blocked by some providers; github.com/…/raw redirects to it. */
    private val BASES = listOf("https://raw.githubusercontent.com/$REPOSITORY/main/", "https://github.com/$REPOSITORY/raw/main/")

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun check() = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Checking
        _state.value = try {
            val release = json.decodeFromString(WindowsRelease.serializer(), fetch("update.json").toString(Charsets.UTF_8))
            if (newer(release.version, DesktopApp.APP_VERSION)) UpdateState.Available(release) else UpdateState.UpToDate
        } catch (e: Exception) {
            AppLog.e("update check", e, AppLog.Tag.INIT)
            UpdateState.Failed(e.message ?: e.toString())
        }
    }

    /** Downloads the installer, checks it and starts it; true when it runs (the app should quit). */
    suspend fun install(release: WindowsRelease): Boolean = withContext(Dispatchers.IO) {
        try {
            _state.value = UpdateState.Downloading(release, 0f)
            val report = { done: Long -> if (release.size > 0) _state.value = UpdateState.Downloading(release, done.toFloat() / release.size) }
            // Several connections at once: GitHub often limits each one, not the total.
            val bytes = runCatching { fetchInParts(release.file, release.size, report) }
                .onFailure { AppLog.i("parallel download failed (${it.message}), one connection instead", AppLog.Tag.INIT) }
                .getOrNull() ?: fetch(release.file, report)
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(actual.equals(release.sha256, ignoreCase = true)) { "checksum mismatch" }
            val file = File(System.getProperty("java.io.tmpdir"), release.file.substringAfterLast('/'))
            file.writeBytes(bytes)
            AppLog.i("update ${release.version} downloaded, starting the installer", AppLog.Tag.INIT)
            // Inno Setup asks for administrator rights once, closes this app, updates the service
            // and starts LimCore again when it's done.
            ProcessBuilder(file.absolutePath, "/SILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/CLOSEAPPLICATIONS").start()
            true
        } catch (e: Exception) {
            AppLog.e("update", e, AppLog.Tag.INIT)
            _state.value = UpdateState.Failed(e.message ?: e.toString())
            false
        }
    }

    /**
     * Downloads [size] bytes of [name] as [PARTS] byte ranges in parallel. Fails (and the caller
     * falls back to one connection) if a source ignores ranges or a part comes up short.
     */
    private suspend fun fetchInParts(name: String, size: Long, progress: (Long) -> Unit): ByteArray = kotlinx.coroutines.coroutineScope {
        check(size >= PARALLEL_FROM) { "small file" }
        val result = ByteArray(Math.toIntExact(size))
        val done = java.util.concurrent.atomic.AtomicLong()
        val part = (size + PARTS - 1) / PARTS
        var last: Exception? = null
        for (base in BASES) {
            try {
                (0 until PARTS).map { i ->
                    val from = i * part
                    val to = minOf(size, from + part) - 1
                    async(Dispatchers.IO) {
                        val connection = URI(base + name).toURL().openConnection() as HttpURLConnection
                        connection.connectTimeout = 15_000
                        connection.readTimeout = 60_000
                        connection.setRequestProperty("User-Agent", "LimCore/${DesktopApp.APP_VERSION}")
                        connection.setRequestProperty("Range", "bytes=$from-$to")
                        try {
                            check(connection.responseCode == 206) { "no ranges (HTTP ${connection.responseCode})" }
                            connection.inputStream.use { input ->
                                var at = from.toInt()
                                val end = to.toInt() + 1
                                while (at < end) {
                                    val n = input.read(result, at, end - at)
                                    if (n < 0) break
                                    at += n
                                    progress(done.addAndGet(n.toLong()))
                                }
                                check(at == end) { "part ${i + 1} ended early" }
                            }
                        } finally {
                            connection.disconnect()
                        }
                    }
                }.awaitAll()
                return@coroutineScope result
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                last = e
                done.set(0)
            }
        }
        throw last ?: IllegalStateException("no source")
    }

    private fun fetch(name: String, progress: (Long) -> Unit = {}): ByteArray {
        var last: Exception? = null
        for (base in BASES) {
            try {
                val connection = URI(base + name).toURL().openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("User-Agent", "LimCore/${DesktopApp.APP_VERSION}")
                try {
                    check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
                    return connection.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            total += n
                            progress(total)
                        }
                        out.toByteArray()
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("no source")
    }

    /** "1.2.10" > "1.2.9". */
    fun newer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
