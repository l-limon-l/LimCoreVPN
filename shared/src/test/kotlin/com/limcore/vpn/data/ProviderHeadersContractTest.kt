package com.limcore.vpn.data

import com.limcore.vpn.parser.SubscriptionParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/provider-headers.json is what the provider documentation (site/docs/headers) promises:
 * every header there must do exactly that on Android (windows/tests/tst_headers checks Qt).
 */
class ProviderHeadersContractTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "docs/provider-headers.json").exists() }
    private val spec = Json.parseToJsonElement(File(root, "docs/provider-headers.json").readText()).jsonObject
    private val json = Json { encodeDefaults = true }
    private val now = 1_800_000_000_000L

    private fun JsonObject.entries(section: String) = getValue(section).jsonArray.map { it.jsonObject }
        .filter { e -> e["platforms"]?.jsonArray?.any { it.jsonPrimitive.content == "android" } ?: true }

    private fun JsonObject.headers(): Map<String, String> =
        this["headers"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }
            ?: mapOf(getValue("header").jsonPrimitive.content to getValue("value").jsonPrimitive.content)

    private val base: Subscription = spec.getValue("base").jsonObject.let {
        Subscription(id = it.str("id"), url = it.str("url"), name = it.str("name"))
    }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    private fun applied(subscription: Subscription, headers: Map<String, String>) =
        ProviderHeaders.apply(subscription, SubscriptionParser.parseMeta(headers), now)

    /** [expected]'s fields, recursively, in [actual]. */
    private fun assertContains(what: String, expected: JsonElement, actual: JsonElement?) {
        if (expected is JsonObject) {
            expected.forEach { (k, v) -> assertContains("$what.$k", v, (actual as? JsonObject)?.get(k)) }
        } else {
            assertEquals(what, expected, actual)
        }
    }

    @Test
    fun `subscription headers do what the documentation says, each update`() {
        for (entry in spec.entries("subscription")) {
            val header = entry.str("header")
            val updated = applied(base, entry.headers())
            assertContains(header, entry.getValue("expect"), json.encodeToJsonElement(updated))
            // A later update without the header: the provider's decision stays, metadata mirrors the answer.
            val later = json.encodeToJsonElement(applied(updated, emptyMap())).jsonObject
            val untouched = json.encodeToJsonElement(applied(base, emptyMap())).jsonObject
            entry.getValue("expect").jsonObject.keys.forEach { key ->
                val keeps = entry.str("whenAbsent") == "keeps"
                assertEquals("$header without the header: $key", if (keeps) entry.getValue("expect").jsonObject[key]?.let { value ->
                    json.encodeToJsonElement(updated).jsonObject[key].also { assertContains(header, value, it) }
                } else untouched[key], later[key])
            }
        }
    }

    @Test
    fun `subscriptions keep their own provider values`() {
        // Two providers, two different answers: neither touches the other.
        val first = applied(base, mapOf("ping-color" to "availability", "ping-result" to "icon"))
        val second = applied(base.copy(id = "t"), mapOf("ping-color" to "latency"))
        assertEquals(PingColor.AVAILABILITY, first.pingColor)
        assertEquals(PingResult.ICON, first.pingResult)
        assertEquals(PingColor.LATENCY, second.pingColor)
        assertEquals(null, second.pingResult)
    }

    @Test
    fun `app headers set what the documentation says`() {
        for (entry in spec.entries("app")) {
            val store = MemoryStore()
            ProviderHeaders.applyAppSettings(AppSettings(store), SubscriptionParser.parseMeta(entry.headers()).headers)
            entry.getValue("expect").jsonObject.forEach { (key, expected) ->
                val actual = store.values[key]
                val what = "${entry.str("header")} → $key"
                when {
                    expected is JsonArray -> assertEquals(what, expected.map { it.jsonPrimitive.content }.toSet(), actual)
                    expected.jsonPrimitive.isString -> assertEquals(what, expected.jsonPrimitive.content, actual)
                    expected.jsonPrimitive.booleanOrNull != null -> assertEquals(what, expected.jsonPrimitive.booleanOrNull, actual)
                    else -> assertEquals(what, expected.jsonPrimitive.content.toInt(), actual)
                }
            }
        }
    }

    @Test
    fun `ping method defaults to GET after upgrade and stays under user control`() {
        val store = MemoryStore().apply { values["ping_type"] = "TCP" }
        val settings = AppSettings(store)
        assertEquals(PingType.PROXY_GET, settings.pingType.value)
        for (choice in PingType.entries) {
            settings.pingType.set(choice)
            val reopened = AppSettings(store)
            for (provider in listOf("tcp", "proxy-head", "icmp", "proxy")) {
                val headers = SubscriptionParser.parseMeta(mapOf("ping-type" to provider)).headers
                ProviderHeaders.applyAppSettings(reopened, headers)
                assertEquals(choice, reopened.pingType.value)
            }
            assertEquals(choice, AppSettings(store).pingType.value)
        }
    }

    @Test
    fun `unsupported headers change nothing`() {
        for (entry in spec.getValue("unsupported").jsonArray.map { it.jsonObject }) {
            val headers = entry.headers()
            assertEquals(entry.str("header"), applied(base, emptyMap()), applied(base, headers))
            val store = MemoryStore()
            ProviderHeaders.applyAppSettings(AppSettings(store), SubscriptionParser.parseMeta(headers).headers)
            assertTrue(entry.str("header"), store.values.isEmpty())
        }
    }

    @Test
    fun `the documentation names every header`() {
        val names = listOf("subscription", "app", "unsupported", "elsewhere").flatMap { section ->
            spec.getValue(section).jsonArray.flatMap { e ->
                val o = e.jsonObject
                listOf(o.str("header")) + (o["headers"]?.jsonObject?.keys ?: emptySet())
            }
        }.toSet()
        for (page in listOf("site/docs/headers/index.html", "site/docs/headers/en/index.html")) {
            // The site's pages are not in the public tree.
            org.junit.Assume.assumeTrue(File(root, page).exists())
            val text = File(root, page).readText()
            names.forEach { assertTrue("$page doesn't name $it", "<code>$it</code>" in text) }
        }
    }

    @Test
    fun `body lines count as headers and real headers win`() {
        val body = "#profile-title: base64:${java.util.Base64.getEncoder().encodeToString("Из тела".toByteArray())}\n" +
            "#ping-color: availability\n#announce: body\nvless://id@a.example.com:443?security=tls#A\n"
        val params = SubscriptionParser.bodyParams(body)
        assertEquals("availability", params["ping-color"])
        val inBase64 = SubscriptionParser.bodyParams(java.util.Base64.getEncoder().encodeToString(body.toByteArray()))
        assertEquals(params, inBase64)
        val meta = SubscriptionParser.parseMeta(params + mapOf("announce" to "header"))
        assertEquals("Из тела", meta.title)
        assertEquals(PingColor.AVAILABILITY, meta.pingColor)
        assertEquals("header", meta.announce)
        assertTrue(SubscriptionParser.bodyParams("{\"outbounds\": []}").isEmpty())
    }

    @Test
    fun `remnawave hwid answers explain a refused update`() {
        val fetcher = SubscriptionFetcher { DeviceIdentity.NONE }
        assertEquals(ProfileProblem.DEVICE_LIMIT, fetcher.hwidError(mapOf("x-hwid-max-devices-reached" to "true")::get))
        assertEquals(ProfileProblem.DEVICE_LIMIT, fetcher.hwidError(mapOf("x-hwid-limit" to "true")::get))
        assertEquals(ProfileProblem.HWID_REQUIRED, fetcher.hwidError(mapOf("x-hwid-not-supported" to "true")::get))
        assertEquals(null, fetcher.hwidError(mapOf("x-hwid-active" to "true")::get))
    }
}
