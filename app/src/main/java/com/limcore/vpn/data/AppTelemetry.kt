package com.limcore.vpn.data

import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import com.limcore.vpn.BuildConfig
import com.limcore.vpn.readNBytesCompat
import com.limcore.vpn.telemetry.ClientInfo
import com.limcore.vpn.telemetry.Telemetry
import com.limcore.vpn.telemetry.TelemetryTransport
import libcore.Libcore
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

/**
 * [Telemetry] for the Android app. Requests go through the running core when the VPN is up
 * (the app itself is excluded from the tunnel, and the worker may be reachable only through it),
 * else straight out.
 */
fun AppTelemetry(context: Context, settings: AppSettings) = Telemetry(
    settings = settings,
    transport = AndroidTransport,
    queueFile = File(context.filesDir, "telemetry-queue.json"),
    // A fork built from the public source (no LimCore signing key) reports nothing to LimCore.
    endpoint = if (BuildConfig.OFFICIAL) Telemetry.ENDPOINT else "",
    info = {
        ClientInfo(
            platform = "android",
            version = BuildConfig.VERSION_NAME,
            os = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            arch = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            lang = settings.language.value.tag ?: Locale.getDefault().language,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            country = deviceCountry(context),
        )
    },
)

private object AndroidTransport : TelemetryTransport {
    private const val TIMEOUT_MS = 20_000

    override fun post(url: String, json: String): Pair<Int, String> {
        if (runCatching { Libcore.isRunning() }.getOrDefault(false)) {
            return try {
                200 to Libcore.post(url, "application/json", json, TIMEOUT_MS)
            } catch (error: Exception) {
                val status = Regex("^HTTP (\\d{3})$").find(error.message.orEmpty())?.groupValues?.get(1)?.toInt()
                status?.let { it to "" } ?: throw error
            }
        }
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            // A connection for each request: a blocked network counts bytes per connection.
            connection.setRequestProperty("Connection", "close")
            connection.setRequestProperty("User-Agent", "LimCore/${BuildConfig.VERSION_NAME}")
            connection.outputStream.use { it.write(json.toByteArray()) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            status to (stream?.use { it.readNBytesCompat(64 * 1024).decodeToString() } ?: "")
        } finally {
            connection.disconnect()
        }
    }
}

/** The SIM's country, else the mobile network's ("" without either): neither depends on the VPN. */
private fun deviceCountry(context: Context): String = runCatching {
    val telephony = context.getSystemService(TelephonyManager::class.java) ?: return ""
    telephony.simCountryIso.orEmpty().ifEmpty { telephony.networkCountryIso.orEmpty() }
}.getOrDefault("").takeIf { it.length == 2 }.orEmpty()
