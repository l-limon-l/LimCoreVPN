package com.limcore.vpn.telemetry

import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ErrorReports
import com.limcore.vpn.data.replaceFile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What every request says about the app. [device] (the model) goes with errors and logs only. */
data class ClientInfo(
    /** android, windows, linux, decky or openwrt. */
    val platform: String,
    val version: String,
    val os: String,
    val arch: String,
    val lang: String,
    val device: String = "",
    /**
     * The device's IANA time zone ("Europe/Moscow") and, where the device knows one, its country
     * (Android: SIM, else mobile network). The server reads the user's country from them: the
     * request's own address is often the VPN server's.
     */
    val timeZone: String = java.util.TimeZone.getDefault().id,
    val country: String = "",
)

/** Posts [json] to [url] and returns the status code and the response body; throws when it can't. */
fun interface TelemetryTransport {
    fun post(url: String, json: String): Pair<Int, String>
}

enum class ReportProblem(val description: String) {
    DISABLED("telemetry is not configured in this build"),
    INCOMPLETE("incomplete diagnostic report"),
    TOO_LARGE("report exceeds the size limit"),
    BAD_RESPONSE("bad answer from the server"),
    OFFLINE("no connection to the server"),
    RATE_LIMIT("too many logs sent today"),
    SERVER("server answered"),
}

class TelemetryException(val problem: ReportProblem, val status: Int? = null) :
    Exception(if (problem == ReportProblem.SERVER) "${problem.description} $status" else problem.description)

/** A queued report is not yet a delivery confirmation. */
enum class Delivery { SENT, QUEUED, FAILED, DISABLED }

/**
 * Usage numbers and error reports for the developer, sent to the LimCore telemetry worker
 * (tools/telemetry). What goes out:
 *  - a ping once a UTC day while the app is used (always enabled):
 *    a random install id, platform, version, OS, CPU, language, connection mode, and how many
 *    connection errors of each class ([classify]) happened since the last ping — no texts;
 *  - crash and error reports with a log excerpt, only as [AppSettings.telemetryErrors] allows;
 *  - logs the user sends from the Logs screen (they get a code to tell support).
 * Texts are [Scrubber.scrub]bed first. Reports that couldn't be sent wait in [queueFile].
 *
 * Calls block on the network: run them off the main thread.
 */
class Telemetry(
    private val settings: AppSettings,
    private val transport: TelemetryTransport,
    private val queueFile: File,
    private val info: () -> ClientInfo,
    private val endpoint: String = ENDPOINT,
    private val clock: () -> Instant = Instant::now,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val pingRunning = AtomicBoolean()
    private val flushing = AtomicBoolean()
    private val queueLock = Any()

    /** False in builds without an [ENDPOINT]: nothing is sent then. */
    val enabled: Boolean get() = endpoint.isNotBlank()

    /** Made on first use and kept, also through a settings reset. */
    val installId: String
        @Synchronized get() = settings.telemetryId.value.ifEmpty {
            val bytes = ByteArray(16).also(SecureRandom()::nextBytes)
            bytes.joinToString("") { "%02x".format(it) }.also(settings.telemetryId::set)
        }

    private fun today() = clock().atOffset(ZoneOffset.UTC).toLocalDate().toString()

    private fun common(withDevice: Boolean) = buildJsonObject {
        val c = info()
        put("id", installId)
        put("platform", c.platform)
        put("version", c.version)
        put("os", c.os)
        put("arch", c.arch)
        put("lang", c.lang)
        if (c.timeZone.isNotEmpty()) put("tz", c.timeZone)
        if (c.country.length == 2) put("cc", c.country.uppercase())
        if (withDevice && c.device.isNotEmpty()) put("device", c.device)
    }

    private operator fun JsonObject.plus(other: JsonObject) = JsonObject(this.toMap() + other.toMap())

    /** Sends the daily ping if it is due and allowed, then the waiting reports; true if the ping went out. */
    fun pingIfDue(mode: String): Boolean {
        if (!enabled || !pingRunning.compareAndSet(false, true)) return false
        try {
            var pinged = false
            val day = today()
            if (settings.telemetryLastPing.value != day) {
                val errors = synchronized(this) { errorCounts() }
                val body = common(withDevice = false) + buildJsonObject {
                    put("mode", mode)
                    if (errors.isNotEmpty()) put("errors", JsonObject(errors.mapValues { JsonPrimitive(it.value) }))
                }
                if (send("/v1/ping", body.toString()) in 200..299) {
                    synchronized(this) {
                        // A connection can fail while this request is in flight.
                        val remaining = errorCounts().mapValues { (key, count) -> count - (errors[key] ?: 0) }
                            .filterValues { it > 0 }
                        saveCounts(remaining)
                        settings.telemetryLastPing.set(day)
                    }
                    pinged = true
                }
            }
            flush()
            return pinged
        } finally {
            pingRunning.set(false)
        }
    }

    private fun saveCounts(counts: Map<String, Int>) {
        settings.telemetryErrorCounts.set(
            if (counts.isEmpty()) "" else JsonObject(counts.mapValues { JsonPrimitive(it.value) }).toString(),
        )
    }

    private fun errorCounts(): Map<String, Int> = runCatching {
        json.parseToJsonElement(settings.telemetryErrorCounts.value).jsonObject.mapValues { it.value.jsonPrimitive.int }
    }.getOrDefault(emptyMap())

    /** Counts a failed connection by its class (for the next ping); nothing of [message] is kept. */
    @Synchronized
    fun countError(message: String) {
        val counts = errorCounts().toMutableMap()
        val code = classify(message)
        if (code !in counts && counts.size >= MAX_ERROR_CLASSES) return
        counts[code] = (counts[code] ?: 0) + 1
        saveCounts(counts)
    }

    /** A failed connection or another error worth a report: sent only when the user allows it. */
    fun reportError(message: String, log: String = "", code: String = classify(message)) {
        if (settings.telemetryErrors.value != ErrorReports.ALWAYS) return
        submit("error", code, message = message, log = log)
    }

    /**
     * A crash: sent when the user allows reports or [userChose] to send this one. With
     * [ErrorReports.ASK] the app asks first (see the crash dialogs).
     */
    fun reportCrash(stack: String, log: String = "", code: String = "uncaught", userChose: Boolean = false): Delivery {
        if (!userChose && settings.telemetryErrors.value != ErrorReports.ALWAYS) return Delivery.DISABLED
        return submit("crash", code, stack = stack, log = log, userChose = userChose)
    }

    private fun submit(
        kind: String, code: String, message: String = "", stack: String = "", log: String = "", userChose: Boolean = false,
    ): Delivery {
        if (!enabled) return Delivery.DISABLED
        val body = common(withDevice = true) + buildJsonObject {
            put("kind", kind)
            put("code", code)
            // Kept under ~11 KB in all: a blocked network cuts a request to Cloudflare after 16-20 KB.
            // The full logs go with "Send to the developer" (sendLogs), which sends them in pieces.
            if (message.isNotEmpty()) put("message", Scrubber.scrub(message.take(2_000)))
            if (stack.isNotEmpty()) put("stack", Scrubber.scrub(stack.take(EVENT_STACK)))
            if (log.isNotEmpty()) put("log", Scrubber.scrub(log.takeLast(EVENT_LOG)))
        }
        val payload = body.toString()
        val status = send(EVENT_PATH, payload)
        return when {
            status in 200..299 -> Delivery.SENT
            !retryable(status) -> Delivery.FAILED
            enqueue(payload, userChose) -> Delivery.QUEUED
            else -> Delivery.FAILED
        }
    }

    fun sendLogs(logs: String, note: String): String =
        upload(pack(Scrubber.scrub(logs.takeLast(MAX_LOGS))), note, false)

    /** Only known diagnostic sources are accepted. Scrub before the first byte goes into the ZIP. */
    fun sendDiagnostic(
        files: Map<String, String>,
        checkActive: () -> Unit = {},
        progress: (sent: Int, total: Int) -> Unit = { _, _ -> },
    ): String {
        if (!enabled) throw TelemetryException(ReportProblem.DISABLED)
        checkActive()
        if ("summary" !in files || "app.log" !in files) throw TelemetryException(ReportProblem.INCOMPLETE)
        val client = info()
        val out = ByteArrayOutputStream()
        var bytes = 0L
        ZipOutputStream(out).use { zip ->
            fun add(name: String, text: String) {
                val data = text.toByteArray()
                bytes += data.size
                if (data.size > 256 * 1024 || bytes > 16 * 1024 * 1024) throw TelemetryException(ReportProblem.TOO_LARGE)
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            val summary = files.getValue("summary").lineSequence().map {
                checkActive()
                Scrubber.diagnosticLine(it)
            }.toList()
            val metrics = Regex("""\b([A-Za-z][A-Za-z0-9]*)=(\d+)""").findAll(summary.joinToString("\n"))
            add("summary.json", buildJsonObject {
                put("schema", 1)
                put("platform", client.platform)
                put("version", client.version)
                put("os", Scrubber.diagnosticLine(client.os))
                put("arch", client.arch)
                put("metrics", buildJsonObject {
                    for (match in metrics) match.groupValues[2].toLongOrNull()?.let { put(match.groupValues[1], it) }
                })
                put("details", JsonArray(summary.map { JsonPrimitive(it) }))
            }.toString())
            for (name in listOf("app.log", "xray-error.log", "hev.log", "xray-access.log", "crash.log")) {
                val value = files[name] ?: continue
                checkActive()
                // Stream scrubbed lines into the ZIP. A multi-megabyte log needs no second full string.
                zip.putNextEntry(ZipEntry(name))
                val writer = zip.buffered()
                for ((index, line) in value.lineSequence().withIndex()) {
                    if (index % 64 == 0) checkActive()
                    val safe = Scrubber.diagnosticLine(line).replace('\u0000', '\uFFFD').toByteArray()
                    bytes += safe.size + (if (index > 0) 1 else 0)
                    if (bytes > 16 * 1024 * 1024) throw TelemetryException(ReportProblem.TOO_LARGE)
                    if (index > 0) writer.write('\n'.code)
                    writer.write(safe)
                }
                writer.flush()
                zip.closeEntry()
            }
        }
        checkActive()
        return upload(out.toByteArray(), "", true, checkActive, progress)
    }

    private fun upload(
        packed: ByteArray, note: String, diagnostic: Boolean,
        checkActive: () -> Unit = {}, progress: (Int, Int) -> Unit = { _, _ -> },
    ): String {
        if (!enabled) throw TelemetryException(ReportProblem.DISABLED)
        if (packed.size > (if (diagnostic) 768 else MAX_PARTS) * PART_BYTES)
            throw TelemetryException(ReportProblem.TOO_LARGE)
        val upload = UUID.randomUUID().toString().replace("-", "")
        val total = (packed.size + PART_BYTES - 1) / PART_BYTES
        val metadata = common(withDevice = true)
        progress(0, total)
        for (n in 0 until total) {
            checkActive()
            val piece = packed.copyOfRange(n * PART_BYTES, minOf(packed.size, (n + 1) * PART_BYTES))
            val body = metadata + buildJsonObject {
                if (diagnostic) {
                    put("diagnostic", true)
                    put("format", "zip")
                }
                put("upload", upload)
                put("n", n)
                put("total", total)
                put("data", Base64.getEncoder().encodeToString(piece))
                if (n == 0 && note.isNotBlank()) put("note", Scrubber.scrub(note.trim().take(2_000)))
            }
            val code = postPart(body.toString(), final = n == total - 1, checkActive)
            checkActive()
            progress(n + 1, total)
            if (code != null) return code
        }
        throw TelemetryException(ReportProblem.BAD_RESPONSE)
    }

    private fun pack(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(text.toByteArray()) }
        return out.toByteArray()
    }

    /** Retrying uses the same upload id and bytes, including after a lost final response. */
    private fun postPart(body: String, final: Boolean, checkActive: () -> Unit): String? {
        var failure = TelemetryException(ReportProblem.OFFLINE)
        repeat(PART_TRIES) {
            checkActive()
            val (status, answer) = post("/v1/logs/part", body)
            checkActive()
            when {
                status == 429 -> throw TelemetryException(ReportProblem.RATE_LIMIT, status)
                status in 200..299 -> {
                    if (!final) return null
                    val code = runCatching { json.parseToJsonElement(answer).jsonObject["code"]?.jsonPrimitive?.content }.getOrNull()
                    if (code != null && REPORT_CODE.matches(code)) return code
                    failure = TelemetryException(ReportProblem.BAD_RESPONSE)
                }
                status == 0 -> failure = TelemetryException(ReportProblem.OFFLINE)
                !retryable(status) -> throw TelemetryException(ReportProblem.SERVER, status)
                else -> failure = TelemetryException(ReportProblem.SERVER, status)
            }
        }
        throw failure
    }

    private fun post(path: String, body: String): Pair<Int, String> = try {
        transport.post(endpoint.trimEnd('/') + path, body)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0 to ""
    }

    private fun send(path: String, body: String): Int = post(path, body).first

    private fun retryable(status: Int) = status !in 200..499 || status in 300..399 || status == 408 || status == 429

    private fun allowed(item: JsonObject): Boolean = when (settings.telemetryErrors.value) {
        ErrorReports.ALWAYS -> true
        ErrorReports.ASK -> (item["manual"] as? JsonPrimitive)?.content == "true"
        ErrorReports.NEVER -> false
    }

    private fun enqueue(body: String, userChose: Boolean): Boolean = synchronized(queueLock) {
        val item = buildJsonObject {
            put("path", EVENT_PATH)
            put("body", body)
            put("manual", userChose)
            put("entry", UUID.randomUUID().toString())
        }
        if (!allowed(item)) return@synchronized false
        runCatching { writeQueue((readQueue() + item).takeLast(MAX_QUEUE)) }.isSuccess
    }

    /** Apply a changed sharing preference even when there is no network connection. */
    fun discardUnapproved() = synchronized(queueLock) {
        val items = readQueue()
        val keep = items.filter(::allowed)
        if (keep.size != items.size) writeQueue(keep)
    }

    /** Only disk operations hold the queue lock. New events can arrive during network IO. */
    fun flush() {
        if (!enabled || !flushing.compareAndSet(false, true)) return
        try {
            val pending = synchronized(queueLock) { readQueue() }
            val finished = mutableListOf<JsonObject>()
            for (item in pending) {
                val path = (item["path"] as? JsonPrimitive)?.content
                val body = (item["body"] as? JsonPrimitive)?.content
                if (allowed(item) && path == EVENT_PATH && body != null) {
                    if (retryable(send(path, body))) break
                }
                finished.add(item)
            }
            synchronized(queueLock) {
                val current = readQueue().toMutableList()
                val count = current.size
                finished.forEach { current.remove(it) }
                current.removeAll { !allowed(it) }
                if (current.size != count) writeQueue(current)
            }
        } finally {
            flushing.set(false)
        }
    }

    private fun readQueue(): List<JsonObject> = runCatching {
        (json.parseToJsonElement(queueFile.readText()) as JsonArray).map { it.jsonObject }
    }.getOrDefault(emptyList())

    private fun writeQueue(items: List<JsonObject>) {
        if (items.isEmpty()) {
            queueFile.delete()
            return
        }
        val temp = File(queueFile.path + ".tmp")
        temp.writeText(buildJsonArray { items.forEach { add(it) } }.toString())
        replaceFile(temp, queueFile)
    }

    companion object {
        /**
         * The deployed worker (tools/telemetry/README.md), e.g. "https://limcore-telemetry.<account>.workers.dev".
         * Empty: telemetry is off. Keep it equal to Telemetry::Endpoint in windows/src/core/Telemetry.h.
         */
        const val ENDPOINT = "https://stats.limcore.cc"

        const val MAX_LOGS = 1_000_000

        /** Compressed bytes in a piece: ~8 KB of base64, far below the 16 KB a blocked network lets through. */
        const val PART_BYTES = 6_000
        const val MAX_PARTS = 40
        private val REPORT_CODE = Regex("[A-Z0-9]{4}-[A-Z0-9]{4}")
        private const val EVENT_PATH = "/v1/event"
        private const val PART_TRIES = 3
        private const val EVENT_STACK = 5_000
        private const val EVENT_LOG = 3_000
        private const val MAX_QUEUE = 20
        private const val MAX_ERROR_CLASSES = 20

        /** The class of a connection error message, the same as Telemetry::classify on Windows/Linux. */
        fun classify(message: String): String {
            val m = message.lowercase()
            return when {
                "permission" in m || "not permitted" in m || "access is denied" in m || "operation not permitted" in m -> "permission"
                "service" in m && ("outdated" in m || "not installed" in m || "not running" in m) -> "service"
                "tun" in m || "wintun" in m || "hev" in m -> "tun"
                "timeout" in m || "timed out" in m || "deadline exceeded" in m -> "timeout"
                "no such host" in m || "resolve" in m || "dns" in m -> "dns"
                "refused" in m -> "refused"
                "reset" in m || "broken pipe" in m || "eof" in m -> "reset"
                "unreachable" in m || "no route" in m || "network is down" in m -> "unreachable"
                "tls" in m || "x509" in m || "certificate" in m || "reality" in m || "handshake" in m -> "tls"
                "config" in m || "json" in m || "invalid" in m || "unknown" in m || "failed to parse" in m -> "config"
                "core" in m || "xray" in m -> "core"
                else -> "other"
            }
        }
    }
}
