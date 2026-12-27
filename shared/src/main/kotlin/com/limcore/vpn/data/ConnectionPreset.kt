package com.limcore.vpn.data

import com.limcore.vpn.vpn.Cidr
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Only connection options. No credentials, subscription URLs or device identifiers. */
@Serializable
data class ConnectionPreset(
    val version: Int,
    val name: String,
    val server: String,
    val mode: ConnectionMode,
    val xrayTun: Boolean,
    val route: String?,
    val routingEnabled: Boolean,
    val appMode: PerAppMode,
    val packages: Set<String>,
    val fragment: FragmentSettings,
    val mux: MuxSettings,
    val dns: String,
    val localDns: Boolean,
    val localPort: Int,
    val tunnelDns: Boolean,
    val jsonDns: Boolean,
    val ipMode: IpMode,
    val autoSwitch: Boolean,
) {
    init {
        require(version == 1 && name.isNotBlank() && name.length <= MAX_NAME_LENGTH && server.isNotBlank())
        require(localPort in 1..65535 && '/' !in dns && Cidr.parse(dns)?.prefix == 32)
        require(mux.concurrency in -1..1024 && mux.xudpConcurrency in -1..1024)
        require(mux.xudpProxyUDP443 in MuxSettings.QUIC_MODES && fragment.noiseType in FragmentSettings.NOISE_TYPES)
        require(packages.size <= 10000 && packages.all { it.isNotBlank() && it.length <= 255 })
    }

    fun export() = Json.encodeToString(serializer(), this)

    fun restore(settings: AppSettings) = with(settings) {
        connectionMode.set(mode)
        xrayTun.set(this@ConnectionPreset.xrayTun)
        perAppMode.set(appMode)
        perAppPackages.set(packages)
        fragment.set(this@ConnectionPreset.fragment)
        mux.set(this@ConnectionPreset.mux)
        vpnDns.set(dns)
        localDns.set(this@ConnectionPreset.localDns)
        localDnsPort.set(localPort)
        dnsThroughVpn.set(tunnelDns)
        dnsFromJson.set(jsonDns)
        ipMode.set(this@ConnectionPreset.ipMode)
        autoSwitch.set(this@ConnectionPreset.autoSwitch)
    }

    companion object {
        const val MAX_NAME_LENGTH = 64

        fun parse(text: String): ConnectionPreset {
            require(text.length <= 262144)
            return Json.decodeFromString(serializer(), text)
        }

        fun capture(name: String, server: String, owner: RoutingOwner?, settings: AppSettings) = with(settings) {
            ConnectionPreset(1, name.trim(), server, connectionMode.value, xrayTun.value,
                owner?.selectedEntry?.profile?.id, owner?.enabled == true && !owner.providerDisabled,
                perAppMode.value, perAppPackages.value, fragment.value, mux.value, vpnDns.value,
                localDns.value, localDnsPort.value, dnsThroughVpn.value, dnsFromJson.value,
                ipMode.value, autoSwitch.value)
        }
    }
}

@Serializable
enum class NetworkAction { KEEP, CONNECT, DISCONNECT, APPLY }

@Serializable
data class NetworkChoice(val action: NetworkAction = NetworkAction.KEEP, val profile: String = "")

@Serializable
data class NetworkRules(val choices: Map<String, NetworkChoice> = emptyMap()) {
    fun resolve(kind: String, ssid: String?): NetworkChoice {
        if (kind == WIFI && ssid != null) choices[SSID + ssid]?.let { return it }
        return choices[kind] ?: NetworkChoice()
    }

    fun renamed(old: String, name: String?): NetworkRules = NetworkRules(choices.mapValues { (_, rule) ->
        if (rule.action != NetworkAction.APPLY || rule.profile != old) rule
        else if (name == null) NetworkChoice() else rule.copy(profile = name)
    })

    companion object {
        const val WIFI = "wifi"
        const val MOBILE = "mobile"
        const val OTHER = "other"
        const val SSID = "ssid:"
    }
}
