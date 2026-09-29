package com.limcore.vpn.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateManifestTest {
    private val manifest = Json { ignoreUnknownKeys = true }.decodeFromString(
        UpdateManifest.serializer(),
        """
        {
          "versionCode": 2, "versionName": "1.0.0", "date": "2026-09-29", "extra": true,
          "notes": {"ru": "Первый релиз", "en": "First release"},
          "apks": {
            "arm64-v8a": {"file": "apk/LimCore-arm64-v8a.apk", "size": 100, "sha256": "aa"},
            "universal": {"file": "apk/LimCore-universal.apk", "size": 300, "sha256": "cc"}
          }
        }
        """,
    )

    @Test
    fun picksTheApkForTheDevice() {
        assertEquals("apk/LimCore-arm64-v8a.apk", manifest.apkFor(listOf("arm64-v8a", "armeabi-v7a"))?.file)
        // An ABI without its own APK gets the universal one.
        assertEquals("apk/LimCore-universal.apk", manifest.apkFor(listOf("x86_64"))?.file)
        assertNull(manifest.copy(apks = emptyMap()).apkFor(listOf("arm64-v8a")))
    }

    @Test
    fun notesInTheAppLanguage() {
        assertEquals("Первый релиз", manifest.notesFor("ru"))
        assertEquals("First release", manifest.notesFor("de"))
    }
}
