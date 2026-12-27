package com.limcore.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class ImportFileTest {
    @Test fun distinguishesEmptyBomAndOversizeInBytes() {
        assertEquals(ImportedFile.Empty, readImport("\uFEFF\r\n ".byteInputStream()))
        assertEquals(ImportedFile.Text("тест"), readImport("\uFEFFтест".byteInputStream(), limit = 11))
        assertEquals(ImportedFile.TooLarge, readImport("тест".byteInputStream(), limit = 7))
        val data = "a".repeat(200_000).byteInputStream()
        assertEquals(ImportedFile.TooLarge, readImport(data, limit = 65_536))
        assertEquals(200_000 - 65_537, data.available())
    }
}
