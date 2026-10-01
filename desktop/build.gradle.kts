import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.jna.platform)
    testImplementation(libs.junit)
}

// ---- Files shipped next to the app (compose app resources, windows-x64) ----
// limcore-core.exe (native/libcore built for Windows), wintun.dll (Xray's TUN), geo data.

fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** go build of native/libcore/cmd/limcore-core; Go ≥ 1.27 on PATH (or LIMCORE_GO). */
val buildCore by tasks.registering(Exec::class) {
    description = "Builds the Windows core (Xray-core via native/libcore) into limcore-core.exe."
    val src = rootProject.layout.projectDirectory.dir("native/libcore")
    val out = layout.buildDirectory.file("core/limcore-core.exe")
    inputs.files(fileTree(src) { include("**/*.go", "go.mod", "go.sum"); exclude("**/*_test.go") }).withPropertyName("sources")
    outputs.file(out)
    outputs.cacheIf { true }
    workingDir(src)
    environment("GOOS", "windows")
    environment("GOARCH", "amd64")
    environment("CGO_ENABLED", "0")
    environment("GOTOOLCHAIN", System.getenv("GOTOOLCHAIN") ?: "go1.27.1")
    val go = System.getenv("LIMCORE_GO") ?: "go"
    commandLine(
        go, "build", "-trimpath", "-ldflags=-s -w -buildid= -checklinkname=0",
        "-o", out.get().asFile.absolutePath, "./cmd/limcore-core",
    )
}

/**
 * Wintun (wintun.net, signed by WireGuard LLC), checksum-verified. Where wintun.net is
 * unreachable, LIMCORE_WINTUN_DLL may point at a copy of the same file; it must match too.
 */
abstract class FetchWintun : DefaultTask() {
    @get:Input abstract val version: Property<String>
    @get:Input abstract val dllSha256: Property<String>
    @get:Input @get:Optional abstract val localDll: Property<String>
    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun fetch() {
        val bytes = localDll.orNull?.let { File(it).readBytes() } ?: run {
            val zip = URI("https://www.wintun.net/builds/wintun-${version.get()}.zip").toURL().openStream().use { it.readBytes() }
            ZipInputStream(zip.inputStream()).use { input ->
                generateSequence { input.nextEntry }.first { it.name == "wintun/bin/amd64/wintun.dll" }
                input.readBytes()
            }
        }
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(actual == dllSha256.get()) { "wintun.dll: checksum mismatch (expected ${dllSha256.get()}, got $actual)" }
        output.get().asFile.apply { parentFile.mkdirs() }.writeBytes(bytes)
    }
}

val fetchWintun by tasks.registering(FetchWintun::class) {
    version = "0.14.1"
    dllSha256 = "e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce"
    System.getenv("LIMCORE_WINTUN_DLL")?.let { localDll = it }
    output = layout.buildDirectory.file("wintun/wintun.dll")
}

/** Loyalsoldier geo data; same release and checksums as the Android app (app/build.gradle.kts). */
abstract class FetchGeoData : DefaultTask() {
    @get:Input abstract val release: Property<String>
    @get:Input abstract val checksums: MapProperty<String, String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun download() {
        val dir = outputDir.get().asFile.apply { mkdirs() }
        checksums.get().forEach { (name, expected) ->
            val target = File(dir, name)
            fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (target.exists() && digest(target.readBytes()) == expected) return@forEach
            val url = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/download/${release.get()}/$name"
            val bytes = URI(url).toURL().openStream().use { it.readBytes() }
            val actual = digest(bytes)
            check(actual == expected) { "$name: checksum mismatch (expected $expected, got $actual)" }
            target.writeBytes(bytes)
        }
    }
}

val fetchGeoData by tasks.registering(FetchGeoData::class) {
    release = "202609280014"
    checksums = mapOf(
        "geoip.dat" to "3cf2236c19063c1c80803368cca5ff589c5033129fdf9ba154230c689b81fc2a",
        "geosite.dat" to "f49b374f424693ea38745aa6175acb6cc303c5ecf7b09980101b21ed8eebfce3",
    )
    outputDir = layout.buildDirectory.dir("geo")
}

val appResources = layout.buildDirectory.dir("appResources")

val stageAppFiles by tasks.registering(Sync::class) {
    from(buildCore)
    from(fetchWintun)
    from(fetchGeoData)
    into(appResources.map { it.dir("windows-x64") })
}

// Compose copies appResources into run/package tasks in its own prepareAppResources.
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(stageAppFiles) }

// The runtime Compose links keeps every locale's data (27 MB); the app speaks Russian and
// English, so it is linked again with the same modules and only those locales.
tasks.matching { it.name == "createRuntimeImage" }.configureEach {
    doLast {
        val runtime = outputs.files.files.firstOrNull { File(it, "release").exists() } ?: return@doLast
        val modules = File(runtime, "release").readLines()
            .firstOrNull { it.startsWith("MODULES=") }
            ?.substringAfter('=')?.trim('"')?.split(' ')?.filter { it.isNotBlank() }
            ?: return@doLast
        val jlink = File(System.getProperty("java.home"), "bin/jlink.exe").takeIf { it.exists() }
            ?: File(System.getProperty("java.home"), "bin/jlink")
        val linked = File(temporaryDir, "runtime")
        linked.deleteRecursively()
        project.exec {
            commandLine(
                jlink.absolutePath, "--add-modules", modules.joinToString(","), "--output", linked.absolutePath,
                "--strip-debug", "--no-header-files", "--no-man-pages", "--include-locales=en,ru",
            )
        }
        runtime.deleteRecursively()
        linked.copyRecursively(runtime)
    }
}

// The app's version: the installer, the About screen and the updater all read it from here.
// Bump it before tools/publish-desktop-release.sh.
val appVersion = "1.0.2"

compose.desktop {
    application {
        mainClass = "com.limcore.desktop.MainKt"
        jvmArgs("-Dlimcore.version=$appVersion")
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "LimCore"
            packageVersion = appVersion
            vendor = "LimCore"
            description = "LimCore VPN"
            // suggestRuntimeModules + TLS curves for subscriptions, ping.exe's code page, Russian dates.
            modules("java.instrument", "jdk.unsupported", "java.naming", "jdk.crypto.ec", "jdk.charsets", "jdk.localedata", "jdk.accessibility")
            windows {
                iconFile.set(project.file("icons/limcore.ico"))
                menuGroup = "LimCore"
                perUserInstall = true
                dirChooser = true
                shortcut = true
                upgradeUuid = "8d3c1f0e-5b7a-4c62-9f1e-2a6b4d9e7c31"
            }
            appResourcesRootDir.set(appResources)
        }
    }
}

// ---- Installer (Inno Setup, like Happ's): Program Files, one UAC, the service set up ----

/**
 * Inno Setup's compiler: LIMCORE_ISCC, the portable copy in ~/.limcore-tools/innosetup,
 * or a regular installation.
 */
fun findIscc(): String = listOfNotNull(
    System.getenv("LIMCORE_ISCC"),
    System.getProperty("user.home") + "/.limcore-tools/innosetup/ISCC.exe",
    "C:/Program Files (x86)/Inno Setup 6/ISCC.exe",
    "C:/Program Files/Inno Setup 7/ISCC.exe",
).firstOrNull { File(it).exists() } ?: "ISCC.exe"

val packageInstaller by tasks.registering(Exec::class) {
    description = "Builds build/installer/LimCore-Setup-<version>.exe with Inno Setup (desktop/installer/limcore.iss)."
    dependsOn("createDistributable")
    val image = layout.buildDirectory.dir("compose/binaries/main/app/LimCore")
    val out = layout.buildDirectory.dir("installer")
    inputs.dir(image)
    inputs.file("installer/limcore.iss")
    outputs.dir(out)
    commandLine(
        findIscc(), "/Q",
        "/DAppVersion=$appVersion",
        "/DSourceDir=${image.get().asFile.absolutePath}",
        "/DOutputDir=${out.get().asFile.absolutePath}",
        "/DIconFile=${project.file("icons/limcore.ico").absolutePath}",
        project.file("installer/limcore.iss").absolutePath,
    )
}
