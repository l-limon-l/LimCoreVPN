package com.limcore.desktop.core

import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.PingType
import com.limcore.vpn.data.Profile
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Delay tests, as on Android: through the server (proxy GET/HEAD), TCP handshake or ICMP. */
class Pinger(private val settings: AppSettings, private val options: ConnectionOptions) {

    /** Temporary cores are heavy; a handful at a time is plenty. */
    private val parallel = Semaphore(8)

    /** Delay of [profile] in ms (best balancer member for "auto select" configs) or [FAILED]. */
    suspend fun delay(profile: Profile): Long {
        val members = runCatching { XrayConfigBuilder.balancerMembers(profile) }.getOrDefault(emptyList())
        val results = coroutineScope {
            members.ifEmpty { listOf(null) }.map { member -> async { parallel.withPermit { measure(profile, member) } } }.awaitAll()
        }
        return results.filter { it != FAILED }.minOrNull() ?: FAILED
    }

    private suspend fun measure(profile: Profile, member: String?): Long {
        val label = if (member == null) profile.name else "${profile.name} / $member"
        val timeoutMs = settings.pingTimeoutSeconds.value * 1000
        val type = settings.pingType.value
        return try {
            when (type) {
                PingType.PROXY_GET, PingType.PROXY_HEAD -> {
                    val config = XrayConfigBuilder.applyTweaks(
                        XrayConfigBuilder.buildForDelayTest(profile, member),
                        options.configTweaks(forDelayTest = true),
                    )
                    val method = if (type == PingType.PROXY_HEAD) "HEAD" else "GET"
                    CoreClient.delay(config, settings.pingUrl.value, timeoutMs, method, settings.pingMode.value.libcoreMode)
                }
                PingType.TCP, PingType.ICMP -> withContext(Dispatchers.IO) {
                    val (host, port) = XrayConfigBuilder.serverOf(profile, member) ?: error("no server address")
                    if (type == PingType.TCP) tcp(host, port, timeoutMs) else icmp(host, timeoutMs)
                }
            }.also { AppLog.i("$type $label: $it ms", AppLog.Tag.PING) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLog.e("$type $label", e, AppLog.Tag.PING)
            FAILED
        }
    }

    private fun tcp(host: String, port: Int, timeoutMs: Int): Long {
        val address = InetAddress.getByName(host)
        Socket().use { socket ->
            val start = System.nanoTime()
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            return (System.nanoTime() - start) / 1_000_000
        }
    }

    /** One echo via Windows' ping.exe ("время=12мс" / "time=12ms", "<1ms"). */
    private fun icmp(host: String, timeoutMs: Int): Long {
        val process = ProcessBuilder("ping", "-n", "1", "-w", timeoutMs.toString(), host).redirectErrorStream(true).start()
        try {
            if (!process.waitFor(timeoutMs + 2000L, TimeUnit.MILLISECONDS)) error("ping timed out")
            val output = process.inputStream.readBytes().toString(charset("CP866"))
            val time = Regex("""[=<]\s?(\d+)\s?(ms|мс)""").find(output)?.groupValues?.get(1)?.toLongOrNull()
                ?: error(output.lines().lastOrNull { it.isNotBlank() }?.trim() ?: "no reply")
            return time.coerceAtLeast(1)
        } finally {
            process.destroy()
        }
    }

    companion object {
        const val FAILED = -1L
    }
}
