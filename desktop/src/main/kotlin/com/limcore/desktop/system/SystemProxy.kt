package com.limcore.desktop.system

import com.limcore.desktop.AppPaths
import com.limcore.desktop.core.AppLog
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The Windows (WinINet) system proxy of the current user: what browsers and most apps
 * use. The previous settings are saved to a file before they're changed, so they come
 * back even if the app was killed while connected.
 */
object SystemProxy {
    private const val KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"
    private const val INTERNET_OPTION_SETTINGS_CHANGED = 39
    private const val INTERNET_OPTION_REFRESH = 37

    /** Networks that never go through the proxy when "bypass local addresses" is on. */
    private val LOCAL = listOf(
        "localhost", "127.*", "10.*", "172.16.*", "172.17.*", "172.18.*", "172.19.*", "172.20.*", "172.21.*",
        "172.22.*", "172.23.*", "172.24.*", "172.25.*", "172.26.*", "172.27.*", "172.28.*", "172.29.*",
        "172.30.*", "172.31.*", "192.168.*", "<local>",
    )

    @Serializable
    private data class Backup(val enabled: Int, val server: String?, val override: String?, val autoConfigUrl: String?)

    private val backupFile: File get() = File(AppPaths.dataDir, "proxy-backup.json")

    private interface WinInet : StdCallLibrary {
        fun InternetSetOptionW(handle: Pointer?, option: Int, buffer: Pointer?, length: Int): Boolean
    }

    private val wininet by lazy { Native.load("wininet", WinInet::class.java, W32APIOptions.DEFAULT_OPTIONS) }

    /** Points the system proxy at 127.0.0.1:[httpPort]. */
    fun enable(httpPort: Int, bypassLocal: Boolean, exceptions: String) {
        if (!backupFile.exists()) {
            val backup = Backup(
                enabled = readInt("ProxyEnable") ?: 0,
                server = readString("ProxyServer"),
                override = readString("ProxyOverride"),
                autoConfigUrl = readString("AutoConfigURL"),
            )
            backupFile.writeText(Json.encodeToString(Backup.serializer(), backup))
        }
        val bypass = (if (bypassLocal) LOCAL else emptyList()) +
            exceptions.split(';', '\n', ',').map { it.trim() }.filter { it.isNotEmpty() }
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyServer", "127.0.0.1:$httpPort")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyOverride", bypass.distinct().joinToString(";"))
        Advapi32Util.registrySetIntValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyEnable", 1)
        // A PAC script would take precedence over the manual proxy.
        if (readString("AutoConfigURL") != null) Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, KEY, "AutoConfigURL")
        notifyChanged()
        AppLog.i("system proxy set to 127.0.0.1:$httpPort, bypass: ${bypass.size} entries", AppLog.Tag.PROXY)
    }

    /** Puts back what was there before [enable], if anything was changed. */
    fun restore() {
        val file = backupFile
        if (!file.exists()) return
        try {
            val backup = Json.decodeFromString(Backup.serializer(), file.readText())
            Advapi32Util.registrySetIntValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyEnable", backup.enabled)
            writeOrDelete("ProxyServer", backup.server)
            writeOrDelete("ProxyOverride", backup.override)
            writeOrDelete("AutoConfigURL", backup.autoConfigUrl)
            notifyChanged()
            AppLog.i("system proxy restored (enabled=${backup.enabled}, server=${backup.server ?: "-"})", AppLog.Tag.PROXY)
        } catch (e: Exception) {
            AppLog.e("restoring system proxy", e, AppLog.Tag.PROXY)
            runCatching {
                Advapi32Util.registrySetIntValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyEnable", 0)
                notifyChanged()
            }
        } finally {
            file.delete()
        }
    }

    /** A backup left behind means the app ended without restoring (crash, power loss). */
    val hasStaleBackup: Boolean get() = backupFile.exists()

    private fun writeOrDelete(name: String, value: String?) {
        if (value != null) {
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, KEY, name, value)
        } else if (readString(name) != null) {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, KEY, name)
        }
    }

    private fun readString(name: String): String? = runCatching {
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, KEY, name)) {
            Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, KEY, name)
        } else {
            null
        }
    }.getOrNull()

    private fun readInt(name: String): Int? = runCatching {
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, KEY, name)) {
            Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, KEY, name)
        } else {
            null
        }
    }.getOrNull()

    /** Tells running programs (browsers) to re-read the proxy settings. */
    private fun notifyChanged() {
        runCatching {
            wininet.InternetSetOptionW(null, INTERNET_OPTION_SETTINGS_CHANGED, null, 0)
            wininet.InternetSetOptionW(null, INTERNET_OPTION_REFRESH, null, 0)
        }.onFailure { AppLog.e("InternetSetOption", it, AppLog.Tag.PROXY) }
    }
}
