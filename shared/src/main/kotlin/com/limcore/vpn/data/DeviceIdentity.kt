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
        hwid = custom.hwid.trim().ifEmpty { hwid },
        os = custom.os.trim().ifEmpty { os },
        osVersion = custom.osVersion.trim().ifEmpty { osVersion },
        model = custom.model.trim().ifEmpty { model },
    )

    companion object {
        /** Nothing replaced. */
        val NONE = DeviceIdentity("", "", "", "")

        /** 16 random hex digits, the length of our own HWID. */
        fun randomHwid(): String {
            val bytes = ByteArray(8).also(SecureRandom()::nextBytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /** HTTP header values must be printable ASCII. */
        fun isValidValue(value: String) = value.all { it in ' '..'~' }
    }
}
