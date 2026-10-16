package com.limcore.vpn.vpn

import android.content.Context
import com.limcore.vpn.R
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * byedpi (ciadpi, github.com/hufrea/byedpi, MIT), Happ's "AntiFilter": a local SOCKS5 proxy that
 * splits, reorders and fakes the first packets of connections so DPI doesn't recognise them.
 * Xray's proxy outbounds dial the servers through it (XrayConfigBuilder.BYEDPI_TAG).
 *
 * It runs as a separate process from nativeLibraryDir (built as libbyedpi.so, see app/build.gradle.kts).
 * The app's own UID is always outside the VPN, so its connections go straight to the network.
 */
object Byedpi {

    private var process: Process? = null

    /** Starts byedpi with the user's [args] on a free loopback port and returns the port. */
    @Synchronized
    fun start(context: Context, args: String): Int {
        stop()
        val binary = File(context.applicationInfo.nativeLibraryDir, "libbyedpi.so")
        check(binary.exists()) { context.getString(R.string.byedpi_failed) }
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        // Ours go last: getopt keeps the last value, so the listening address can't be moved.
        val command = listOf(binary.path) + splitArgs(args) + listOf("--ip", "127.0.0.1", "--port", port.toString())
        AppLog.i("byedpi: ${command.drop(1).joinToString(" ")}")
        val started = ProcessBuilder(command).redirectErrorStream(true).start()
        process = started
        thread(name = "byedpi-log", isDaemon = true) {
            runCatching {
                started.inputStream.bufferedReader().forEachLine { AppLog.i("byedpi: $it") }
            }
        }
        // Wait until it listens (or has quit on bad arguments).
        repeat(50) {
            if (!started.isAlive) {
                AppLog.i("byedpi exited with ${started.exitValue()}")
                error(context.getString(R.string.byedpi_failed))
            }
            val listening = runCatching {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 100) }
            }.isSuccess
            if (listening) return port
            Thread.sleep(40)
        }
        stop()
        error(context.getString(R.string.byedpi_failed))
    }

    @Synchronized
    fun stop() {
        process?.let {
            it.destroy()
            runCatching { it.waitFor() }
        }
        process = null
    }

    /** A command line split like a shell would: spaces separate, quotes group. */
    fun splitArgs(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var any = false
        for (c in line) {
            when {
                quote != null && c == quote -> quote = null
                quote != null -> current.append(c)
                c == '"' || c == '\'' -> {
                    quote = c
                    any = true
                }
                c.isWhitespace() -> {
                    if (any || current.isNotEmpty()) result += current.toString()
                    current.clear()
                    any = false
                }
                else -> current.append(c)
            }
        }
        if (any || current.isNotEmpty()) result += current.toString()
        return result
    }
}
