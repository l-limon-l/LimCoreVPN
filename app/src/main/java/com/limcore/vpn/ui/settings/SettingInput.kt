package com.limcore.vpn.ui.settings

import com.limcore.vpn.R
import com.limcore.vpn.data.SettingValues

/** Values arrive trimmed. An empty optional override restores the inherited value. */
internal object SettingInput {
    fun intervalError(value: String): Int? =
        if (value.isEmpty() || value.toIntOrNull() in 1..730) null else R.string.sub_interval_range

    fun portError(value: String, vararg reserved: Int): Int? {
        val port = value.toIntOrNull()
        return when {
            port == null || port !in 1024..65535 -> R.string.local_port_range
            port in reserved -> R.string.local_port_conflict
            else -> null
        }
    }

    fun ipError(value: String): Int? =
        if (SettingValues.ipv4(value)) null else R.string.ipv4_required

    fun resolverError(value: String): Int? =
        if (SettingValues.resolver(value)) null else R.string.resolver_https_required

    fun rangeError(value: String): Int? = when (SettingValues.rangeError(value)) {
        SettingValues.RangeError.FORMAT -> R.string.range_hint
        SettingValues.RangeError.ORDER -> R.string.range_order
        null -> null
    }
}
