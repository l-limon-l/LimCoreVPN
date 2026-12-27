package com.limcore.vpn.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class PerAppImportTest {
    @Test fun oneEntryPerPackageAcrossCommonSeparators() {
        assertEquals(setOf("com.android.chrome", "com.example.demo", "one.app2"),
            parsePackages("com.android.chrome;com.example.demo\r\ncom.android.chrome,one.app2\tbad\tfoo..bar"))
    }
}
