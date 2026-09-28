package com.limcore.vpn

import android.app.Application
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.xray.ConfigTweaks
import java.io.File

class LimCoreApp : Application() {

    lateinit var repository: ProfileRepository
        private set
    lateinit var settings: AppSettings
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        settings = AppSettings(this)
        repository = ProfileRepository(File(filesDir, "profiles.json"), SubscriptionFetcher(this))
    }
}

/** Options from Settings applied on top of every server config. */
fun LimCoreApp.configTweaks() = ConfigTweaks(fragment = settings.fragment.value, mux = settings.mux.value)

val android.content.Context.app: LimCoreApp
    get() = applicationContext as LimCoreApp
