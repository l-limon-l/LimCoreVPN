package com.limcore.vpn.data

import android.content.Context
import com.limcore.vpn.app
import com.limcore.vpn.vpn.CoreEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import libcore.Libcore
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * Geo files of routing profiles (Happ's Geoipurl/Geositeurl): each profile downloads its own
 * into filesDir/geo/<profile id> with the User-Agent from Settings, through the running core
 * when connected (GitHub may be reachable only via the VPN), 3 minutes per file. The
 * [RoutingManager] checks them (they must parse as geo lists) and keeps their state.
 */
object GeoFiles {
    const val GEOIP = RoutingManager.GEOIP
    const val GEOSITE = RoutingManager.GEOSITE

    /** User-Agent choices for downloads (Happ's user-agent-geo-files names). */
    val USER_AGENTS get() = GeoUserAgents.all
    const val DEFAULT_USER_AGENT = GeoUserAgents.DEFAULT

    private const val MAX_SIZE = 64L * 1024 * 1024
    private const val TIMEOUT_MS = 3 * 60 * 1000

    fun dir(context: Context, profileId: String) = File(File(context.filesDir, "geo"), profileId)

    /**
     * Downloads [profile]'s geo files into [dir], geoip.dat then geosite.dat, each into a .part
     * file first; a file the profile doesn't set is copied from the bundled data so the folder is
     * complete. Throws on failure, keeping the older files.
     */
    suspend fun download(context: Context, profile: RoutingProfile, dir: File, userAgent: String, progress: (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            CoreEnvironment.prepare(context)
            val previous = context.app.routing.geoDir(profile.id)
            dir.mkdirs()
            val agent = USER_AGENTS[userAgent] ?: USER_AGENTS.getValue(DEFAULT_USER_AGENT)
            listOf(GEOIP to profile.geoipUrl, GEOSITE to profile.geositeUrl).forEachIndexed { index, (name, url) ->
                val target = File(dir, name)
                if (url.isBlank()) {
                    CoreEnvironment.bundledFile(context, name).copyTo(target, overwrite = true)
                    progress(50 * (index + 1))
                    return@forEachIndexed
                }
                // The last download's size stands in for the total.
                val expected = File(previous, name).length()
                val part = File(dir, "$name.part")
                val report = { bytes: Long -> progress(50 * index + if (expected > 0) (49 * bytes / expected).toInt().coerceIn(0, 49) else 0) }
                try {
                    fetch(url.trim(), part, agent, report)
                    if (part.length() <= 0) throw IOException("$name is empty")
                    replaceFile(part, target)
                } finally {
                    part.delete()
                }
                progress(50 * (index + 1))
            }
        }

    /** Through the running core first, then directly. */
    private suspend fun fetch(url: String, file: File, agent: String, onBytes: (Long) -> Unit) {
        val ways = buildList<suspend () -> Unit> {
            if (Libcore.isRunning()) add { viaCore(url, file, agent, onBytes) }
            add { runInterruptible { direct(url, file, agent, onBytes) } }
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
        throw error ?: IOException("no way to download $url")
    }

    private suspend fun viaCore(url: String, file: File, agent: String, onBytes: (Long) -> Unit) = coroutineScope {
        val ticker = launch {
            while (true) {
                onBytes(Libcore.downloadedBytes())
                delay(300)
            }
        }
        try {
            runInterruptible { Libcore.downloadAs(url, file.path, agent, TIMEOUT_MS) }
        } finally {
            ticker.cancel()
        }
    }

    private fun direct(url: String, file: File, agent: String, onBytes: (Long) -> Unit) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", agent)
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_SIZE) throw IOException("${file.name} is too large")
                        if (System.currentTimeMillis() > deadline) throw IOException("timed out")
                        output.write(buffer, 0, read)
                        onBytes(total)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
