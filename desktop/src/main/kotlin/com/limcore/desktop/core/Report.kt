package com.limcore.desktop.core

import com.limcore.desktop.AppPaths
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.system.WindowsSystem
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A support report (Ctrl+R on the Logs screen, as in Happ): the logs and a summary of the
 * setup in a zip in Downloads. Server configs, credentials and the connection log (the
 * sites that were visited) stay out of it.
 */
object Report {
    fun create(app: DesktopApp): File {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val downloads = File(System.getProperty("user.home"), "Downloads").takeIf { it.isDirectory } ?: AppPaths.dataDir
        val out = File(downloads, "LimCore-report-$stamp.zip")
        ZipOutputStream(out.outputStream()).use { zip ->
            fun add(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            fun addFile(name: String, file: File) {
                if (file.exists()) add(name, file.readText(Charsets.UTF_8).takeLast(2_000_000))
            }
            add("summary.txt", summary(app))
            addFile("app.log", AppLog.file)
            // At "info" Xray's log names every site that was opened; only its warnings and errors go in.
            File(CoreClient.logsDir, "xray-error.log").takeIf { it.exists() }?.let { log ->
                add("xray-warnings.log", log.readLines().filter { "[Warning]" in it || "[Error]" in it }.takeLast(5000).joinToString("\n"))
            }
            addFile("service.log", File(ServicePipe.logsDir, "service.log"))
            addFile("core-console.log", File(AppPaths.logsDir, "core-console.log"))
        }
        AppLog.i("report saved: $out")
        return out
    }

    private fun summary(app: DesktopApp): String {
        val s = app.settings
        val d = app.desktop
        val data = app.repository.data.value
        val status = app.connection.status.value
        return buildString {
            appendLine("LimCore ${DesktopApp.APP_VERSION}, Xray ${CoreClient.xrayVersion}")
            appendLine("Windows ${WindowsSystem.osVersion}, ${System.getProperty("os.arch")}, Java ${System.getProperty("java.version")}")
            appendLine("Administrator: ${WindowsSystem.isAdmin}, installed build: ${WindowsSystem.isPackaged}")
            appendLine("Service: ${app.serviceState.value}, core via service: ${CoreClient.viaService}")
            appendLine("Connection: ${status.state} ${status.mode ?: ""} ${status.error ?: ""}")
            appendLine("Mode: ${d.tunnelMode.value}, IP: ${s.ipMode.value}, MTU: ${s.vpnMtu.value}, DNS: ${s.vpnDns.value}")
            appendLine("Sniffing: ${s.sniffing.value}, local DNS: ${s.localDns.value}, fragmentation: ${s.fragment.value.enabled}, mux: ${s.mux.value.enabled}")
            appendLine("Local SOCKS: ${s.localSocks.value} :${s.localSocksPort.value} ${s.socksAuth.value}, HTTP: ${s.localHttp.value} :${s.localHttpPort.value} ${s.httpAuth.value}")
            appendLine("Routing profile: ${s.routing.value.active?.name ?: "none"}, excluded routes: ${s.excludedRoutes.value.lines().count { it.isNotBlank() }}")
            appendLine("Ping: ${s.pingType.value} ${s.pingMode.value}, timeout ${s.pingTimeoutSeconds.value} s")
            appendLine("Subscriptions: ${data.subscriptions.size}, servers: ${data.profiles.size}")
            data.subscriptions.forEach { sub ->
                val updated = if (sub.updatedAt > 0) java.text.SimpleDateFormat("dd.MM.yyyy HH:mm").format(java.util.Date(sub.updatedAt)) else "never"
                appendLine("  - ${sub.title}: ${data.profiles.count { it.subscriptionId == sub.id }} servers, updated $updated")
            }
        }
    }
}
