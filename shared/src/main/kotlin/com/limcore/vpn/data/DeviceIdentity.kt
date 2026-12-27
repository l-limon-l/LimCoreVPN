package com.limcore.vpn.data

import java.security.SecureRandom

/**
 * What a subscription request says about the device (x-hwid, x-device-os, x-ver-os,
 * x-device-model). The user can replace any of it in Settings → About, so panels count
 * this phone as another device.
 */
data class DeviceIdentity(val hwid: String, val os: String, val osVersion: String, val model: String) {

    /** This device with the non-blank values of [custom] put in. */
    fun overriddenBy(custom: DeviceIdentity) = DeviceIdentity(
        hwid = normalizeValue(custom.hwid).ifEmpty { hwid },
        os = normalizeValue(custom.os).ifEmpty { os },
        osVersion = normalizeValue(custom.osVersion).ifEmpty { osVersion },
        model = normalizeValue(custom.model).ifEmpty { model },
    )

    companion object {
        /** Nothing replaced. */
        val NONE = DeviceIdentity("", "", "", "")

        /** 16 random hex digits, the length of our own HWID. */
        fun randomHwid(): String {
            val bytes = ByteArray(8).also(SecureRandom()::nextBytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        // Pasted device names often contain typographic spaces and invisible wrap hints.
        // Leave controls and non-ASCII letters visible to validation. Never guess a lookalike.
        private fun headerChar(c: Char): Char? = when {
            c == '\u200b' || c == '\ufeff' || c == '\u2060' -> null
            c.category == CharCategory.SPACE_SEPARATOR -> ' '
            else -> c
        }

        fun normalizeValue(value: String) = buildString(value.length) {
            for (c in value) headerChar(c)?.let { append(it) }
        }.trim(' ')

        /** One-based position in the editor. Zero means the normalized value is printable ASCII. */
        fun invalidPosition(value: String) = value.indexOfFirst { (headerChar(it) ?: ' ') !in ' '..'~' } + 1

        fun isValidValue(value: String) = invalidPosition(value) == 0
    }
}
