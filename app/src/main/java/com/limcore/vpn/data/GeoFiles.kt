package com.limcore.vpn.data

import android.content.Context
import com.limcore.vpn.BuildConfig
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.CoreEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Geo files of routing profiles (Happ's Geoipurl/Geositeurl): downloaded into
 * filesDir/geo/<profile id>, used instead of the bundled ones while that profile applies.
 */
object GeoFiles {
    const val GEOIP = "geoip.dat"
    const val GEOSITE = "geosite.dat"

    /** User-Agent choices for downloads (Happ's user-agent-geo-files names). */
    val USER_AGENTS = linkedMapOf(
        "chrome-android" to "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/139.0.0.0 Mobile Safari/537.36",
        "chrome-win" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/139.0.0.0 Safari/537.36",
        "safari-mac" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
            "Version/18.5 Safari/605.1.15",
        "safari-ios" to "Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1",
        "firefox" to "Mozilla/5.0 (X11; Linux x86_64; rv:142.0) Gecko/20100101 Firefox/142.0",
        "limcore" to "LimCore/${BuildConfig.VERSION_NAME}",
    )
    const val DEFAULT_USER_AGENT = "chrome-android"

    private const val MAX_SIZE = 64L * 1024 * 1024

    fun dir(context: Context, profileId: String) = File(File(context.filesDir, "geo"), profileId)

    /** Asset directory for [profile] if its files were downloaded, else null (bundled files). */
    fun assetDir(context: Context, profile: RoutingProfile?): File? {
        if (profile == null || !profile.hasGeoFiles) return null
        val dir = dir(context, profile.id)
        return dir.takeIf { File(it, GEOIP).exists() && File(it, GEOSITE).exists() }
    }

    fun isDownloaded(context: Context, profile: RoutingProfile) = assetDir(context, profile) != null

    /**
     * Downloads the profile's geo files; a file the profile doesn't set is copied from the
     * bundled data so the directory is complete. Throws on failure, keeping older files.
     */
    suspend fun download(context: Context, profile: RoutingProfile, userAgent: String) = withContext(Dispatchers.IO) {
        CoreEnvironment.prepare(context)
        val dir = dir(context, profile.id).apply { mkdirs() }
        val agent = USER_AGENTS[userAgent] ?: USER_AGENTS.getValue(DEFAULT_USER_AGENT)
        for ((name, url) in listOf(GEOIP to profile.geoipUrl, GEOSITE to profile.geositeUrl)) {
            val target = File(dir, name)
            if (url.isBlank()) {
                CoreEnvironment.bundledFile(context, name).copyTo(target, overwrite = true)
                continue
            }
            val tmp = File(dir, "$name.part")
            val connection = URI(url.trim()).toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 20_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("User-Agent", agent)
                val code = connection.responseCode
                check(code in 200..299) { "HTTP $code: $url" }
                connection.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            check(total <= MAX_SIZE) { "$name is too large" }
                            output.write(buffer, 0, read)
                        }
                        check(total > 0) { "$name is empty" }
                    }
                }
                check(tmp.renameTo(target)) { "can't save $name" }
            } finally {
                connection.disconnect()
                tmp.delete()
            }
        }
        AppLog.i("geo files of ${profile.name} downloaded")
    }

    fun delete(context: Context, profileId: String) {
        dir(context, profileId).deleteRecursively()
    }
}
