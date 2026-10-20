package com.limcore.vpn.data

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

class LogArchiveTest {
    @Test fun exportsCompleteBinaryFilesLevelsRotationsAndSeparateSources() {
        val root = Files.createTempDirectory("limcore-logs").toFile()
        try {
            val app = File(root, "app").apply { mkdirs() }
            val service = File(root, "service").apply { mkdirs() }
            val large = ByteArray(9_000_123) { (it % 251).toByte() }
            File(service, "xray-error.log").writeBytes(large)
            File(app, "xray-error.log").writeText("[Info] first\n[Debug] full\n")
            File(service, "xray-access.log").writeText("dl.flathub.org\n")
            File(service, "xray-error.log.1").writeText("old\n")
            File(service, "provider/console.log").apply { parentFile.mkdirs(); writeText("provider\n") }
            File(app, "empty.log").writeBytes(byteArrayOf())
            val output = File(root, "report.zip")
            LogArchive.write(output, "summary", mapOf("app" to app, "service" to service, "missing" to File(root, "missing")))
            ZipFile(output).use { zip ->
                assertArrayEquals(large, zip.getInputStream(zip.getEntry("service/xray-error.log")).readBytes())
                for (source in listOf(app, service)) for (file in source.walkTopDown().filter { it.isFile }) {
                    val name = "${source.name}/${file.relativeTo(source).invariantSeparatorsPath}"
                    assertArrayEquals(file.readBytes(), zip.getInputStream(zip.getEntry(name)).readBytes())
                }
                assertEquals("summary", zip.getInputStream(zip.getEntry("summary.txt")).reader().readText())
            }
        } finally { root.deleteRecursively() }
    }
}
