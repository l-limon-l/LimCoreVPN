package com.limcore.vpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import com.limcore.vpn.tunnel.HevTunnel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Which apps use the VPN and how fast ("App traffic", opened from the home screen).
 *
 * hev-socks5-tunnel counts the bytes of every connection it carries (native/hev-flows,
 * hooked into the build copy of hev). This thread reads them, asks Android once per
 * connection which app owns it (the app's own address and port inside the tunnel and the
 * destination: ConnectivityManager.getConnectionOwnerUid, Android 10+, only for the
 * running VPN) and sums them per uid. Totals cover the current connection, server
 * switches included; a disconnect clears them. Apps that bypass the VPN never show up.
 */
object AppTraffic {
    /** Bytes of one app (uid) through the tunnel during the current connection. */
    data class AppUsage(
        val uid: Int,
        val download: Long,
        val upload: Long,
        /** Bytes per second over the last second. */
        val downloadRate: Long,
        val uploadRate: Long,
        /** Open connections right now. */
        val connections: Int,
    )

    enum class Availability {
        /** hev's tunnel runs (or will at the next connect). */
        READY,
        /** Xray's own TUN carries the traffic; it has no per-connection counters. */
        XRAY_TUN,
        /** Proxy-only mode: there is no tunnel at all. */
        PROXY_ONLY,
        /** getConnectionOwnerUid needs Android 10. */
        OLD_ANDROID,
    }

    /** Connections Android couldn't tie to an app (or ones that ended before it was asked). */
    const val UNKNOWN_UID = -1

    /** Longs per connection in [HevTunnel.flows]; the layout is in native/hev-flows/hev-flows.h. */
    private const val STRIDE = 10
    private const val WAIT_MS = 1000
    /** The quickest re-read after a new connection woke the wait. */
    private const val MIN_INTERVAL_MS = 200L
    private const val PUBLISH_MS = 1000L
    /** Lookups for a connection Android doesn't know (yet) before its bytes go to "unknown". */
    private const val LOOKUPS = 3

    private val appsState = MutableStateFlow<List<AppUsage>>(emptyList())
    val apps: StateFlow<List<AppUsage>> = appsState.asStateFlow()

    private val availabilityState = MutableStateFlow(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Availability.READY else Availability.OLD_ANDROID,
    )
    val availability: StateFlow<Availability> = availabilityState.asStateFlow()

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    private class Totals {
        var download = 0L
        var upload = 0L
        var windowDown = 0L
        var windowUp = 0L
        var downloadRate = 0L
        var uploadRate = 0L
    }

    private class FlowState {
        var uid = UNKNOWN_UID
        var resolved = false
        var lookups = 0
        var tx = 0L
        var rx = 0L
    }

    private val lock = Any()
    private val totals = HashMap<Int, Totals>()
    /** The reading thread; an older one that is still waiting in hev quits once it wakes. */
    private var worker: Thread? = null

    /** hev's tunnel is up: starts reading its connections (no-op if already reading). */
    fun start(context: Context) {
        if (!supported) return
        availabilityState.value = Availability.READY
        synchronized(lock) {
            if (worker?.isAlive == true) return
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            // An uncaught error on this thread would take the whole app (and the VPN) down.
            worker = Thread({ runCatching { loop(cm) }.onFailure { AppLog.e("app traffic", it) } }, "app-traffic").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                start()
            }
        }
    }

    /** The tunnel isn't hev's (Xray TUN, proxy only): nothing to count until it is again. */
    fun unavailable(reason: Availability) {
        stopWorker()
        if (supported) availabilityState.value = reason
        publishAll(clearRates = true)
    }

    /** The VPN is off: stop and forget this connection's totals. */
    fun clear() {
        stopWorker()
        synchronized(lock) { totals.clear() }
        appsState.value = emptyList()
        if (supported) availabilityState.value = Availability.READY
    }

    private fun stopWorker() {
        synchronized(lock) { worker = null }
    }

    private fun loop(cm: ConnectivityManager) {
        val flows = HashMap<Long, FlowState>()
        var lastPublish = SystemClock.elapsedRealtime()
        while (current()) {
            val started = SystemClock.elapsedRealtime()
            val data = runCatching { HevTunnel.flows(WAIT_MS) }.getOrElse { LongArray(0) }
            val seen = HashSet<Long>(data.size / STRIDE * 2)
            synchronized(lock) {
                // Checked under the lock: a clear() in between must not get bytes added back.
                if (worker !== Thread.currentThread()) return
                var i = 0
                while (i + STRIDE <= data.size) {
                    val id = data[i]
                    val meta = data[i + 1].toInt()
                    val closed = meta and (1 shl 9) != 0
                    val state = flows.getOrPut(id) { FlowState() }
                    if (!state.resolved) {
                        state.uid = owner(cm, data, i)
                        state.lookups++
                        state.resolved = state.uid != UNKNOWN_UID || state.lookups >= LOOKUPS || closed
                    }
                    // Bytes wait until the owner is known, then all go to it.
                    if (state.resolved) {
                        val tx = data[i + 8]
                        val rx = data[i + 9]
                        val up = (tx - state.tx).coerceAtLeast(0)
                        val down = (rx - state.rx).coerceAtLeast(0)
                        state.tx = tx
                        state.rx = rx
                        if (up > 0 || down > 0) {
                            val t = totals.getOrPut(state.uid) { Totals() }
                            t.upload += up
                            t.download += down
                            t.windowUp += up
                            t.windowDown += down
                        }
                    }
                    if (closed) flows.remove(id) else seen += id
                    i += STRIDE
                }
                // Connections gone without a last read (a tunnel restart) are dropped.
                flows.keys.retainAll(seen)
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastPublish >= PUBLISH_MS) {
                publish(flows, now - lastPublish)
                lastPublish = now
            }
            val pause = MIN_INTERVAL_MS - (SystemClock.elapsedRealtime() - started)
            if (pause > 0) runCatching { Thread.sleep(pause) }
        }
    }

    private fun current() = synchronized(lock) { worker === Thread.currentThread() }

    /** The uid that owns connection [i] of [data], or [UNKNOWN_UID]. */
    private fun owner(cm: ConnectivityManager, data: LongArray, i: Int): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return UNKNOWN_UID
        val meta = data[i + 1].toInt()
        val proto = when (meta and 0xff) {
            6 -> OsConstants.IPPROTO_TCP
            17 -> OsConstants.IPPROTO_UDP
            else -> return UNKNOWN_UID
        }
        val v6 = meta and (1 shl 8) != 0
        return runCatching {
            val local = InetSocketAddress(address(data[i + 2], data[i + 3], v6), data[i + 4].toInt())
            val remote = InetSocketAddress(address(data[i + 5], data[i + 6], v6), data[i + 7].toInt())
            cm.getConnectionOwnerUid(proto, local, remote)
        }.getOrDefault(Process.INVALID_UID).takeIf { it >= 0 } ?: UNKNOWN_UID
    }

    private fun address(hi: Long, lo: Long, v6: Boolean): InetAddress {
        val bytes = ByteArray(16)
        for (b in 0 until 8) {
            bytes[b] = (hi ushr (56 - 8 * b)).toByte()
            bytes[8 + b] = (lo ushr (56 - 8 * b)).toByte()
        }
        return InetAddress.getByAddress(if (v6) bytes else bytes.copyOfRange(12, 16))
    }

    private fun publish(flows: Map<Long, FlowState>, elapsedMs: Long) {
        val open = HashMap<Int, Int>()
        synchronized(lock) {
            flows.values.forEach { if (it.resolved) open.merge(it.uid, 1, Int::plus) }
            totals.values.forEach {
                it.downloadRate = it.windowDown * 1000 / elapsedMs.coerceAtLeast(1)
                it.uploadRate = it.windowUp * 1000 / elapsedMs.coerceAtLeast(1)
                it.windowDown = 0
                it.windowUp = 0
            }
        }
        publishAll(clearRates = false, open)
    }

    private fun publishAll(clearRates: Boolean, open: Map<Int, Int> = emptyMap()) {
        appsState.value = synchronized(lock) {
            totals.map { (uid, t) ->
                if (clearRates) {
                    t.downloadRate = 0
                    t.uploadRate = 0
                }
                AppUsage(uid, t.download, t.upload, t.downloadRate, t.uploadRate, open[uid] ?: 0)
            }
        }
    }
}
