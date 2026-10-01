package com.limcore.desktop.system

import com.limcore.desktop.core.AppLog
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.platform.win32.WinReg
import java.io.File

/** Administrator rights, autostart and machine identity. */
object WindowsSystem {
    private const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val RUN_VALUE = "LimCore"
    const val AUTOSTART_ARG = "--autostart"
    private const val SW_SHOWNORMAL = 1

    private interface Shell : StdCallLibrary {
        fun IsUserAnAdmin(): Boolean
        fun ShellExecuteW(hwnd: Pointer?, verb: WString, file: WString, params: WString?, dir: WString?, show: Int): Pointer?
    }

    private val shell by lazy { Native.load("shell32", Shell::class.java) }

    val isAdmin: Boolean by lazy { runCatching { shell.IsUserAnAdmin() }.getOrDefault(false) }

    /** The command that started this app: LimCore.exe when installed, java.exe with arguments in development. */
    private val selfCommand: Pair<String, List<String>>?
        get() {
            val info = ProcessHandle.current().info()
            val command = info.command().orElse(null) ?: return null
            return command to info.arguments().map { it.toList() }.orElse(emptyList())
        }

    /** Whether this is the installed app (not `gradlew run`), so it can be registered with Windows. */
    val isPackaged: Boolean get() = selfCommand?.first?.endsWith("LimCore.exe", ignoreCase = true) == true

    /**
     * Starts another copy of the app with administrator rights (the UAC prompt); true if
     * it was launched, then this one should quit.
     */
    fun relaunchAsAdmin(extraArgs: List<String> = emptyList()): Boolean {
        val (command, args) = selfCommand ?: return false
        val params = (args + extraArgs).joinToString(" ") { quote(it) }
        val result = shell.ShellExecuteW(null, WString("runas"), WString(command), WString(params), WString(File(".").absolutePath), SW_SHOWNORMAL)
        val code = result?.let(Pointer::nativeValue) ?: 0
        AppLog.i("relaunch as administrator: $code", AppLog.Tag.INIT)
        return code > 32
    }

    private fun quote(arg: String) = if (arg.any { it == ' ' || it == '"' }) "\"" + arg.replace("\"", "\\\"") + "\"" else arg

    var launchAtLogin: Boolean
        get() = runCatching { Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN_KEY, RUN_VALUE) }.getOrDefault(false)
        set(value) {
            runCatching {
                if (value) {
                    val exe = selfCommand?.first?.takeIf { isPackaged } ?: return
                    Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, RUN_VALUE, "\"$exe\" $AUTOSTART_ARG")
                } else if (launchAtLogin) {
                    Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, RUN_VALUE)
                }
            }.onFailure { AppLog.e("autostart", it, AppLog.Tag.INIT) }
        }

    /** Registers limcore:// links for the current user so they open this app. */
    fun registerUrlScheme() {
        val exe = selfCommand?.first?.takeIf { isPackaged } ?: return
        runCatching {
            val root = "Software\\Classes\\limcore"
            Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$root\\shell\\open\\command")
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, root, "", "URL:LimCore")
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, root, "URL Protocol", "")
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$root\\shell\\open\\command", "", "\"$exe\" \"%1\"")
        }.onFailure { AppLog.e("url scheme", it, AppLog.Tag.INIT) }
    }

    private interface Dwm : StdCallLibrary {
        fun DwmSetWindowAttribute(hwnd: Pointer, attribute: Int, value: com.sun.jna.ptr.IntByReference, size: Int): Int
    }

    private val dwm by lazy { Native.load("dwmapi", Dwm::class.java) }

    /** Dark or light native title bar (DWMWA_USE_IMMERSIVE_DARK_MODE) to match the app theme. */
    fun setDarkTitleBar(window: java.awt.Window, dark: Boolean) {
        runCatching {
            val hwnd = Native.getWindowPointer(window) ?: return
            dwm.DwmSetWindowAttribute(hwnd, 20, com.sun.jna.ptr.IntByReference(if (dark) 1 else 0), 4)
        }
    }

    /** Stable id of this Windows installation (MachineGuid). */
    val machineId: String by lazy {
        runCatching {
            Advapi32Util.registryGetStringValue(WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\Microsoft\\Cryptography", "MachineGuid")
        }.getOrDefault(System.getProperty("user.name") + System.getenv("COMPUTERNAME"))
    }

    /** "11_10.0.26300" like Happ's x-ver-os. */
    val osVersion: String by lazy {
        val build = runCatching {
            Advapi32Util.registryGetStringValue(WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion", "CurrentBuild")
        }.getOrNull()
        val major = if ((build?.toIntOrNull() ?: 0) >= 22000) "11" else "10"
        "${major}_10.0.${build ?: "0"}"
    }

    val model: String by lazy { (System.getenv("COMPUTERNAME") ?: "PC") + "_" + (System.getProperty("os.arch") ?: "x86_64").replace("amd64", "x86_64") }
}
