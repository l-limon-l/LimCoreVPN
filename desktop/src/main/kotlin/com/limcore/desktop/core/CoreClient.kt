package com.limcore.desktop.core

import com.limcore.desktop.AppPaths
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.BufferedWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class CoreException(message: String) : Exception(message)

/** Traffic counters of the running core, in bytes since it started. */
data class CoreStats(val running: Boolean, val uplink: Long, val downlink: Long, val outbounds: Map<String, Long>)

/**
 * The native core (limcore-core.exe: Xray-core via native/libcore). Two ways to reach it:
 * - the LimCore service ([ServicePipe]), which runs as SYSTEM and so can set up a TUN
 *   without the app having administrator rights (as Happ's happd does);
 * - otherwise a child process driven over stdin/stdout with one JSON object per line,
 *   started on first use and restarted if it dies; it exits when the app closes its stdin.
 */
object CoreClient {
    /** Requests go to the LimCore service instead of a child process. */
    @Volatile
    var viaService: Boolean = false
        private set

    /** Switches to (or away from) the service; a running child process is ended. */
    fun useService(enabled: Boolean) {
        if (enabled == viaService) return
        if (enabled) shutdown()
        viaService = enabled
        AppLog.i(if (enabled) "using the LimCore service" else "using a child process", AppLog.Tag.CORE)
    }

    /** Where the running core writes Xray's logs (the service has its own folder). */
    val logsDir: java.io.File get() = if (viaService) ServicePipe.logsDir else AppPaths.logsDir

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
    private var process: Process? = null
    private var writer: BufferedWriter? = null

    @Volatile
    var xrayVersion: String = ""
        private set

    @Synchronized
    private fun ensureStarted(): BufferedWriter {
        process?.takeIf { it.isAlive }?.let { return writer!! }
        val exe = AppPaths.coreExe
        if (!exe.exists()) throw CoreException("${exe.absolutePath} not found")
        val p = ProcessBuilder(exe.absolutePath)
            .directory(AppPaths.coreDir)
            .redirectError(ProcessBuilder.Redirect.appendTo(java.io.File(AppPaths.logsDir, "core-console.log")))
            .start()
        process = p
        writer = p.outputStream.bufferedWriter(Charsets.UTF_8)
        thread(name = "core-reader", isDaemon = true) { readLoop(p) }
        AppLog.i("core process started (pid ${p.pid()})", AppLog.Tag.CORE)
        return writer!!
    }

    private fun readLoop(p: Process) {
        val json = Json { ignoreUnknownKeys = true }
        try {
            p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@forEachLine
                val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: return@forEachLine
                val deferred = pending.remove(id) ?: return@forEachLine
                val error = (obj["error"] as? JsonPrimitive)?.contentOrNull
                if (error != null) deferred.completeExceptionally(CoreException(error)) else deferred.complete(obj["result"] ?: JsonObject(emptyMap()))
            }
        } catch (_: Exception) {
        }
        AppLog.i("core process exited (${runCatching { p.waitFor() }.getOrNull()})", AppLog.Tag.CORE)
        // Everything still waiting belongs to the dead process.
        pending.keys.toList().forEach { id -> pending.remove(id)?.completeExceptionally(CoreException("core exited")) }
    }

    private suspend fun call(method: String, timeoutMs: Long = 30_000, params: JsonObjectBuilder.() -> Unit = {}): JsonElement {
        if (viaService) {
            val request = buildJsonObject {
                put("id", nextId.getAndIncrement())
                put("method", method)
                params()
            }.toString()
            val line = withTimeout(timeoutMs) { withContext(Dispatchers.IO) { ServicePipe.exchange(request) } }
            val obj = Json.parseToJsonElement(line).jsonObject
            (obj["error"] as? JsonPrimitive)?.contentOrNull?.let { throw CoreException(it) }
            return obj["result"] ?: JsonObject(emptyMap())
        }
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        val request = buildJsonObject {
            put("id", id)
            put("method", method)
            params()
        }.toString()
        withContext(Dispatchers.IO) {
            synchronized(this@CoreClient) {
                val w = ensureStarted()
                w.write(request)
                w.write("\n")
                w.flush()
            }
        }
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } finally {
            pending.remove(id)
        }
    }

    suspend fun setup(assetDir: String) {
        call("setup") { put("assetDir", assetDir) }
        xrayVersion = (call("version").jsonObject["xray"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    suspend fun start(config: String) {
        call("start", timeoutMs = 60_000) { put("config", config) }
    }

    suspend fun stop() {
        if (!viaService && process?.isAlive != true) return
        call("stop")
    }

    suspend fun check(config: String) {
        call("check") { put("config", config) }
    }

    suspend fun stats(tags: Collection<String>): CoreStats {
        val result = call("stats") { putJsonArray("tags") { tags.forEach { add(JsonPrimitive(it)) } } }.jsonObject
        fun long(name: String) = (result[name] as? JsonPrimitive)?.longOrNull ?: 0
        val outbounds = (result["outbounds"] as? JsonObject).orEmpty().mapValues { (_, v) -> (v as? JsonPrimitive)?.longOrNull ?: 0 }
        return CoreStats((result["running"] as? JsonPrimitive)?.contentOrNull == "true", long("uplink"), long("downlink"), outbounds)
    }

    /** Delay in ms of HTTP requests to [url] through a temporary core running [config]. */
    suspend fun delay(config: String, url: String, timeoutMs: Int, httpMethod: String, mode: Int): Long {
        val result = call("delay", timeoutMs = timeoutMs * 2L + 10_000) {
            put("config", config)
            put("url", url)
            put("timeoutMs", timeoutMs)
            put("httpMethod", httpMethod)
            put("mode", mode)
        }
        return (result.jsonObject["ms"] as? JsonPrimitive)?.longOrNull ?: -1
    }

    /** Ends the core process (on app exit). */
    @Synchronized
    fun shutdown() {
        runCatching { writer?.close() }
        process?.let { p -> if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly() }
        process = null
    }
}
