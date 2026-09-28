package com.limcore.vpn

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** This context with the language chosen in Settings (or unchanged for "Auto"). */
fun Context.withAppLanguage(): Context {
    val tag = (applicationContext as? LimCoreApp)?.settings?.language?.value?.tag ?: return this
    val config = Configuration(resources.configuration)
    config.setLocale(Locale.forLanguageTag(tag))
    return createConfigurationContext(config)
}
