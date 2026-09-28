package com.limcore.vpn

import android.app.Application
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.data.TrafficStats
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.LocalProxy
import java.io.File

class LimCoreApp : Application() {

    lateinit var repository: ProfileRepository
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var stats: TrafficStats
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        settings = AppSettings(this)
        stats = TrafficStats(File(filesDir, "traffic.json"))
        repository = ProfileRepository(File(filesDir, "profiles.json"), SubscriptionFetcher(this))
        SubscriptionUpdater.schedule(this)
    }
}

/**
 * Options from Settings applied on top of every server config. Delay tests run a second
 * core next to the connection, so they get no local proxy (its ports are taken) and no
 * routing profile (they measure the server itself).
 */
fun LimCoreApp.configTweaks(forDelayTest: Boolean = false) = ConfigTweaks(
    fragment = settings.fragment.value,
    mux = settings.mux.value,
    routing = if (forDelayTest) null else settings.routing.value.active,
    localProxy = if (forDelayTest || !settings.localProxy.value) {
        null
    } else {
        LocalProxy(
            socksPort = settings.localSocksPort.value,
            httpPort = settings.localHttpPort.value,
            allowLan = settings.allowLan.value,
            username = settings.localProxyUser.value,
            password = settings.localProxyPassword.value,
        )
    },
)

val android.content.Context.app: LimCoreApp
    get() = applicationContext as LimCoreApp
