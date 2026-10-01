package com.limcore.desktop.data

import com.limcore.vpn.data.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How traffic reaches the core on Windows; Happ's two switches (Settings → Advanced:
 * "System proxy" and "TUN") as one value.
 */
enum class TunnelMode(val usesTun: Boolean, val setsSystemProxy: Boolean) {
    /** Both: the TUN carries every app, the system proxy is set as well (Happ's "Смешанный"). */
    MIXED(true, true),

    /** Windows system proxy → the core's HTTP inbound; no administrator rights needed. */
    SYSTEM_PROXY(false, true),

    /** Xray's tun inbound (Wintun) with system routes; needs the LimCore service. The default. */
    TUN(true, false),

    /** Only the local SOCKS/HTTP inbounds; apps are pointed at them by hand. */
    PROXY_ONLY(false, false),
    ;

    companion object {
        fun of(tun: Boolean, systemProxy: Boolean) = entries.first { it.usesTun == tun && it.setsSystemProxy == systemProxy }
    }
}

/** Preferences only the desktop app has; the shared ones live in AppSettings (same store). */
class DesktopSettings(private val prefs: KeyValueStore) {
    private val all = mutableListOf<Pref<*>>()

    val tunnelMode = enumPref("desktop_tunnel_mode", TunnelMode.TUN)

    /** System proxy: local addresses (<local>, private networks) bypass it. */
    val bypassLocal = boolPref("desktop_bypass_local", true)

    /** System proxy exceptions, separated by semicolons (Windows' own syntax). */
    val proxyExceptions = stringPref("desktop_proxy_exceptions", "")

    /** Closing the window hides it to the tray instead of quitting. */
    val closeToTray = boolPref("desktop_close_to_tray", true)

    /** Interface scale in percent. */
    val uiScale = intPref("desktop_ui_scale", 100)

    /** Skia's renderer (Happ's "Графический бэкенд"): DEFAULT, DIRECT3D, OPENGL or SOFTWARE; applies on restart. */
    val renderApi = stringPref("desktop_render_api", "DEFAULT")

    /** The TUN adapter announces a DNS server (Happ's "Включить DNS для TUN" for Xray TUN). */
    val tunDns = boolPref("desktop_tun_dns", true)

    /** The side panel shows labels (Happ's arrow at its top). */
    val railExpanded = boolPref("desktop_rail_expanded", false)

    /** Happ's "Запуск в свернутом режиме": started with Windows, the app stays in the tray. */
    val startMinimized = boolPref("desktop_start_minimized", true)

    /** The onboarding "paste" card was dismissed or used. */
    val onboarded = boolPref("desktop_onboarded", false)

    fun reset() = all.forEach { it.reload() }

    inner class Pref<T>(private val read: () -> T, private val write: KeyValueStore.Editor.(T) -> Unit) {
        private val flow = MutableStateFlow(read())
        val state: StateFlow<T> = flow.asStateFlow()
        val value: T get() = flow.value

        init {
            all += this
        }

        fun set(value: T) {
            prefs.edit { write(value) }
            flow.value = value
        }

        fun reload() {
            flow.value = read()
        }
    }

    private fun boolPref(key: String, default: Boolean) = Pref({ prefs.getBoolean(key, default) }) { putBoolean(key, it) }

    private fun intPref(key: String, default: Int) = Pref({ prefs.getInt(key, default) }) { putInt(key, it) }

    private fun stringPref(key: String, default: String) = Pref({ prefs.getString(key, null) ?: default }) { putString(key, it) }

    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E) = Pref(
        read = { prefs.getString(key, null)?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: default },
        write = { putString(key, it.name) },
    )

    companion object {
        val UI_SCALES = listOf(80, 90, 100, 110, 125, 150)
        val RENDER_APIS = listOf("DEFAULT", "DIRECT3D", "OPENGL", "SOFTWARE")
    }
}
