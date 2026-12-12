package com.limcore.vpn.xray

import com.limcore.vpn.data.Profile
import com.limcore.vpn.xray.XrayConfigBuilder.PingTarget
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PingTargetTest {
    @Test fun resolvesProtocolAndEndpointForEachMember() {
        val profile = Profile("id", "test", xrayJson = """
            {"routing":{"balancers":[{"selector":["proxy-"]}]},"outbounds":[
              {"tag":"proxy-a","protocol":"vless","settings":{"vnext":[{"address":"example.invalid","port":443}]}},
              {"tag":"proxy-b","protocol":"wireguard","settings":{"peers":[{"endpoint":"[2001:db8::1]:5000"}]}},
              {"tag":"proxy-c","protocol":"hysteria","settings":{"address":"example.invalid","port":8443}}
            ]}
        """.trimIndent())
        val encoded = Json.encodeToString(Profile.serializer(), profile)
        assertFalse(encoded.contains("isBalancer"))
        val restored = Json.decodeFromString(Profile.serializer(), encoded)
        assertTrue(restored.isBalancer)
        assertEquals(PingTarget("example.invalid", 443, false), XrayConfigBuilder.pingTarget(restored))
        assertEquals(PingTarget("2001:db8::1", 5000, true), XrayConfigBuilder.pingTarget(restored, "proxy-b"))
        assertEquals(PingTarget("example.invalid", 8443, true), XrayConfigBuilder.pingTarget(restored, "proxy-c"))
        assertNull(XrayConfigBuilder.pingTarget(restored, "missing"))
        assertFalse(restored.copy(xrayJson = "{}").isBalancer)
    }
}
