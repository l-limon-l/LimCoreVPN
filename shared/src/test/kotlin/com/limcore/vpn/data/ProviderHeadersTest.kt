package com.limcore.vpn.data

import com.limcore.vpn.parser.SubscriptionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderHeadersTest {
    private val sub = Subscription(id = "s", url = "https://old.example.com/sub/token?x=1", name = "old.example.com")

    @Test fun movingOnlyTheDomainPreservesTheRawQueryAndFragment() {
        val meta = SubscriptionParser.parseMeta(mapOf("new-domain" to "new.example.org:8443"))
        for (suffix in listOf("?id=a%2Fb+c&b=#tag", "#shown", "/a%2fb?x=3#tag", "")) {
            assertEquals("https://new.example.org:8443$suffix",
                ProviderHeaders.movedUrl("https://old.example.org:8080$suffix", meta))
        }
    }

    @Test fun malformedMovesDoNotReplaceWorkingAddresses() {
        for (domain in listOf("x?unexpected", "x#abc", "x@domain.org", "x:99000", ":80")) {
            val meta = SubscriptionParser.parseMeta(mapOf("new-domain" to domain))
            assertEquals(domain, sub.url, ProviderHeaders.movedUrl(sub.url, meta))
        }
        val invalid = SubscriptionParser.parseMeta(mapOf("new-url" to "https://", "fallback-url" to "http://host:0/"))
        assertNull(invalid.newUrl)
        assertNull(invalid.fallbackUrl)
    }

    @Test fun malformedProviderOptionsKeepTheUsersValues() {
        val s = AppSettings(MemoryStore())
        val ping = s.pingUrl.value
        val resolver = s.resolveDnsDomain.value
        val address = s.resolveDnsIp.value
        val frag = s.fragment.value
        assertFalse(ProviderHeaders.applyAppSettings(s, mapOf(
            "check-url-via-proxy" to "http.bad", "server-address-resolve-dns-domain" to "https://",
            "server-address-resolve-dns-ip" to "300.1.1.1", "fragmentation-length" to "20-5",
            "fragmentation-interval" to "abc", "fragmentation-maxsplit" to "-1", "noises-delay" to "1--2",
        )))
        assertEquals(ping, s.pingUrl.value)
        assertEquals(resolver, s.resolveDnsDomain.value)
        assertEquals(address, s.resolveDnsIp.value)
        assertEquals(frag, s.fragment.value)
        assertTrue(ProviderHeaders.applyAppSettings(s, mapOf(
            "check-url-via-proxy" to "http://example.org/ok", "server-address-resolve-dns-domain" to "https://example.org/dns-query",
            "server-address-resolve-dns-ip" to "10.11.12.13", "fragmentation-length" to "7-19", "noises-delay" to "0",
        )))
        assertEquals("http://example.org/ok", s.pingUrl.value)
        assertEquals("https://example.org/dns-query", s.resolveDnsDomain.value)
        assertEquals("10.11.12.13", s.resolveDnsIp.value)
        assertEquals(frag.copy(length = "7-19", noiseDelay = "0"), s.fragment.value)
    }

    @Test fun explicitSortSurvivesRefreshAndReload() {
        val without = SubscriptionParser.parseMeta(mapOf("subscriptions-sort-type" to "without"))
        val ping = SubscriptionParser.parseMeta(mapOf("subscriptions-sort-type" to "ping"))
        val initial = ProviderHeaders.apply(sub, ping)
        assertEquals(ServerSort.NONE, ProviderHeaders.apply(initial, without).sort)
        for (choice in listOf(null) + ServerSort.entries) {
            val mine = initial.copy(sort = choice, sortByUser = true)
            val json = kotlinx.serialization.json.Json
            val stored = json.encodeToString(Subscription.serializer(), mine)
            val loaded = json.decodeFromString(Subscription.serializer(), stored)
            assertEquals(choice, ProviderHeaders.apply(ProviderHeaders.apply(loaded, without), ping).sort)
        }
    }

    // The set a Remnawave panel sends with Happ's app-management options turned on.
    private val headers = mapOf(
        "Profile-Title" to "base64:4p2MVlBO",
        "subscription-userinfo" to "upload=0; download=100; total=0; expire=1856591189",
        "hide-settings" to "1",
        "hide-url" to "1",
        "new-domain" to "new.example.com",
        "notification-subs-expire" to "1",
        "routing" to "",
        "routing-enable" to "0",
        "subscription-auto-update-open-enable" to "0",
        "subscription-ping-onopen-enabled" to "1",
        "subscriptions-collapse" to "0",
        "subscriptions-sort-type" to "ping",
        "subscription-autoconnect" to "true",
        "subscription-autoconnect-type" to "lowestdelay",
        "sub-info-text" to "Pay by Friday",
        "sub-info-color" to "red",
        "sub-info-button-text" to "Pay",
        "sub-info-button-link" to "https://pay.example.com",
    )

    @Test
    fun `provider headers set subscription options`() {
        val meta = SubscriptionParser.parseMeta(headers)
        assertNull(meta.routing)
        val updated = ProviderHeaders.apply(sub.copy(updateOnOpen = true, routingEnabled = true), meta, now = 5)
        assertEquals("❌VPN", updated.name)
        assertEquals("https://new.example.com/sub/token?x=1", updated.url)
        // The provider decides: its servers' configs and the URL are hidden (the server list stays).
        assertTrue(updated.settingsHidden)
        assertTrue(updated.urlHidden)
        assertTrue(updated.expireNotify)
        assertFalse(updated.routingEnabled)
        assertFalse(updated.updateOnOpen)
        assertTrue(updated.pingOnOpen)
        assertEquals(ServerSort.PING, updated.sort)
        assertTrue(updated.autoConnect)
        assertEquals(AutoConnectType.LOWEST_DELAY, updated.autoConnectType)
        assertEquals(SubscriptionInfo("Pay by Friday", "red", "Pay", "https://pay.example.com"), updated.info)
        assertEquals(5, updated.updatedAt)
    }

    @Test
    fun `absent headers keep the user's choices`() {
        val mine = sub.copy(hideSettings = true, sort = ServerSort.NAME, pingOnOpen = true, routingEnabled = false)
        val updated = ProviderHeaders.apply(mine, SubscriptionParser.parseMeta(emptyMap()))
        assertTrue(updated.settingsHidden)
        assertEquals(ServerSort.NAME, updated.sort)
        assertTrue(updated.pingOnOpen)
        assertFalse(updated.routingEnabled)
        assertEquals(sub.url, updated.url)
    }

    @Test
    fun `hide-settings and hide-url give way to the user's own switches`() {
        val headers = SubscriptionParser.parseMeta(mapOf("hide-settings" to "1", "hide-url" to "1"))
        val hidden = ProviderHeaders.apply(sub, headers)
        assertTrue(hidden.hideSettings)
        assertTrue(hidden.encrypted)
        // The user turns both off in «Edit»: later updates with the same headers leave them off.
        val mine = hidden.copy(hideSettings = false, encrypted = false, hideSettingsByUser = false, encryptedByUser = false)
        val updated = ProviderHeaders.apply(mine, headers)
        assertFalse(updated.hideSettings)
        assertFalse(updated.encrypted)
        // Turned on by the user: the provider's 0 doesn't show the configs again.
        val on = ProviderHeaders.apply(sub.copy(hideSettings = true, hideSettingsByUser = true), SubscriptionParser.parseMeta(mapOf("hide-settings" to "0")))
        assertTrue(on.hideSettings)
    }

    @Test
    fun `new-url wins over new-domain and only http urls are taken`() {
        val meta = SubscriptionParser.parseMeta(mapOf("new-url" to "https://x.example.org/a", "new-domain" to "y.example.org"))
        assertEquals("https://x.example.org/a", ProviderHeaders.movedUrl(sub.url, meta))
        val bad = SubscriptionParser.parseMeta(mapOf("new-url" to "javascript:alert(1)"))
        assertEquals(sub.url, ProviderHeaders.movedUrl(sub.url, bad))
    }

    @Test
    fun `required hwid turns sending back on`() {
        val updated = ProviderHeaders.apply(
            sub.copy(sendHwid = false),
            SubscriptionParser.parseMeta(mapOf("subscription-always-hwid-enable" to "1")),
        )
        assertEquals(true, updated.sendHwid)
        assertTrue(updated.hwidRequired)
    }

    @Test
    fun `expiry warning shows in the last days only when asked`() {
        val day = 24 * 60 * 60 * 1000L
        val now = 1_000 * day
        val soon = sub.copy(expire = (now + 2 * day + 1000) / 1000, expireNotify = true)
        assertEquals(2L, soon.expiryWarningDays(now))
        assertNull(soon.copy(expireNotify = false).expiryWarningDays(now))
        assertNull(soon.copy(expire = (now + 10 * day) / 1000).expiryWarningDays(now))
        assertEquals(0L, soon.copy(expire = (now - day) / 1000).expiryWarningDays(now))
    }

    @Test
    fun `a provider's ping-result belongs to its subscription and the user's choice wins`() {
        val settings = AppSettings(MemoryStore())
        settings.pingResultChoice.set(PingResultChoice.TIME)
        ProviderHeaders.applyAppSettings(settings, mapOf("ping-result" to "icon"))
        assertEquals(PingResultChoice.TIME, settings.pingResultChoice.value)

        val base = Subscription(id = "s", url = "https://example.com/sub", name = "Sub")
        val icon = ProviderHeaders.apply(base, SubscriptionParser.parseMeta(mapOf("ping-result" to "Icon")))
        assertEquals(PingResult.ICON, icon.pingResult)
        // An update without the header keeps it; the provider changes it by sending another value.
        assertEquals(PingResult.ICON, ProviderHeaders.apply(icon, SubscriptionParser.parseMeta(emptyMap())).pingResult)
        assertEquals(PingResult.TIME, ProviderHeaders.apply(icon, SubscriptionParser.parseMeta(mapOf("ping-result" to "time"))).pingResult)

        assertEquals(PingResult.ICON, icon.pingResultFor(PingResultChoice.PROVIDER))
        assertEquals(PingResult.TIME, icon.pingResultFor(PingResultChoice.TIME))
        assertEquals(PingResult.TIME, base.pingResultFor(PingResultChoice.PROVIDER))
        assertEquals(PingResult.ICON, base.pingResultFor(PingResultChoice.ICON))
    }

    @Test
    fun `a provider's ping-color belongs to its subscription and the user's choice wins`() {
        val base = Subscription(id = "s", url = "https://example.com/sub", name = "Sub")
        val green = ProviderHeaders.apply(base, SubscriptionParser.parseMeta(mapOf("Ping-Color" to "Availability")))
        assertEquals(PingColor.AVAILABILITY, green.pingColor)
        assertEquals(PingColor.AVAILABILITY, ProviderHeaders.apply(green, SubscriptionParser.parseMeta(emptyMap())).pingColor)
        assertEquals(PingColor.LATENCY, ProviderHeaders.apply(green, SubscriptionParser.parseMeta(mapOf("ping-color" to "latency"))).pingColor)
        assertEquals(PingColor.AVAILABILITY, green.pingColorFor(PingColorChoice.PROVIDER))
        assertEquals(PingColor.LATENCY, green.pingColorFor(PingColorChoice.LATENCY))
        assertEquals(PingColor.LATENCY, base.pingColorFor(PingColorChoice.PROVIDER))
        assertEquals(PingColor.AVAILABILITY, base.pingColorFor(PingColorChoice.AVAILABILITY))
        assertEquals(PingColorChoice.PROVIDER, AppSettings(MemoryStore()).pingColorChoice.value)
    }

    @Test
    fun `migration keeps a user's icon and lets everyone else follow providers`() {
        fun migrated(old: String?, reset: Boolean): PingResultChoice {
            val store = MemoryStore()
            if (old != null) store.values["ping_result"] = old
            if (reset) store.values["ping_result_reset_v2"] = true
            return AppSettings(store).apply { migratePingResult() }.pingResultChoice.value
        }
        assertEquals(PingResultChoice.ICON, migrated("ICON", reset = true))
        assertEquals(PingResultChoice.PROVIDER, migrated("TIME", reset = true))
        assertEquals(PingResultChoice.PROVIDER, migrated(null, reset = false))
        // Before the old reset an icon may have been a provider's.
        assertEquals(PingResultChoice.PROVIDER, migrated("ICON", reset = false))
    }
}
