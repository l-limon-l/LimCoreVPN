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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.LocalDate

/**
 * Which apps use the VPN and how fast ("App traffic", opened from the home screen).
 *
 * hev-socks5-tunnel counts the bytes of every connection it carries (native/hev-flows,
 * hooked into the build copy of hev). This thread reads them, asks Android once per
 * connection which app owns it (the app's own address and port inside the tunnel and the
 * destination: ConnectivityManager.getConnectionOwnerUid, Android 10+, only for the
 * running VPN) and sums them per uid. Session totals cover the last connection, server
 * switches included, and stay after a disconnect until the next connect; per-day totals
 * (filesDir/app-traffic.json, the last [KEEP_DAYS] days plus all time) feed the screen's
 * Today / Month / All time, also while the VPN is off. Apps that bypass the VPN never show up.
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
        load(context)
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

    /** The VPN is off: stop counting; the last connection's totals stay on screen. */
    fun stop() {
        stopWorker()
        publishAll(clearRates = true)
        saveHistory(force = true)
        if (supported) availabilityState.value = Availability.READY
    }

    /** A new connection (not a server switch) starts its totals from zero. */
    fun newConnection() {
        synchronized(lock) { totals.clear() }
        appsState.value = emptyList()
    }

    // ---- Per-day history: the screen's Today / Month / All time ----

    enum class Period { CONNECTION, TODAY, MONTH, ALL }

    /** Days kept in the file; a month needs at most 31. */
    private const val KEEP_DAYS = 62
    private const val SAVE_MS = 60_000L

    private var historyFile: File? = null
    /** "yyyy-MM-dd" → uid → [download, upload]. */
    private val days = HashMap<String, HashMap<Int, LongArray>>()
    private val allTime = HashMap<Int, LongArray>()
    private var dirty = false
    private var lastSave = 0L
    private val historyVersion = MutableStateFlow(0L)

    /** Changes whenever the history does; the screen recomputes [usage] on it. */
    val historyChanges: StateFlow<Long> = historyVersion.asStateFlow()

    /** Reads filesDir/app-traffic.json once (the screen and the service both call it). */
    fun load(context: Context) {
        synchronized(lock) {
            if (historyFile != null) return
            val file = File(context.applicationContext.filesDir, "app-traffic.json")
            historyFile = file
            runCatching {
                if (!file.exists()) return@runCatching
                val json = JSONObject(file.readText())
                json.optJSONObject("days")?.let { d ->
                    d.keys().forEach { day -> days[day] = readUids(d.getJSONObject(day)) }
                }
                json.optJSONObject("all")?.let { allTime.putAll(readUids(it)) }
            }.onFailure { AppLog.e("app traffic history", it) }
        }
        historyVersion.value++
    }

    /** Totals of [period] (not [Period.CONNECTION], which is [apps]); no speeds. */
    fun usage(period: Period): List<AppUsage> = synchronized(lock) {
        val today = LocalDate.now()
        val sums = HashMap<Int, LongArray>()
        fun add(map: Map<Int, LongArray>) = map.forEach { (uid, v) ->
            val s = sums.getOrPut(uid) { LongArray(2) }
            s[0] += v[0]
            s[1] += v[1]
        }
        when (period) {
            Period.CONNECTION -> Unit
            Period.TODAY -> days[today.toString()]?.let(::add)
            Period.MONTH -> days.forEach { (day, map) ->
                val date = runCatching { LocalDate.parse(day) }.getOrNull()
                if (date != null && date.year == today.year && date.month == today.month) add(map)
            }
            Period.ALL -> add(allTime)
        }
        sums.map { (uid, v) -> AppUsage(uid, v[0], v[1], 0, 0, 0) }
    }

    /** Forgets the history (and the last connection's totals). */
    fun resetHistory() {
        synchronized(lock) {
            days.clear()
            allTime.clear()
            totals.clear()
            dirty = true
        }
        appsState.value = emptyList()
        saveHistory(force = true)
        historyVersion.value++
    }

    private fun readUids(json: JSONObject): HashMap<Int, LongArray> {
        val map = HashMap<Int, LongArray>()
        json.keys().forEach { key ->
            val uid = key.toIntOrNull() ?: return@forEach
            val v = json.getJSONArray(key)
            map[uid] = longArrayOf(v.getLong(0), v.getLong(1))
        }
        return map
    }

    /** Under [lock]. */
    private fun record(uid: Int, down: Long, up: Long) {
        for (map in listOf(days.getOrPut(LocalDate.now().toString()) { HashMap() }, allTime)) {
            val v = map.getOrPut(uid) { LongArray(2) }
            v[0] += down
            v[1] += up
        }
        dirty = true
    }

    private fun saveHistory(force: Boolean) {
        val text: String
        val file: File
        synchronized(lock) {
            file = historyFile ?: return
            val now = SystemClock.elapsedRealtime()
            if (!dirty || (!force && now - lastSave < SAVE_MS)) return
            val oldest = LocalDate.now().minusDays(KEEP_DAYS.toLong()).toString()
            days.keys.removeAll { it < oldest }
            fun uids(map: Map<Int, LongArray>) = JSONObject().apply {
                map.forEach { (uid, v) -> put(uid.toString(), JSONArray().put(v[0]).put(v[1])) }
            }
            text = JSONObject()
                .put("days", JSONObject().apply { days.forEach { (day, map) -> put(day, uids(map)) } })
                .put("all", uids(allTime))
                .toString()
            dirty = false
            lastSave = now
        }
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }.onFailure { AppLog.e("app traffic history save", it) }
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
                            record(state.uid, down, up)
                        }
                    }
                    if (closed) flows.remove(id) else seen += id
                    i += STRIDE
                }
                // Connections gone without a last read (a tunnel restart) are dropped.
                flows.keys.retainAll(seen)
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastPublish >= PUBLISH_MS && current()) {
                publish(flows, now - lastPublish)
                lastPublish = now
                if (synchronized(lock) { dirty }) historyVersion.value++
                saveHistory(force = false)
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
