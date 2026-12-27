package com.limcore.vpn.vpn

import android.content.Context
import android.os.SystemClock
import com.limcore.vpn.app
import com.limcore.vpn.configTweaks
import com.limcore.vpn.data.PingType
import com.limcore.vpn.data.Profile
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import libcore.Libcore
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Pinger {
    const val FAILED = -1L

    /**
     * Tests block in native code, so they run on their own small pool: they must never
     * occupy Dispatchers.IO, which subscription downloads and connecting also need.
     */
    internal const val PARALLELISM = 10
    private val executor = Executors.newFixedThreadPool(PARALLELISM + 1) { worker ->
        // Ten simultaneous handshakes must leave the app's input/render threads runnable.
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            worker.run()
        }, "delay-test").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    /** Background scope for test calls that outlive a caller that stopped waiting. */
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** A test holds one while it actually runs on the pool; the rest wait their turn. */
    private val permits = Semaphore(PARALLELISM)
    // Balancers can fan out to 16 HTTP requests each. Ordinary GETs use the
    // same bounded pool as HEAD, with a separate thread for interactive tests.
    private val balancerPermits = Semaphore(3)
    // A swipe must not sit behind an automatic subscription sweep.
    private val interactivePermits = Semaphore(1)

    /**
     * Delay of a profile using the method chosen in Settings. Proxy methods time HTTP
     * requests made through the profile's proxy outbounds; TCP and ICMP measure the path to the server itself. For a balancer
     * ("Auto select") it is the best delay among the servers the balancer chooses from.
     * Returns ms or [FAILED].
     */
    suspend fun delay(context: Context, profile: Profile, interactive: Boolean = false): Long {
        val members = if (!profile.isBalancer) emptyList() else withContext(Dispatchers.Default) {
            runCatching { XrayConfigBuilder.balancerMembers(profile) }.getOrDefault(emptyList())
        }
        val type = context.app.settings.pingType.value
        // One core and deadline for the whole balancer, not one queue slot per member.
        if (type == PingType.PROXY_GET || type == PingType.PROXY_HEAD) {
            return measureWithDeadline(context, profile, null, type, members, interactive)
        }
        if (members.isEmpty()) return measureWithDeadline(context, profile, null, type, interactive = interactive)
        val results = coroutineScope {
            members.mapIndexed { index, member ->
                async { measureWithDeadline(context, profile, member, type, interactive = interactive && index == 0) }
            }.awaitAll()
        }
        return results.filter { it != FAILED }.minOrNull() ?: FAILED
    }

    /**
     * Runs one test on the pool and gives up waiting after the probe timeout
     * (plus start-up slack), so a stuck native call can never leave a spinner forever.
     * The deadline counts from when the test gets a thread: when a whole subscription is
     * tested at once, the ones still queued behind slow servers used to time out unrun.
     */
    suspend fun probe(context: Context, profile: Profile): Long =
        measureWithDeadline(context, profile, null, PingType.PROXY_GET)

    private suspend fun measureWithDeadline(context: Context, profile: Profile, member: String?, type: PingType, members: List<String> = emptyList(), interactive: Boolean = false): Long {
        val label = if (member == null) "server" else "balancer member"
        val deadline = context.app.settings.pingTimeoutSeconds.value * 1_000L + 5_000L
        val slots = if (interactive) interactivePermits else permits
        val queuedAt = SystemClock.elapsedRealtime()
        val groupSlots = if (!interactive && members.isNotEmpty()) balancerPermits else null
        groupSlots?.acquire()
        try {
            slots.acquire()
        } catch (e: Throwable) {
            groupSlots?.release()
            throw e
        }
        // Released when the native call returns, not when the caller stops waiting, so a
        // stuck call keeps its thread counted.
        val test = scope.async {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                // TCP/ICMP don't use the core or the bundled geo databases. In particular a
                // TCP sweep shouldn't copy tens of MB before the first handshake.
                if (type == PingType.PROXY_GET || type == PingType.PROXY_HEAD) CoreEnvironment.prepare(context)
                val result = measure(context, profile, member, type, members)
                val workMs = SystemClock.elapsedRealtime() - startedAt
                // Fast TCP sweeps used to write three synchronous log lines per server.
                if (interactive || workMs >= 1000 || members.isNotEmpty() || result == FAILED) {
                    AppLog.i("delay ($type) $label: $result ms, queued ${startedAt - queuedAt} ms, work $workMs ms, members ${members.size.coerceAtLeast(1)}")
                }
                result
            } catch (e: Throwable) {
                // Refused connections are common during bulk checks. Avoid a stack trace per node.
                AppLog.e("delay ($type) $label: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(400)}")
                FAILED
            } finally {
                slots.release()
                groupSlots?.release()
            }
        }
        return withTimeoutOrNull(deadline) { test.await() } ?: FAILED.also {
            AppLog.e("delay test $label: no result after $deadline ms")
        }
    }

    private fun measure(context: Context, profile: Profile, member: String?, type: PingType, members: List<String>): Long {
        val settings = context.app.settings
        val timeoutMs = settings.pingTimeoutSeconds.value * 1000
        return when (type) {
            PingType.PROXY_GET, PingType.PROXY_HEAD -> {
                val config = XrayConfigBuilder.applyTweaks(
                    XrayConfigBuilder.buildForDelayTest(profile, member),
                    context.app.configTweaks(forDelayTest = true),
                )
                val method = if (type == PingType.PROXY_HEAD) "HEAD" else "GET"
                if (members.isEmpty()) {
                    Libcore.measureDelay(config, settings.pingUrl.value, timeoutMs, method, settings.pingMode.value.libcoreMode)
                } else {
                    Libcore.measureDelayGroup(config, settings.pingUrl.value, timeoutMs, method, settings.pingMode.value.libcoreMode, Json.encodeToString(members))
                }
            }
            PingType.TCP, PingType.ICMP -> {
                val (host, port, udpOnly) = XrayConfigBuilder.pingTarget(profile, member) ?: error("no server address")
                // Hysteria2 and WireGuard servers listen on UDP only: a TCP handshake would always fail.
                if (type == PingType.TCP && !udpOnly) tcp(host, port, timeoutMs) else icmp(host, timeoutMs)
            }
        }
    }

    /** TCP handshake time with the server, DNS lookup excluded. */
    private fun tcp(host: String, port: Int, timeoutMs: Int): Long {
        val address = InetAddress.getByName(host)
        Socket().use { socket ->
            val start = System.nanoTime()
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            return ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1)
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
