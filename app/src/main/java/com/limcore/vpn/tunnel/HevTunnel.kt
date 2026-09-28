package com.limcore.vpn.tunnel

import java.io.File

/**
 * hev-socks5-tunnel (native/hev-socks5-tunnel): moves packets between the VPN's tun and
 * Xray's local SOCKS inbound. Its JNI_OnLoad registers all four methods below on this
 * class by name; if any is missing, loading the library fails.
 */
object HevTunnel {
    init {
        System.loadLibrary("hev-socks5-tunnel")
    }

    /** Starts the tunnel thread; the tun descriptor stays owned by the caller. */
    fun start(configFile: File, tunFd: Int): Boolean = TProxyStartService(configFile.absolutePath, tunFd)

    fun stop() {
        TProxyStopService()
    }

    /** YAML config for the tunnel. The SOCKS inbound only accepts these credentials. */
    fun config(mtu: Int, socksPort: Int, username: String, password: String, logFile: File) = """
        tunnel:
          mtu: $mtu
          ipv4: 198.18.0.1
          ipv6: 'fc00::1'
        socks5:
          port: $socksPort
          address: 127.0.0.1
          udp: 'udp'
          username: '$username'
          password: '$password'
        misc:
          task-stack-size: 81920
          log-file: '${logFile.absolutePath}'
          log-level: warn
    """.trimIndent()

    @Suppress("FunctionName")
    private external fun TProxyStartService(configPath: String, fd: Int): Boolean

    @Suppress("FunctionName")
    private external fun TProxyStopService(): Boolean

    @Suppress("FunctionName")
    private external fun TProxyIsRunning(): Boolean

    /** [tx packets, tx bytes, rx packets, rx bytes]. */
    @Suppress("FunctionName")
    private external fun TProxyGetStats(): LongArray?
}
