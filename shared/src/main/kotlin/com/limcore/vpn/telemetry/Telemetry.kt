package com.limcore.vpn.telemetry

import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ErrorReports
import com.limcore.vpn.data.replaceFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

class TelemetryException(message: String) : Exception(message)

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
    @Synchronized
    fun pingIfDue(mode: String): Boolean {
        if (!enabled) return false
        var pinged = false
        val day = today()
        if (settings.telemetryLastPing.value != day) {
            val errors = errorCounts()
            val body = common(withDevice = false) + buildJsonObject {
                put("mode", mode)
                if (errors.isNotEmpty()) put("errors", JsonObject(errors.mapValues { JsonPrimitive(it.value) }))
            }
            if (send("/v1/ping", body.toString()) in 200..299) {
                settings.telemetryLastPing.set(day)
                settings.telemetryErrorCounts.set("")
                pinged = true
            }
        }
        flush()
        return pinged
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
        settings.telemetryErrorCounts.set(JsonObject(counts.mapValues { JsonPrimitive(it.value) }).toString())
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
    fun reportCrash(stack: String, log: String = "", code: String = "uncaught", userChose: Boolean = false) {
        if (!userChose && settings.telemetryErrors.value != ErrorReports.ALWAYS) return
        submit("crash", code, stack = stack, log = log)
    }

    private fun submit(kind: String, code: String, message: String = "", stack: String = "", log: String = "") {
        if (!enabled) return
        val body = common(withDevice = true) + buildJsonObject {
            put("kind", kind)
            put("code", code)
            // Kept under ~11 KB in all: a blocked network cuts a request to Cloudflare after 16-20 KB.
            // The full logs go with "Send to the developer" (sendLogs), which sends them in pieces.
            if (message.isNotEmpty()) put("message", Scrubber.scrub(message.take(2_000)))
            if (stack.isNotEmpty()) put("stack", Scrubber.scrub(stack.take(EVENT_STACK)))
            if (log.isNotEmpty()) put("log", Scrubber.scrub(log.takeLast(EVENT_LOG)))
        }
        if (send("/v1/event", body.toString()) !in 200..499) enqueue("/v1/event", body.toString())
    }

    fun sendLogs(logs: String, note: String): String =
        upload(pack(Scrubber.scrub(logs.takeLast(MAX_LOGS))), note, false)

    /** Only known diagnostic sources are accepted. Scrub before the first byte goes into the ZIP. */
    fun sendDiagnostic(files: Map<String, String>): String {
        if (!enabled) throw TelemetryException("telemetry is not configured in this build")
        val client = info()
        val out = ByteArrayOutputStream()
        var bytes = 0L
        ZipOutputStream(out).use { zip ->
            fun add(name: String, text: String) {
                val data = text.toByteArray()
                bytes += data.size
                if (bytes > 16 * 1024 * 1024) throw TelemetryException("report exceeds 16 MiB")
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            val summary = files.getValue("summary").lines().map(Scrubber::diagnosticLine)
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
                add(name, value.lineSequence().joinToString("\n", transform = Scrubber::diagnosticLine))
            }
        }
        return upload(out.toByteArray(), "", true)
    }

    private fun upload(packed: ByteArray, note: String, diagnostic: Boolean): String {
        if (!enabled) throw TelemetryException("telemetry is not configured in this build")
        if (packed.size > (if (diagnostic) 768 else MAX_PARTS) * PART_BYTES)
            throw TelemetryException("compressed report too large")
        val upload = UUID.randomUUID().toString().replace("-", "")
        val total = (packed.size + PART_BYTES - 1) / PART_BYTES
        var answer = ""
        for (n in 0 until total) {
            val piece = packed.copyOfRange(n * PART_BYTES, minOf(packed.size, (n + 1) * PART_BYTES))
            val body = common(withDevice = true) + buildJsonObject {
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
            answer = postPart(body.toString())
        }
        return runCatching { json.parseToJsonElement(answer).jsonObject["code"]!!.jsonPrimitive.content }
            .getOrElse { throw TelemetryException("bad answer from the server") }
    }

    private fun pack(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(text.toByteArray()) }
        return out.toByteArray()
    }

    /** One piece, tried up to three times (a piece that was already stored is just stored again). */
    private fun postPart(body: String): String {
        var failure = "no connection to the server"
        repeat(PART_TRIES) {
            val result = runCatching { transport.post(endpoint.trimEnd('/') + "/v1/logs/part", body) }.getOrNull()
            if (result != null) {
                val (status, answer) = result
                if (status == 429) throw TelemetryException("too many logs sent today")
                if (status in 200..299) return answer
                if (status in 400..499) throw TelemetryException("server answered $status")
                failure = "server answered $status"
            }
        }
        throw TelemetryException(failure)
    }

    /** Status code, or 0 when the request didn't get through. */
    private fun send(path: String, body: String): Int =
        runCatching { transport.post(endpoint.trimEnd('/') + path, body).first }.getOrDefault(0)

    @Synchronized
    private fun enqueue(path: String, body: String) {
        val queue = readQueue() + buildJsonObject {
            put("path", path)
            put("body", body)
        }
        writeQueue(queue.takeLast(MAX_QUEUE))
    }

    /** Sends the reports that waited; ones the server refused (4xx) are dropped too. */
    @Synchronized
    fun flush() {
        if (!enabled) return
        val queue = readQueue()
        if (queue.isEmpty()) return
        val left = queue.filter { item ->
            val path = item["path"]?.jsonPrimitive?.content ?: return@filter false
            val body = item["body"]?.jsonPrimitive?.content ?: return@filter false
            send(path, body) !in 200..499
        }
        writeQueue(left)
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
        const val ENDPOINT = "https://stats.limcore.org"

        const val MAX_LOGS = 1_000_000

        /** Compressed bytes in a piece: ~8 KB of base64, far below the 16 KB a blocked network lets through. */
        const val PART_BYTES = 6_000
        const val MAX_PARTS = 40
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
