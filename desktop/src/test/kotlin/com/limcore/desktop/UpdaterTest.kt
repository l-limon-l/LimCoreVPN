package com.limcore.desktop

import com.limcore.desktop.core.Updater
import com.limcore.desktop.core.WindowsRelease
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun `versions compare by number, not as text`() {
        assertTrue(Updater.newer("1.0.10", "1.0.9"))
        assertTrue(Updater.newer("1.1", "1.0.9"))
        assertFalse(Updater.newer("1.0.0", "1.0.0"))
        assertFalse(Updater.newer("1.0.0", "1.0.1"))
    }

    @Test
    fun `update json written by the publish script is read`() {
        val json = """{"version":"1.0.1","date":"2026-10-01","notes":{"ru":"Исправления","en":"Fixes"},
            "file":"installer/LimCore-Setup.exe","size":123,"sha256":"ab"}"""
        val release = Json { ignoreUnknownKeys = true }.decodeFromString(WindowsRelease.serializer(), json)
        assertEquals("1.0.1", release.version)
        assertEquals("installer/LimCore-Setup.exe", release.file)
        assertEquals("Исправления", release.notes["ru"])
    }
}
