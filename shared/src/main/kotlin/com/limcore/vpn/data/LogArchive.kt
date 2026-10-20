package com.limcore.vpn.data

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Full support logs, including access logs and rotated files. UI tail limits do not apply. */
object LogArchive {
    fun write(output: File, summary: String, sources: Map<String, File>) {
        try {
            ZipOutputStream(output.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("summary.txt"))
                zip.write(summary.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                for ((prefix, source) in sources) {
                    if (!source.exists() || Files.isSymbolicLink(source.toPath())) continue
                    val files = if (source.isDirectory) source.walkTopDown()
                        .onEnter { !Files.isSymbolicLink(it.toPath()) }.filter { it.isFile }.toList()
                    else listOf(source)
                    for (file in files.sortedBy { it.path }) {
                        if (Files.isSymbolicLink(file.toPath())) continue
                        val name = if (source.isDirectory) "$prefix/${file.relativeTo(source).invariantSeparatorsPath}" else prefix
                        zip.putNextEntry(ZipEntry(name))
                        file.inputStream().buffered().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
        } catch (error: Exception) {
            output.delete()
            throw error
        }
    }
}
