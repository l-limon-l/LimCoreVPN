package com.limcore.desktop

import java.io.File

/** Where the desktop app keeps its data and finds the files it ships with. */
object AppPaths {
    /** %APPDATA%\LimCore: settings, servers, traffic statistics, logs. */
    val dataDir: File by lazy {
        val base = System.getenv("APPDATA")?.let(::File) ?: File(System.getProperty("user.home"), ".config")
        File(base, "LimCore").apply { mkdirs() }
    }

    val logsDir: File by lazy { File(dataDir, "logs").apply { mkdirs() } }

    /**
     * limcore-core.exe, wintun.dll and the geo files. Compose puts the app resources in
     * compose.application.resources.dir (also for `gradlew :desktop:run`).
     */
    val coreDir: File by lazy {
        System.getProperty("compose.application.resources.dir")?.let(::File)?.takeIf { File(it, CORE_EXE).exists() }
            ?: System.getenv("LIMCORE_CORE_DIR")?.let(::File)
            ?: File("build/appResources/windows-x64")
    }

    val coreExe: File get() = File(coreDir, CORE_EXE)

    const val CORE_EXE = "limcore-core.exe"
}
