package com.limcore.vpn.data

import com.limcore.vpn.DeepLink
import java.net.URI
import java.util.Base64

/** What a pasted or added subscription link may carry (the Qt client's SubscriptionChoices.h). */
object SubscriptionLinks {
    private val base64Chars = Regex("^[A-Za-z0-9+/=_-]+$")

    /** Check the address before dismissing the subscription editor. */
    fun validAddress(text: String): Boolean = host(text) != null

    /** A provider may supply a new host and port, but not a path, query or user info. */
    internal fun validDomain(text: String): Boolean =
        text.none { it in "/?#@\\" } && validAddress("https://$text")

    /** Do not use the query string, user info or port as the initial display name. */
    internal fun host(text: String): String? {
        if (text.isBlank() || text.any { it.isWhitespace() || it.code < 32 }) return null
        return runCatching {
            val url = URI(text)
            if (url.scheme != "https" && url.scheme != "http" || url.rawAuthority.isNullOrBlank()) return null
            val address = url.toURL()
            if (address.port != -1 && address.port !in 1..65535) return null
            address.host.removeSurrounding("[", "]").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Unwrap a single provider link or a base64-encoded URL (standard or URL-safe, padding optional).
     * Only accept HTTP(S) subscriptions here. Pasting a command never dispatches it.
     */
    fun decoded(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 8192) return text
        if ("://" in trimmed) {
            val link = DeepLink.parse(trimmed) as? DeepLink.Add
            return link?.payload?.takeIf(::validAddress) ?: text
        }
        if (!base64Chars.matches(trimmed)) return text
        val urlSafe = '-' in trimmed || '_' in trimmed
        val bytes = try {
            val unpadded = trimmed.trimEnd('=')
            (if (urlSafe) Base64.getUrlDecoder() else Base64.getDecoder()).decode(unpadded)
        } catch (_: IllegalArgumentException) {
            return text
        }
        val link = String(bytes, Charsets.UTF_8).trim()
        return if (validAddress(link)) link else text
    }

    /**
     * B4: a subscription link that asks for a full reset of the app carries the query parameter
     * reset-app=1 (or true/yes). Returns the link without it (that is what gets added, so the reset
     * can't repeat), or null for an ordinary link or anything that isn't one http(s) link.
     */
    fun resetDemand(text: String): String? {
        val trimmed = text.trim()
        if (!(trimmed.startsWith("https://") || trimmed.startsWith("http://"))) return null
        val queryStart = trimmed.indexOf('?')
        if (queryStart < 0 || trimmed.indexOf('#') in 0 until queryStart || !validAddress(trimmed)) return null
        val fragmentStart = trimmed.indexOf('#', queryStart).let { if (it < 0) trimmed.length else it }
        val pairs = trimmed.substring(queryStart + 1, fragmentStart).split('&').filter { it.isNotEmpty() }
        val mark = pairs.firstOrNull { it.substringBefore('=') == "reset-app" } ?: return null
        if (mark.substringAfter('=', "").lowercase() !in setOf("1", "true", "yes")) return null
        val kept = pairs.filterNot { it.substringBefore('=') == "reset-app" }
        return trimmed.substring(0, queryStart) + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + trimmed.substring(fragmentStart)
    }
}
