.pragma library

// Settings routes of the routing pages: "<page>:<part>/<part>…", each part URI-encoded (profile
// names may hold any character). Pages: routingProfile (from, owner, name), routingRules (from,
// owner, name), routingList (+ outbound), routingTags (+ kind), routingOwner (owner). "from" is
// where the profile was opened: "lib" (Settings → Routing rules) or "owner" (a subscription's page).

function route(page, parts) {
    return page + ":" + parts.map(function (p) { return encodeURIComponent(p) }).join("/")
}

function parts(argument) {
    if (!argument) return []
    return argument.split("/").map(function (p) { return decodeURIComponent(p) })
}

/** "block-direct-proxy" → "Block → Direct → Proxy". */
function orderLabel(order) {
    return order.split("-").map(function (o) { return o.charAt(0).toUpperCase() + o.substring(1) }).join(" → ")
}

function pad(n) { return n < 10 ? "0" + n : "" + n }

/** "23.10.2026 10:20:07, размер: 15.80 Мб" from Unix seconds and bytes. */
function fileState(seconds, bytes, ru) {
    var d = new Date(seconds * 1000)
    var when = pad(d.getDate()) + "." + pad(d.getMonth() + 1) + "." + d.getFullYear() + " " + pad(d.getHours()) + ":" + pad(d.getMinutes()) + ":" + pad(d.getSeconds())
    var size = (bytes / 1048576).toFixed(2)
    return ru ? when + ", размер: " + size + " Мб" : when + ", size: " + size + " MB"
}
