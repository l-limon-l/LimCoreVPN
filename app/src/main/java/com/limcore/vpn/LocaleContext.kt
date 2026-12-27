package com.limcore.vpn

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** This context with the language chosen in Settings (or unchanged for "Auto"). */
fun Context.withAppLanguage(): Context {
    return withLanguageTag((applicationContext as? LimCoreApp)?.settings?.language?.value?.tag)
}

internal fun Context.withLanguageTag(tag: String?): Context {
    if (tag == null) return this
    val config = Configuration(resources.configuration)
    config.setLocale(Locale.forLanguageTag(tag))
    return createConfigurationContext(config)
}
