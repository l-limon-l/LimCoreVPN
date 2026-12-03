.pragma library

// Numbers and dates as the app shows them (Russian-style decimals, as in the Compose app).

var units = ["Б", "КБ", "МБ", "ГБ", "ТБ", "ПБ"]
var unitsEn = ["B", "KB", "MB", "GB", "TB", "PB"]

/** "4,4 ТБ" */
function bytes(value, ru) {
    var v = Math.max(0, value || 0)
    var unit = 0
    while (v >= 1024 && unit < units.length - 1) {
        v /= 1024
        unit++
    }
    var number = (unit === 0 || v >= 100) ? Math.round(v).toString() : v.toFixed(1)
    if (ru !== false) number = number.replace(".", ",")
    return number + " " + (ru === false ? unitsEn[unit] : units[unit])
}

/** "12,4 МБ/с" */
function speed(value, ru) { return bytes(value, ru) + (ru === false ? "/s" : "/с") }

function pad(n) { return n < 10 ? "0" + n : "" + n }

/** "00:12:47" */
function duration(millis) {
    var s = Math.max(0, Math.floor(millis / 1000))
    return pad(Math.floor(s / 3600)) + ":" + pad(Math.floor(s / 60) % 60) + ":" + pad(s % 60)
}

/** "28.09.2026" from Unix seconds. */
function date(epochSeconds) {
    var d = new Date(epochSeconds * 1000)
    return pad(d.getDate()) + "." + pad(d.getMonth() + 1) + "." + d.getFullYear()
}

/** "28.09.2026 17:39" from milliseconds. */
function dateTime(epochMillis) {
    var d = new Date(epochMillis)
    return pad(d.getDate()) + "." + pad(d.getMonth() + 1) + "." + d.getFullYear() + " " + pad(d.getHours()) + ":" + pad(d.getMinutes())
}

/** "28.09.2026 17:39:05" */
function dateTimeSeconds(epochMillis) {
    var d = new Date(epochMillis)
    return dateTime(epochMillis) + ":" + pad(d.getSeconds())
}

/** Traffic in whole gigabytes, as Happ shows it ("4538GB"). */
function gb(value) { return Math.floor((value || 0) / 1073741824) + "GB" }

/**
 * C13: how long until a subscription ends, Happ-style: "через 5 дн." / "in 5 days", hours under a
 * day, minutes under an hour (at least 1); "" once it's over. [epochSeconds] is the expiry.
 */
function expiresIn(epochSeconds, nowMillis, ru) {
    var left = epochSeconds * 1000 - nowMillis
    if (left <= 0) return ""
    if (left < 3600000) {
        var m = Math.max(1, Math.floor(left / 60000))
        return ru === false ? "in " + m + (m === 1 ? " minute" : " minutes") : "через " + m + " мин."
    }
    if (left < 86400000) {
        var h = Math.floor(left / 3600000)
        return ru === false ? "in " + h + (h === 1 ? " hour" : " hours") : "через " + h + " ч."
    }
    var d = Math.floor(left / 86400000)
    return ru === false ? "in " + d + (d === 1 ? " day" : " days") : "через " + d + " дн."
}
