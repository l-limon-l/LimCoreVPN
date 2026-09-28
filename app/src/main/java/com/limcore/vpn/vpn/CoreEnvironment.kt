package com.limcore.vpn.vpn

import android.content.Context
import java.io.File

/** Prepares what Xray needs on disk before its first start in this process. */
object CoreEnvironment {

    private const val ASSET_DIR = "xray"
    private var prepared = false

    /** Copies bundled geoip/geosite data when the app was installed or updated. Blocking. */
    @Synchronized
    fun prepare(context: Context) {
        if (prepared) return
        val dir = File(context.filesDir, ASSET_DIR).apply { mkdirs() }
        val installedAt = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        val marker = File(dir, ".installed")
        if (!marker.exists() || marker.readText() != installedAt) {
            context.assets.list(ASSET_DIR).orEmpty().forEach { name ->
                context.assets.open("$ASSET_DIR/$name").use { input ->
                    File(dir, name).outputStream().use { input.copyTo(it) }
                }
            }
            marker.writeText(installedAt)
        }
        libcore.Libcore.setup(dir.absolutePath)
        prepared = true
    }

    /** A bundled geo file as copied to app storage. */
    fun bundledFile(context: Context, name: String) = File(File(context.filesDir, ASSET_DIR), name)

    /** Points Xray at a routing profile's own geo files, or back at the bundled ones. */
    fun useAssets(context: Context, dir: File?) {
        prepare(context)
        libcore.Libcore.setup((dir ?: File(context.filesDir, ASSET_DIR)).absolutePath)
    }
}
