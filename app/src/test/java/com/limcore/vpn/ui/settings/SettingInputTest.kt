package com.limcore.vpn.ui.settings

import com.limcore.vpn.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SettingInputTest {
    @Test fun emptyIntervalMeansProvider() {
        for (text in listOf("", "1", "730")) assertNull(SettingInput.intervalError(text))
        for (text in listOf("0", "731", "a", "-1")) assertNotNull(SettingInput.intervalError(text))
    }

    @Test fun portsAreDistinctAcrossLocalListeners() {
        assertNull(SettingInput.portError("65535", 10853, 10808))
        assertNull(SettingInput.portError("1024", 10853, 10808))
        for (port in listOf("1023", "65536", "abc", "")) {
            assertEquals(R.string.local_port_range, SettingInput.portError(port))
        }
        for (port in listOf("10853", "10808")) {
            assertEquals(R.string.local_port_conflict, SettingInput.portError(port, 10853, 10808))
        }
    }

    @Test fun resolversNeedAnAddressAndAnIpIsNotANetwork() {
        for (bad in listOf("http://x", "https://", "https:///dns", "https://x:70001", "https://s p")) {
            assertNotNull(SettingInput.resolverError(bad))
        }
        assertNull(SettingInput.resolverError("https://example.org/dns-query"))
        for (bad in listOf("9.9.9.9/32", "1.2.3.+1", "256.0.0.1", "1.2.3")) assertNotNull(SettingInput.ipError(bad))
        assertNull(SettingInput.ipError("9.9.9.9"))
    }

    @Test fun boundsAreNumericAndOrdered() {
        for (text in listOf("0", "12-12", "80-100")) assertNull(SettingInput.rangeError(text))
        for (text in listOf("100-80", "0-", "100000", "-1", "4..5")) assertNotNull(SettingInput.rangeError(text))
    }
}
