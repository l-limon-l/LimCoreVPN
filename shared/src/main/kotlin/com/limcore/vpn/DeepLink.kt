package com.limcore.vpn

import java.net.URLDecoder

/**
 * App links in Happ's format, accepted as happ://…, limcore://… and incy://… (from provider pages,
 * QR codes, automation apps): add/<subscription or config>, routing/add|onadd/<profile>, routing/off,
 * connect, disconnect, toggle (each also *_without_ui), open, close; and v2RayTun's
 * v2raytun://import_route/<routing> (read as routing/add).
 */
sealed interface DeepLink {
    data class Add(val payload: String) : DeepLink

    /** routing/off: no routing profile applies. */
    data object RoutingOff : DeepLink

    /** [activate]: routing/onadd also makes the profile the active one. */
    data class AddRouting(val payload: String, val activate: Boolean) : DeepLink {
        /** The link as RoutingImport.parse reads it. */
        val link: String get() = "happ://routing/${if (activate) "onadd" else "add"}/$payload"
    }

    data class Vpn(val action: VpnAction, val withUi: Boolean) : DeepLink

    data object Open : DeepLink

    /** Opens the QR scanner (the app shortcut). */
    data object Scan : DeepLink

    data class Close(val withUi: Boolean) : DeepLink

    /** Happ's encrypted links (crypt…) need Happ's private key; they can't be read by other apps. */
    data object Encrypted : DeepLink

    enum class VpnAction { CONNECT, DISCONNECT, TOGGLE }

    companion object {
        val SCHEMES = setOf("happ", "limcore", "incy", "v2raytun")

        fun parse(link: String): DeepLink? {
            val text = link.trim()
            val scheme = text.substringBefore("://", "").lowercase()
            if (scheme !in SCHEMES) return null
            val rest = text.substringAfter("://")
            val host = rest.substringBefore('/').substringBefore('?').lowercase()
            val payload = rest.substringAfter('/', "")
            val withUi = !host.endsWith("_without_ui")
            if (scheme == "v2raytun") {
                return payload.takeIf { host == "import_route" && it.isNotBlank() }?.let { AddRouting(decodeIfEncoded(it), activate = false) }
            }
            return when (host.removeSuffix("_without_ui")) {
                "add" -> payload.takeIf { it.isNotBlank() }?.let { Add(decodeIfEncoded(it)) }
                "routing" -> {
                    val action = payload.substringBefore('/').lowercase()
                    val data = decodeIfEncoded(payload.substringAfter('/', ""))
                    when {
                        action == "off" -> RoutingOff
                        data.isBlank() -> null
                        action == "add" -> AddRouting(data, activate = false)
                        action == "onadd" -> AddRouting(data, activate = true)
                        else -> null
                    }
                }
                "connect" -> Vpn(VpnAction.CONNECT, withUi)
                "disconnect" -> Vpn(VpnAction.DISCONNECT, withUi)
                "toggle" -> Vpn(VpnAction.TOGGLE, withUi)
                "open" -> Open
                "scan" -> Scan
                "close" -> Close(withUi)
                else -> if (host.startsWith("crypt")) Encrypted else null
            }
        }

        /** "https%3A%2F%2F…" is decoded; an already plain URL keeps its own %-escapes. */
        private fun decodeIfEncoded(value: String): String =
            if ("://" !in value && "%3A" in value.uppercase()) {
                runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            } else {
                value
            }
    }
}
