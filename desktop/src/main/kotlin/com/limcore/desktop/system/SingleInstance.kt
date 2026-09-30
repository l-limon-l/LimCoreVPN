package com.limcore.desktop.system

import com.limcore.desktop.AppPaths
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * One running app per user. The first instance listens on a loopback port written to a
 * file; a second one hands its arguments (a limcore:// link, or nothing = "show the
 * window") to it and exits.
 */
object SingleInstance {
    private val portFile: File get() = File(AppPaths.dataDir, "instance.port")

    /** Sends [args] to a running instance; true if there was one. */
    fun forwardToRunning(args: Array<String>): Boolean {
        val port = portFile.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull() ?: return false
        return runCatching {
            Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                socket.soTimeout = 2000
                socket.getOutputStream().bufferedWriter().apply {
                    write(TOKEN + "\n")
                    args.forEach { write(it.replace("\n", " ") + "\n") }
                    flush()
                }
                socket.shutdownOutput()
                socket.getInputStream().read() == 1
            }
        }.getOrDefault(false)
    }

    /** Becomes the running instance; [onArgs] gets the arguments of later launches. */
    fun listen(onArgs: (List<String>) -> Unit) {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        portFile.writeText(server.localPort.toString())
        thread(name = "single-instance", isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use {
                        val lines = it.getInputStream().bufferedReader().readLines()
                        if (lines.firstOrNull() != TOKEN) return@use
                        it.getOutputStream().write(1)
                        onArgs(lines.drop(1))
                    }
                }
            }
        }
    }

    private const val TOKEN = "limcore-instance-v1"
}
