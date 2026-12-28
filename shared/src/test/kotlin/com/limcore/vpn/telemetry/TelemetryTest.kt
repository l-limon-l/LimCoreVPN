package com.limcore.vpn.telemetry

import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ErrorReports
import com.limcore.vpn.data.MemoryStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.InflaterInputStream
import kotlin.concurrent.thread

class TelemetryTest {

    private class FakeServer : TelemetryTransport {
        val requests = mutableListOf<Pair<String, JsonObject>>()
        var status = 204
        var down = false
        var failFirst = 0
        override fun post(url: String, json: String): Pair<Int, String> {
            if (down || failFirst > 0) {
                failFirst--
                throw IOException("offline")
            }
            requests += url.substringAfter("example") to Json.parseToJsonElement(json).jsonObject
            val body = requests.last().second
            val last = url.endsWith("/v1/logs/part") && body["n"]!!.jsonPrimitive.int == body["total"]!!.jsonPrimitive.int - 1
            return status to if (last) """{"code":"K7M2-Q9XA"}""" else ""
        }
    }

    private val dir = Files.createTempDirectory("telemetry").toFile()
    private val store = MemoryStore()
    private val settings = AppSettings(store)
    private val server = FakeServer()
    private var now = Instant.parse("2026-10-20T10:00:00Z")
    private val telemetry = Telemetry(
        settings, server, File(dir, "queue.json"),
        info = { ClientInfo("android", "2.2.8", "Android 14", "arm64-v8a", "ru", "Pixel 7", timeZone = "Europe/Moscow", country = "ru") },
        endpoint = "https://t.example/", clock = { now },
    )

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.content

    @Test
    fun scrubsLikeTheWorker() {
        val cases = Json.parseToJsonElement(File("../tools/telemetry/scrub-cases.json").readText()).jsonArray
        for (case in cases) {
            val input = case.jsonObject.str("in")!!
            assertEquals(input, case.jsonObject.str("out"), Scrubber.scrub(input))
        }
    }

    @Test
    fun localErrorsDropAwgCredentialsBeforeUpload() {
        val local = Scrubber.scrubCredentials("203.0.113.1 awg://demo@example.org:51820\nPrivateKey=abc\npreSharedKey=/def")
        assertEquals("203.0.113.1 <url>\n<redacted>\n<redacted>", local)
        assertEquals("<ip> <url>\n<redacted>\n<redacted>", Scrubber.scrub(local))
    }

    /** Logs go up to 1 MB: no rule may backtrack quadratically on long runs without spaces. */
    @Test(timeout = 5_000)
    fun scrubIsFastOnLongRuns() {
        Scrubber.scrub(listOf("x".repeat(300_000), "a.".repeat(100_000), "1:".repeat(100_000), "a@".repeat(50_000), "1.".repeat(100_000)).joinToString(" "))
    }

    @Test
    fun pingsOncePerDayWithErrorCounts() {
        telemetry.countError("dial tcp 1.2.3.4:443: i/o timeout")
        telemetry.countError("context deadline exceeded")
        telemetry.countError("lookup x: no such host")
        assertTrue(telemetry.pingIfDue("vpn"))
        assertFalse(telemetry.pingIfDue("vpn"))
        val (path, body) = server.requests.single()
        assertEquals("/v1/ping", path)
        assertEquals("vpn", body.str("mode"))
        assertEquals(null, body.str("device"))
        assertEquals("""{"timeout":2,"dns":1}""", body["errors"].toString())
        assertTrue(Regex("[0-9a-f]{32}").matches(body.str("id")!!))
        assertEquals("", settings.telemetryErrorCounts.value)

        now = now.plusSeconds(86_400)
        assertTrue(telemetry.pingIfDue("proxy"))
        assertEquals(null, server.requests.last().second["errors"])
    }

    @Test
    fun legacyUsageOffIsIgnoredButEmptyEndpointDisablesSending() {
        store.edit { putBoolean("telemetry_usage", false) }
        telemetry.countError("timeout")
        assertTrue(telemetry.pingIfDue("vpn"))
        assertEquals("""{"timeout":1}""", server.requests.single().second["errors"].toString())
        server.requests.clear()
        val off = Telemetry(settings, server, File(dir, "q2.json"), { ClientInfo("android", "1", "", "", "") }, endpoint = "")
        assertFalse(off.pingIfDue("vpn"))
        off.reportCrash("x", userChose = true)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun reportsFollowTheUsersChoice() {
        telemetry.reportError("dial tcp 8.8.4.4:443: connection refused")
        telemetry.reportCrash("java.lang.Error: boom")
        assertTrue(server.requests.isEmpty())

        telemetry.reportCrash("java.lang.Error: boom at sub.example.com", log = "from 1.2.3.4", userChose = true)
        val crash = server.requests.single().second
        assertEquals("crash", crash.str("kind"))
        assertEquals("java.lang.Error: boom at <host>", crash.str("stack"))
        assertEquals("from <ip>", crash.str("log"))
        assertEquals("Pixel 7", crash.str("device"))

        settings.telemetryErrors.set(ErrorReports.ALWAYS)
        telemetry.reportError("dial tcp 8.8.4.4:443: connection refused")
        val error = server.requests.last().second
        assertEquals("refused", error.str("code"))
        assertEquals("dial tcp <ip>:443: connection refused", error.str("message"))

        settings.telemetryErrors.set(ErrorReports.NEVER)
        telemetry.reportError("x")
        assertEquals(2, server.requests.size)
    }

    @Test
    fun reportsWaitForTheNetwork() {
        settings.telemetryErrors.set(ErrorReports.ALWAYS)
        server.down = true
        telemetry.reportCrash("java.lang.Error: one")
        telemetry.reportError("timeout")
        assertTrue(File(dir, "queue.json").exists())
        server.down = false
        telemetry.pingIfDue("vpn")
        assertEquals(listOf("/v1/ping", "/v1/event", "/v1/event"), server.requests.map { it.first })
        assertFalse(File(dir, "queue.json").exists())
    }

    /** The logs the worker would put together from the pieces it got. */
    private fun assembled(): String {
        val bytes = ByteArrayOutputStream()
        server.requests.filter { it.first == "/v1/logs/part" }
            .forEach { bytes.write(Base64.getDecoder().decode(it.second.str("data")!!)) }
        return InflaterInputStream(ByteArrayInputStream(bytes.toByteArray())).readBytes().decodeToString()
    }

    @Test
    fun logsComeBackWithACode() {
        assertEquals("K7M2-Q9XA", telemetry.sendLogs("x".repeat(Telemetry.MAX_LOGS + 10) + " sub.example.com", "  не работает  "))
        val logs = assembled()
        assertEquals(Telemetry.MAX_LOGS, logs.length - "<host>".length + "sub.example.com".length)
        assertEquals("не работает", server.requests.first().second.str("note"))
        server.requests.clear()
        server.status = 429
        assertEquals("too many logs sent today", runCatching { telemetry.sendLogs("x", "") }.exceptionOrNull()?.message)
    }

    @Test
    fun fullDiagnosticRetainsSummaryAndLastTrace() {
        assertEquals("<redacted>", Scrubber.diagnosticLine("Authorization: Bearer abc"))
        val text = "summary sub.example.com\n" + ("test message ".repeat(100) + "\n").repeat(1200) + "last trace"
        telemetry.sendDiagnostic(mapOf("summary" to "frames=15", "app.log" to text, "crash.log" to "last trace", "other" to "ignore"))
        val bytes = ByteArrayOutputStream()
        server.requests.forEach { (_, body) ->
            assertEquals("zip", body.str("format"))
            bytes.write(Base64.getDecoder().decode(body.str("data")!!))
        }
        val files = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes().decodeToString()
            }
        }
        assertEquals(setOf("summary.json", "app.log", "crash.log"), files.keys)
        assertTrue(files.getValue("summary.json").contains("\"frames\":15"))
        assertEquals(text.replace("sub.example.com", "<host>"), files["app.log"])
        assertEquals("last trace", files["crash.log"])
    }

    @Test
    fun logsGoInSmallPiecesOnTheirOwn() {
        // Random short words compress badly: well over 10 pieces, and nothing the scrubber touches.
        val random = java.util.Random(7)
        val text = (1..30_000).joinToString(" ") { (1..3 + random.nextInt(5)).map { ('a'.code + random.nextInt(26)).toChar() }.joinToString("") }
        telemetry.sendLogs(text, "")
        val parts = server.requests.filter { it.first == "/v1/logs/part" }
        assertTrue(parts.size > 10)
        assertEquals(parts.size, parts.first().second["total"]!!.jsonPrimitive.int)
        assertEquals(parts.indices.toList(), parts.map { it.second["n"]!!.jsonPrimitive.int })
        assertEquals(1, parts.map { it.second.str("upload") }.toSet().size)
        assertTrue(parts.all { it.second.toString().length < 9_500 })
        assertEquals(text, assembled())
    }

    @Test
    fun aPieceThatDidNotGetThroughIsTriedAgain() {
        server.failFirst = 2
        assertEquals("K7M2-Q9XA", telemetry.sendLogs("hello", ""))
        server.down = true
        assertEquals("no connection to the server", runCatching { telemetry.sendLogs("hello", "") }.exceptionOrNull()?.message)
    }

    @Test
    fun requestsSayTheTimeZoneAndTheDevicesCountry() {
        telemetry.reportCrash("java.lang.Error: boom", userChose = true)
        val body = server.requests.single().second
        assertEquals("Europe/Moscow", body.str("tz"))
        assertEquals("RU", body.str("cc"))
    }

    @Test
    fun lostFinalAnswerReusesTheUploadAndDoesNotAcceptNullCodes() {
        val attempts = mutableListOf<String>()
        val retry = Telemetry(settings, TelemetryTransport { _, request ->
            attempts.add(request)
            200 to when (attempts.size) {
                1 -> """{"code":null}"""
                2 -> """{"received":1}"""
                else -> """{"code":"ABCD-2345"}"""
            }
        }, File(dir, "pending"), { ClientInfo("android", "1", "", "", "") })
        assertEquals("ABCD-2345", retry.sendLogs("test", ""))
        assertEquals(3, attempts.size)
        assertEquals(1, attempts.distinct().size)
        val invalid = Telemetry(settings, TelemetryTransport { _, _ -> 200 to """{"code":"null"}""" },
            File(dir, "pending"), { ClientInfo("android", "1", "", "", "") })
        assertTrue(runCatching { invalid.sendLogs("test", "") }.exceptionOrNull() is TelemetryException)
    }

    @Test
    fun diagnosticCanBeCancelledBetweenPiecesAndMustIncludeAppLog() {
        val missing = runCatching { telemetry.sendDiagnostic(mapOf("summary" to "test")) }
        assertTrue(missing.exceptionOrNull() is TelemetryException)
        assertTrue(server.requests.isEmpty())
        val rnd = java.util.Random(23)
        val files = mapOf("summary" to "ok", "app.log" to List(25_000) { rnd.nextInt().toString() }.joinToString("\n"))
        var sent = 0
        val result = runCatching {
            telemetry.sendDiagnostic(files, checkActive = {
                if (sent >= 2) throw CancellationException("cancelled")
            }) { completed, total ->
                assertTrue(total > 2)
                sent = completed
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(2, sent)
        assertEquals(2, server.requests.size)
    }

    @Test
    fun deliveryAndRetryRespectStatusAndSharingPreference() {
        assertEquals(Delivery.DISABLED, telemetry.reportCrash("example"))
        settings.telemetryErrors.set(ErrorReports.ALWAYS)
        server.status = 408
        assertEquals(Delivery.QUEUED, telemetry.reportCrash("example"))
        server.status = 429
        telemetry.flush()
        assertTrue(File(dir, "queue.json").exists())
        server.status = 204
        telemetry.flush()
        assertFalse(File(dir, "queue.json").exists())
        server.status = 400
        assertEquals(Delivery.FAILED, telemetry.reportCrash("example"))
        assertFalse(File(dir, "queue.json").exists())
        server.status = 503
        telemetry.reportError("token=private")
        assertEquals(Delivery.QUEUED, telemetry.reportCrash("manual", userChose = true))
        assertFalse(File(dir, "queue.json").readText().contains("private"))
        settings.telemetryErrors.set(ErrorReports.ASK)
        telemetry.discardUnapproved()
        server.requests.clear()
        server.status = 204
        telemetry.flush()
        assertEquals("manual", server.requests.single().second.str("stack"))
        assertEquals(Delivery.SENT, telemetry.reportCrash("ok", userChose = true))
        server.down = true
        assertEquals(Delivery.QUEUED, telemetry.reportCrash("test", userChose = true))
        settings.telemetryErrors.set(ErrorReports.NEVER)
        server.down = false
        server.requests.clear()
        telemetry.flush()
        assertFalse(File(dir, "queue.json").exists())
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun networkWaitDoesNotBlockOtherReportsOrLoseNewCounters() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val t = Telemetry(settings, TelemetryTransport { url, _ ->
            if (url.endsWith("/ping")) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            200 to """{"code":"Q234-XYZ2"}"""
        }, File(dir, "pending"), { ClientInfo("android", "1", "", "", "") })
        t.countError("timeout")
        val background = thread { t.pingIfDue("vpn") }
        val foreground = thread {
            entered.await(3, TimeUnit.SECONDS)
            t.countError("timeout")
            if (t.sendLogs("test", "") == "Q234-XYZ2") completed.countDown()
        }
        try {
            assertTrue(completed.await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            foreground.join()
            background.join()
        }
        assertEquals("""{"timeout":1}""", settings.telemetryErrorCounts.value)
    }

    @Test
    fun queueRetainsAnEventAddedWhileAnotherIsBeingDelivered() {
        settings.telemetryErrors.set(ErrorReports.ALWAYS)
        server.down = true
        telemetry.reportError("first")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val t = Telemetry(settings, TelemetryTransport { _, request ->
            if ("first" in request) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                204 to ""
            } else 503 to ""
        }, File(dir, "queue.json"), { ClientInfo("android", "1", "", "", "") })
        val worker = thread { t.flush() }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            t.reportError("second")
        } finally {
            release.countDown()
            worker.join()
        }
        server.down = false
        telemetry.flush()
        assertEquals("second", server.requests.single().second.str("message"))
    }

    @Test
    fun installIdSurvivesReset() {
        val id = telemetry.installId
        settings.reset()
        assertEquals(id, telemetry.installId)
    }

    @Test
    fun classifiesConnectionErrors() {
        assertEquals("timeout", Telemetry.classify("dial tcp: i/o timeout"))
        assertEquals("tun", Telemetry.classify("hev-socks5-tunnel failed to start"))
        assertEquals("permission", Telemetry.classify("VPN permission was not granted"))
        assertEquals("dns", Telemetry.classify("lookup panel: no such host"))
        assertEquals("tls", Telemetry.classify("REALITY: processed invalid connection"))
        assertEquals("other", Telemetry.classify("something odd"))
    }
}
