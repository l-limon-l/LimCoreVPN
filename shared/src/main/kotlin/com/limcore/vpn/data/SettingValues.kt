package com.limcore.vpn.data

import com.limcore.vpn.vpn.Cidr

/** The same values can arrive from a form or a provider header. */
object SettingValues {
    enum class RangeError { FORMAT, ORDER }

    private val range = Regex("""[0-9]{1,5}(-[0-9]{1,5})?""")

    fun ipv4(value: String): Boolean = '/' !in value && Cidr.parse(value) != null

    fun resolver(value: String): Boolean =
        value.startsWith("https://") && SubscriptionLinks.validAddress(value)

    fun rangeError(value: String): RangeError? {
        if (!range.matches(value)) return RangeError.FORMAT
        val low = value.substringBefore('-').toInt()
        val high = value.substringAfter('-').toInt()
        return if (low <= high) null else RangeError.ORDER
    }
}
