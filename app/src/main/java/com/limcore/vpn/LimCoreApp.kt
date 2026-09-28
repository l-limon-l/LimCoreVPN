package com.limcore.vpn

import android.app.Application
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.SubscriptionFetcher
import java.io.File

class LimCoreApp : Application() {

    lateinit var repository: ProfileRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = ProfileRepository(File(filesDir, "profiles.json"), SubscriptionFetcher(this))
    }
}

val android.content.Context.app: LimCoreApp
    get() = applicationContext as LimCoreApp
