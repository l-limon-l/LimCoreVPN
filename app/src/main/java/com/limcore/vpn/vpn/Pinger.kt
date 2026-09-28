package com.limcore.vpn.vpn

import android.content.Context
import com.limcore.vpn.app
import com.limcore.vpn.configTweaks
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
import libcore.Libcore
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

object Pinger {
    const val FAILED = -1L

    /** Parallel tests per balancer; proxy tests each run a full Xray instance. */
    private const val MEMBER_PARALLELISM = 4

    /**
     * Delay of a profile using the method chosen in Settings. Proxy methods time HTTP
     * requests made through the profile's own config (routing and DNS included), like
     * Happ/v2rayNG; TCP and ICMP measure the path to the server itself. For a balancer
     * ("Auto select") it is the best delay among the servers the balancer chooses from.
     * Returns ms or [FAILED].
     */
    suspend fun delay(context: Context, profile: Profile): Long = withContext(Dispatchers.IO) {
        CoreEnvironment.prepare(context)
        val members = runCatching { XrayConfigBuilder.balancerMembers(profile) }.getOrDefault(emptyList())
        if (members.isEmpty()) return@withContext measure(context, profile, null, profile.name)

        val limit = Semaphore(MEMBER_PARALLELISM)
        val results = coroutineScope {
            members.map { member ->
                async { limit.withPermit { measure(context, profile, member, "${profile.name} / $member") } }
            }.awaitAll()
        }
        results.filter { it != FAILED }.minOrNull() ?: FAILED
    }

    private fun measure(context: Context, profile: Profile, member: String?, label: String): Long {
        val settings = context.app.settings
        val timeoutMs = settings.pingTimeoutSeconds.value * 1000
        val type = settings.pingType.value
        return try {
            when (type) {
                PingType.PROXY_GET, PingType.PROXY_HEAD -> {
                    val config = XrayConfigBuilder.applyTweaks(
                        XrayConfigBuilder.buildForDelayTest(profile, member),
                        context.app.configTweaks(forDelayTest = true),
                    )
                    val method = if (type == PingType.PROXY_HEAD) "HEAD" else "GET"
                    Libcore.measureDelay(config, settings.pingUrl.value, timeoutMs, method, settings.pingMode.value.libcoreMode)
                }
                PingType.TCP, PingType.ICMP -> {
                    val (host, port) = XrayConfigBuilder.serverOf(profile, member) ?: error("no server address")
                    if (type == PingType.TCP) tcp(host, port, timeoutMs) else icmp(host, timeoutMs)
                }
            }.also { AppLog.i("delay ($type) $label: $it ms") }
        } catch (e: Exception) {
            AppLog.e("delay test ($type) $label", e)
            FAILED
        }
    }

    /** TCP handshake time with the server, DNS lookup excluded. */
    private fun tcp(host: String, port: Int, timeoutMs: Int): Long {
        val address = InetAddress.getByName(host)
        Socket().use { socket ->
            val start = System.nanoTime()
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            return (System.nanoTime() - start) / 1_000_000
        }
    }

    /** One ICMP echo via the system ping tool (apps can't open raw sockets). */
    private fun icmp(host: String, timeoutMs: Int): Long {
        val seconds = ((timeoutMs + 999) / 1000).coerceAtLeast(1)
        val process = ProcessBuilder("ping", "-c", "1", "-W", seconds.toString(), host).redirectErrorStream(true).start()
        try {
            if (!process.waitFor(timeoutMs + 1000L, TimeUnit.MILLISECONDS)) error("ping timed out")
            val output = process.inputStream.bufferedReader().readText()
            val time = Regex("""time[=<]([\d.]+) ?ms""").find(output)?.groupValues?.get(1)?.toDoubleOrNull()
                ?: error(output.lines().lastOrNull { it.isNotBlank() } ?: "no reply")
            return time.toLong().coerceAtLeast(1)
        } finally {
            process.destroy()
        }
    }
}
