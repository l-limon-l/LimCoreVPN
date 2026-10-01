package com.limcore.desktop.core

import com.limcore.desktop.AppPaths
import com.sun.jna.Native
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.ShellAPI
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The LimCore service's named pipe (native/libcore/cmd/limcore-core/service_windows.go):
 * one request line in, one response line out per connection.
 */
object ServicePipe {
    private const val PATH = """\\.\pipe\limcore"""

    /** The service's Xray logs: %ProgramData%\LimCore\logs. */
    val logsDir: File
        get() = File(System.getenv("ProgramData") ?: """C:\ProgramData""", """LimCore\logs""")

    /** Sends [request] and returns the response line; retries while all pipe instances are busy. */
    fun exchange(request: String): String {
        var lastError: Exception? = null
        repeat(40) {
            try {
                RandomAccessFile(PATH, "rw").use { pipe ->
                    pipe.write((request + "\n").toByteArray(Charsets.UTF_8))
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = pipe.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (buffer[n - 1] == '\n'.code.toByte()) break
                    }
                    return out.toString(Charsets.UTF_8).trim()
                }
            } catch (e: FileNotFoundException) {
                // "All pipe instances are busy" or the service is just starting.
                lastError = e
                Thread.sleep(50)
            }
        }
        throw CoreException("LimCore service is not available: ${lastError?.message}")
    }

    /** Whether the service answers now. */
    fun reachable(): Boolean = runCatching { exchange("""{"id":0,"method":"version"}""").contains("\"result\"") }.getOrDefault(false)
}

/** Installing, updating and removing the LimCore service (each asks for administrator rights once). */
object ServiceManager {
    private const val NAME = "LimCoreService"

    enum class State { NOT_INSTALLED, RUNNING, NEEDS_UPDATE, STOPPED }

    val installDir: File
        get() = File(System.getenv("ProgramFiles") ?: """C:\Program Files""", """LimCore\core""")

    val isInstalled: Boolean
        get() = runCatching {
            Advapi32Util.registryKeyExists(WinReg.HKEY_LOCAL_MACHINE, """SYSTEM\CurrentControlSet\Services\$NAME""")
        }.getOrDefault(false)

    fun state(): State = when {
        !isInstalled -> State.NOT_INSTALLED
        !ServicePipe.reachable() -> State.STOPPED
        isOutdated() -> State.NEEDS_UPDATE
        else -> State.RUNNING
    }

    /** The installed core differs from the one this app ships (the app was updated). */
    fun isOutdated(): Boolean {
        val installed = File(installDir, AppPaths.CORE_EXE)
        val bundled = AppPaths.coreExe
        if (!installed.exists() || !bundled.exists()) return false
        return sha256(installed) != sha256(bundled)
    }

    /** Copies the core into Program Files and registers the service (UAC prompt). */
    fun install(): Boolean = runElevated("-install \"${AppPaths.coreDir.absolutePath}\"")

    fun uninstall(): Boolean = runElevated("-uninstall")

    private interface Shell : StdCallLibrary {
        fun ShellExecuteExW(info: ShellAPI.SHELLEXECUTEINFO): Boolean
    }

    private val shell by lazy { Native.load("shell32", Shell::class.java, W32APIOptions.UNICODE_OPTIONS) }

    /** Runs limcore-core.exe with [args] as administrator and waits; true if it succeeded. */
    private fun runElevated(args: String): Boolean {
        val info = ShellAPI.SHELLEXECUTEINFO().apply {
            fMask = SEE_MASK_NOCLOSEPROCESS
            lpVerb = "runas"
            lpFile = AppPaths.coreExe.absolutePath
            lpParameters = args
            lpDirectory = AppPaths.coreDir.absolutePath
            nShow = 0
        }
        if (!shell.ShellExecuteExW(info)) {
            AppLog.e("$args: not started (UAC declined?)", tag = AppLog.Tag.SERVICE)
            return false
        }
        val process = info.hProcess ?: return false
        try {
            Kernel32.INSTANCE.WaitForSingleObject(process, WinBase.INFINITE)
            val code = IntByReference()
            Kernel32.INSTANCE.GetExitCodeProcess(process, code)
            AppLog.i("$args: exit code ${code.value}", AppLog.Tag.SERVICE)
            return code.value == 0
        } finally {
            Kernel32.INSTANCE.CloseHandle(process)
        }
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private const val SEE_MASK_NOCLOSEPROCESS = 0x00000040
}
