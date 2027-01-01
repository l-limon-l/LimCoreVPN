import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
}

// Check the public certificate in the selected keystore, including external signing
// via LIMCORE_KEYSTORE. A fork using its own key must not report to LimCore.
fun isLimCoreSigner(file: File, password: String, alias: String): Boolean {
    if (!file.isFile) return false
    val store = KeyStore.getInstance(file, password.toCharArray())
    if (!store.isKeyEntry(alias)) return false
    val certificate = store.getCertificate(alias) ?: return false
    val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
    return digest.joinToString("") { "%02x".format(it) } ==
        "85fbf682100cba35718544eb9a236f46c37635857fd445b2c15cf7cf97e62fbd"
}

android {
    namespace = "com.limcore.vpn"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.limcore.vpn"
        minSdk = 26
        targetSdk = 36
        // Bump both for every release published to limcore.cc/updates/android
        // (tools/publish-release.sh); the in-app updater compares versionCode.
        versionCode = 102
        versionName = "2.8.12"

        buildConfigField("boolean", "OFFICIAL", "false")

        // One APK containing all supported architectures; no per-ABI outputs.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }

        externalNativeBuild {
            ndkBuild {
                // hev-socks5-tunnel registers its JNI methods on this class.
                arguments(
                    "APP_CFLAGS+=-O3 -DPKGNAME=com/limcore/vpn/tunnel -DCLSNAME=HevTunnel",
                    "APP_SUPPORT_FLEXIBLE_PAGE_SIZES=true",
                )
                targets("hev-socks5-tunnel")
            }
        }
    }

    externalNativeBuild {
        ndkBuild {
            // A build copy of the git submodule (pinned to a release tag) with LimCore's
            // per-connection counters hooked in: see prepareHevSources below.
            path = file("build/hev-socks5-tunnel/Android.mk")
        }
    }

    signingConfigs {
        // Every release must carry the same key, or Android refuses to install it as an
        // update. The official key is not in the repository: point LIMCORE_KEYSTORE* at
        // your own, or the release build is signed with the debug key.
        create("release") {
            storeFile = file(System.getenv("LIMCORE_KEYSTORE") ?: rootProject.file("signing/limcore.keystore").path)
            storePassword = System.getenv("LIMCORE_KEYSTORE_PASSWORD") ?: "android"
            keyAlias = System.getenv("LIMCORE_KEY_ALIAS") ?: "androiddebugkey"
            keyPassword = System.getenv("LIMCORE_KEY_PASSWORD") ?: "android"
        }
    }

    buildTypes {
        release {
            val signer = signingConfigs.getByName("release")
            val store = requireNotNull(signer.storeFile)
            signingConfig = if (store.isFile) signer else signingConfigs.getByName("debug")
            val official = isLimCoreSigner(store, requireNotNull(signer.storePassword), requireNotNull(signer.keyAlias))
            buildConfigField("boolean", "OFFICIAL", official.toString())
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    packaging {
        // Compress the ~35 MB Go library inside the APK; it is extracted on install.
        jniLibs.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// ---- Native core: native/libcore (Go + Xray-core) -> app/libs/libcore.aar via gomobile ----

val libcoreAar = layout.projectDirectory.file("libs/libcore.aar")

val buildLibcore by tasks.registering(Exec::class) {
    description = "Builds the Go core into libs/libcore.aar (needs Go and the Android NDK)."
    val nativeDir = rootProject.layout.projectDirectory.dir("native")
    inputs.files(fileTree(nativeDir.dir("libcore")) { include("**/*.go", "go.mod", "go.sum"); exclude("**/*_test.go") })
        .withPropertyName("sources")
    inputs.dir(nativeDir.dir("xray-patch")).withPropertyName("xrayPatch")
    inputs.file(nativeDir.file("build.sh")).withPropertyName("script")
    outputs.file(libcoreAar)
    outputs.cacheIf { true }
    val script = nativeDir.file("build.sh").asFile.absolutePath
    // Windows can't run a .sh directly; Git for Windows' bash can (not WSL's bash in System32).
    if (System.getProperty("os.name").startsWith("Windows")) {
        val gitBash = File(System.getenv("ProgramFiles") ?: "C:\\Program Files", "Git\\bin\\bash.exe")
        commandLine(if (gitBash.exists()) gitBash.path else "bash", script)
    } else {
        commandLine(script)
    }
}

tasks.named("preBuild") { dependsOn(buildLibcore) }

// ---- Xray geo data (geoip.dat / geosite.dat), pinned and checksum-verified ----

abstract class DownloadGeoData : DefaultTask() {
    @get:Input abstract val release: Property<String>
    @get:Input abstract val checksums: MapProperty<String, String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun download() {
        val dir = outputDir.get().dir("xray").asFile.apply { mkdirs() }
        checksums.get().forEach { (name, sha256) ->
            val url = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/download/${release.get()}/$name"
            val bytes = URI(url).toURL().openStream().use { it.readBytes() }
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(actual == sha256) { "$name: checksum mismatch (expected $sha256, got $actual)" }
            dir.resolve(name).writeBytes(bytes)
        }
    }
}

val downloadGeoData by tasks.registering(DownloadGeoData::class) {
    release = "202609280014"
    checksums = mapOf(
        "geoip.dat" to "3cf2236c19063c1c80803368cca5ff589c5033129fdf9ba154230c689b81fc2a",
        "geosite.dat" to "f49b374f424693ea38745aa6175acb6cc303c5ecf7b09980101b21ed8eebfce3",
    )
    outputDir = layout.buildDirectory.dir("generated/geoData")
}

// ---- hev-socks5-tunnel with per-connection counters (the "App traffic" screen) ----
// The submodule stays untouched: its sources are copied into build/hev-socks5-tunnel,
// native/hev-flows/*.{c,h} go into its src/, and a few lines hook the sessions into them.
// Each hook must match its anchor exactly once, so a hev update that moves the code fails
// the build here instead of silently counting nothing.

abstract class PrepareHevSources : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val hevDir: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val flowsDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @get:Inject abstract val fs: FileSystemOperations

    @TaskAction
    fun prepare() {
        val out = outputDir.get().asFile
        fs.sync {
            from(hevDir) { exclude(".git") }
            from(flowsDir) { into("src") }
            into(out)
        }
        fun hook(path: String, vararg edits: Pair<String, String>) {
            val file = out.resolve(path)
            var text = file.readText().replace("\r\n", "\n")
            edits.forEach { (anchor, insert) ->
                val n = text.split(anchor).size - 1
                check(n == 1) { "hev $path: expected one \"$anchor\", found $n (hev updated? fix the hooks)" }
                text = text.replace(anchor, anchor + insert)
            }
            file.writeText(text)
        }
        hook(
            "src/hev-socks5-session-tcp.h",
            "    int pcb_eof;\n" to "    struct _HevFlow *flow;\n",
        )
        hook(
            "src/hev-socks5-session-udp.h",
            "    int port;\n" to "    struct _HevFlow *flow;\n",
        )
        hook(
            "src/hev-socks5-session-tcp.c",
            "#include \"hev-socks5-session-tcp.h\"\n" to "#include \"hev-flows.h\"\n",
            "self->queue = pbuf_free_header (self->queue, s);\n" to "            hev_flow_add_tx (self->flow, s);\n",
            "hev_ring_buffer_write_finish (self->buffer, s);\n" to "            hev_flow_add_rx (self->flow, s);\n",
            "    self->data.self = self;\n" to
                "    self->flow = hev_flow_open (6, &pcb->remote_ip, pcb->remote_port, &pcb->local_ip, pcb->local_port);\n",
            "LOG_D (\"%p socks5 session tcp destruct\", self);\n" to "    hev_flow_close (self->flow);\n",
        )
        hook(
            "src/hev-socks5-session-udp.c",
            "#include \"hev-socks5-session-udp.h\"\n" to "#include \"hev-flows.h\"\n",
            "        LOG_D (\"%p socks5 session udp fwd f send\", self);\n        return -1;\n    }\n" to
                "    for (i = 0; i < res; i++)\n        hev_flow_add_tx (self->flow, msgv[i].len);\n",
            "        if (!msgv[i].addr || msgv[i].len == 0)\n            continue;\n" to
                "        hev_flow_add_rx (self->flow, msgv[i].len);\n",
            "    self->data.self = self;\n" to
                "    self->flow = hev_flow_open (17, &pcb->remote_ip, pcb->remote_port, &pcb->local_ip, pcb->local_port);\n",
            "LOG_D (\"%p socks5 session udp destruct\", self);\n" to "    hev_flow_close (self->flow);\n",
        )
        hook(
            "src/hev-jni.c",
            "#include \"hev-jni.h\"\n" to "#include \"hev-flows.h\"\n",
            "    { \"TProxyGetStats\", \"()[J\", (void *)native_get_stats },\n" to
                "    { \"TProxyGetFlows\", \"(I)[J\", (void *)hev_flows_jni_get },\n",
            "    atomic_store_explicit (&is_running, 1, memory_order_release);\n" to "    hev_flows_reset ();\n",
        )
    }
}

val prepareHevSources by tasks.registering(PrepareHevSources::class) {
    hevDir = rootProject.layout.projectDirectory.dir("native/hev-socks5-tunnel")
    flowsDir = rootProject.layout.projectDirectory.dir("native/hev-flows")
    outputDir = layout.buildDirectory.dir("hev-socks5-tunnel")
}

tasks.named("preBuild") { dependsOn(prepareHevSources) }
tasks.matching { it.name.startsWith("configureNdkBuild") || it.name.startsWith("buildNdkBuild") }
    .configureEach { dependsOn(prepareHevSources) }

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(downloadGeoData, DownloadGeoData::outputDir)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(files(libcoreAar))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
}
