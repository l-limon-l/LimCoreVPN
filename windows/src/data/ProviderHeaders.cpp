#include "data/ProviderHeaders.h"

#include <algorithm>

#include <QSet>

namespace limcore::ProviderHeaders {

Subscription apply(const Subscription &s, const SubscriptionMeta &meta, qint64 nowMs)
{
    Subscription r = s;
    if (meta.title && !meta.title->trimmed().isEmpty()) r.name = *meta.title;
    r.url = movedUrl(s.url, meta);
    r.updatedAt = nowMs;
    r.upload = meta.upload;
    r.download = meta.download;
    r.total = meta.total;
    r.expire = meta.expire;
    r.updateIntervalHours = meta.updateIntervalHours;
    r.supportUrl = meta.supportUrl;
    r.webPageUrl = meta.webPageUrl;
    r.announce = meta.announce;
    r.pingOnOpen = meta.pingOnOpen.value_or(s.pingOnOpen);
    r.pingResult = meta.pingResult.value_or(s.pingResult);
    r.pingColor = meta.pingColor.value_or(s.pingColor);
    // hide-settings / hide-url: the provider hides the servers' configs or the URL until the user
    // switches them in «Edit»; from then on the user's choice wins over every later update.
    r.hideSettings = s.hideSettingsByUser.value_or(meta.hideSettings.value_or(s.hideSettings));
    r.encrypted = s.encryptedByUser.value_or(s.encrypted || meta.hideUrl.value_or(false));
    r.pinned = meta.pinned.value_or(s.pinned);
    if (meta.sort) r.sort = meta.sort;
    r.updateOnOpen = meta.updateOnOpen.value_or(s.updateOnOpen);
    r.autoUpdate = meta.autoUpdate.value_or(s.autoUpdate);
    if (meta.requestTimeoutSeconds) r.requestTimeoutSeconds = meta.requestTimeoutSeconds;
    r.routingEnabled = meta.routingEnabled.value_or(s.routingEnabled);
    r.autoSwitch = meta.autoSwitch;
    r.autoConnect = meta.autoConnect.value_or(s.autoConnect);
    r.autoConnectType = meta.autoConnectType.value_or(s.autoConnectType);
    r.expireNotify = meta.expireNotify.value_or(s.expireNotify);
    r.expireBanner = meta.expireBanner.value_or(s.expireBanner);
    r.renewUrl = meta.renewUrl.value_or(s.renewUrl);
    r.info = meta.info;
    r.fallbackUrl = meta.fallbackUrl.value_or(s.fallbackUrl);
    r.userAgent = meta.userAgent.value_or(s.userAgent);
    // While the provider sends change-user-agent the user can't edit it (C9); without it the last value stays, editable.
    r.userAgentByProvider = meta.userAgent.has_value();
    r.hwidRequired = meta.hwidRequired.value_or(s.hwidRequired);
    if (meta.hwidRequired == true) r.sendHwid = true;
    return r;
}

QString movedUrl(const QString &url, const SubscriptionMeta &meta)
{
    if (meta.newUrl) return *meta.newUrl;
    if (!meta.newDomain) return url;
    const int i = url.indexOf(QLatin1String("://"));
    if (i <= 0) return url;
    const QString scheme = url.left(i);
    const QString rest = url.mid(i + 3);
    // A query or fragment can follow the authority directly. Keep the original bytes intact.
    qsizetype iSuffix = 0;
    while (iSuffix < rest.size() && !QStringLiteral("/?#").contains(rest.at(iSuffix))) ++iSuffix;
    return scheme + QStringLiteral("://") + *meta.newDomain + rest.mid(iSuffix);
}

bool applyAppSettings(Settings &settings, const QMap<QString, QString> &headers)
{
    auto text = [&](const char *name) -> std::optional<QString> {
        const auto key = QString::fromLatin1(name);
        if (!headers.contains(key)) return std::nullopt;
        const QString v = headers.value(key).trimmed();
        return v.isEmpty() ? std::nullopt : std::optional<QString>(v);
    };
    auto boolean = [&](const char *name) -> std::optional<bool> {
        const auto key = QString::fromLatin1(name);
        return headers.contains(key) ? SubscriptionParser::flag(headers.value(key)) : std::nullopt;
    };
    bool tunnelChanged = false;
    auto update = [&](const char *key, const std::optional<QVariant> &value, bool affectsTunnel) {
        const auto name = QString::fromLatin1(key);
        if (!value || settings.get(name) == *value) return;
        if (value->typeId() == QMetaType::QString && !settings.validText(name, value->toString())) return;
        settings.set(name, *value);
        if (affectsTunnel) tunnelChanged = true;
    };
    auto choice = [&](const char *header, std::initializer_list<std::pair<const char *, const char *>> map) -> std::optional<QVariant> {
        const auto v = text(header);
        if (!v) return std::nullopt;
        for (const auto &[from, to] : map)
            if (*v == QLatin1String(from)) return QVariant(QString::fromLatin1(to));
        return std::nullopt;
    };
    auto asVariant = [](const std::optional<bool> &b) { return b ? std::optional<QVariant>(*b) : std::nullopt; };
    auto textVariant = [](const std::optional<QString> &t) { return t ? std::optional<QVariant>(*t) : std::nullopt; };

    // subscriptions-collapse is ignored: how subscriptions fold is the user's choice. ping-result
    // is the subscription's own (Subscription::pingResult), below the user's choice in Settings.
    update("ping_type", choice("ping-type", {{"proxy", "PROXY_GET"}, {"proxy-head", "PROXY_HEAD"}, {"tcp", "TCP"}, {"icmp", "ICMP"}}), false);
    update("ping_mode", choice("proxy-ping-mode", {{"default", "SINGLE"}, {"double", "DOUBLE"}, {"keepalive", "KEEP_ALIVE"}}), false);
    update("ping_url", textVariant(text("check-url-via-proxy")), false);
    if (const auto timeout = text("proxy-ping-timeout")) {
        bool ok = false;
        const int seconds = timeout->toInt(&ok);
        if (ok) update("ping_timeout", QVariant(std::clamp(seconds, 5, 15)), false);
    }
    update("sub_auto_update", asVariant(boolean("subscription-auto-update-enable")), false);
    update("autostart", asVariant(boolean("app-auto-start")), false);
    static const QSet<QString> agents{QStringLiteral("chrome-android"), QStringLiteral("chrome-win"), QStringLiteral("safari-mac"),
                                      QStringLiteral("safari-ios"), QStringLiteral("firefox"), QStringLiteral("limcore")};
    // Happ names Firefox "firefox-win".
    if (auto agent = text("user-agent-geo-files")) {
        if (*agent == QLatin1String("firefox-win")) agent = QStringLiteral("firefox");
        if (agents.contains(*agent)) update("geo_user_agent", QVariant(*agent), false);
    }
    auto auth = [&](const char *header) -> std::optional<QVariant> {
        const auto v = text(header);
        if (!v) return std::nullopt;
        const QString l = v->toLower();
        if (l == QLatin1String("auto")) return QVariant(QStringLiteral("AUTO"));
        if (l == QLatin1String("manual")) return QVariant(QStringLiteral("MANUAL"));
        if (l == QLatin1String("from-json")) return QVariant(QStringLiteral("FROM_JSON"));
        if (l == QLatin1String("disable")) return QVariant(QStringLiteral("DISABLED"));
        return std::nullopt;
    };
    update("socks_auth", auth("socks-auth-mode"), true);
    update("local_proxy_user", textVariant(text("socks-auth-user")), true);
    update("local_proxy_password", textVariant(text("socks-auth-password")), true);
    update("http_auth", auth("http-auth-mode"), true);
    update("http_user", textVariant(text("http-auth-user")), true);
    update("http_password", textVariant(text("http-auth-password")), true);
    update("local_http", asVariant(boolean("inbound-http-enable")), true);
    // B12, LimCore's own (Happ has none): the local SOCKS5 and HTTP inbounds' ports. The two never
    // share a port (as in Settings → Inbounds): a header that would make them equal is ignored.
    auto port = [&](const char *header) -> std::optional<int> {
        const auto v = text(header);
        bool ok = false;
        const int value = v ? v->toInt(&ok) : 0;
        return ok && value >= 1 && value <= 65535 ? std::optional<int>(value) : std::nullopt;
    };
    auto socksPort = port("inbound-socks-port");
    auto httpPort = port("inbound-http-port");
    if (socksPort && *socksPort == httpPort.value_or(settings.number(QStringLiteral("local_http_port")))) socksPort.reset();
    if (httpPort && *httpPort == socksPort.value_or(settings.number(QStringLiteral("local_socks_port")))) httpPort.reset();
    if (socksPort) update("local_socks_port", QVariant(*socksPort), true);
    if (httpPort) update("local_http_port", QVariant(*httpPort), true);
    update("dns_from_json", asVariant(boolean("dns-from-json-enable")), true);
    update("sniffing", asVariant(boolean("sniffing-enable")), true);
    update("resolve_server", asVariant(boolean("server-address-resolve-enable")), true);
    update("resolve_dns_domain", textVariant(text("server-address-resolve-dns-domain")), false);
    update("resolve_dns_ip", textVariant(text("server-address-resolve-dns-ip")), false);

    auto clampedInt = [&](const char *header, int lo, int hi) -> std::optional<QVariant> {
        const auto v = text(header);
        if (!v) return std::nullopt;
        bool ok = false;
        const int n = v->toInt(&ok);
        return ok ? std::optional<QVariant>(qBound(lo, n, hi)) : std::nullopt;
    };
    update("mux", asVariant(boolean("mux-enable")), true);
    update("mux_concurrency", clampedInt("mux-tcp-connections", -1, 1024), true);
    update("mux_xudp", clampedInt("mux-xudp-connections", -1, 1024), true);
    if (const auto q = text("mux-quic")) {
        const QString l = q->toLower();
        if (l == QLatin1String("reject") || l == QLatin1String("allow") || l == QLatin1String("skip")) update("mux_quic", QVariant(l), true);
    }

    update("fragment_enabled", asVariant(boolean("fragmentation-enable")), true);
    update("fragment_packets", textVariant(text("fragmentation-packets")), true);
    update("fragment_length", textVariant(text("fragmentation-length")), true);
    update("fragment_interval", textVariant(text("fragmentation-interval")), true);
    update("fragment_max_split", textVariant(text("fragmentation-maxsplit")), true);
    update("fragment_noises", asVariant(boolean("noises-enable")), true);
    if (const auto t = text("noises-packet-type")) {
        const QString l = t->toLower();
        if (QStringList{QStringLiteral("rand"), QStringLiteral("randrange"), QStringLiteral("str"), QStringLiteral("hex"), QStringLiteral("base64")}.contains(l))
            update("noise_type", QVariant(l), true);
    }
    update("noise_range", textVariant(text("noises-rand-range")), true);
    update("noise_packet", textVariant(text("noises-packet") ? text("noises-packet") : text("noises-rand")), true);
    update("noise_delay", textVariant(text("noises-delay")), true);

    // Desktop per-app headers carry the system's name (Happ: per-app-proxy-mode-windows, …-list-windows-add/-set);
    // the plain ones are Android package ids and mean nothing here.
#ifdef Q_OS_WIN
    const QString system = QStringLiteral("windows");
#else
    const QString system = QStringLiteral("linux");
#endif
    const QByteArray perAppMode = ("per-app-proxy-mode-" + system).toLatin1();
    const QByteArray perAppSet = ("per-app-proxy-list-" + system + "-set").toLatin1();
    const QByteArray perAppAdd = ("per-app-proxy-list-" + system + "-add").toLatin1();
    // B7: the block list, in the same way.
    const QByteArray blockSet = ("per-app-proxy-block-list-" + system + "-set").toLatin1();
    const QByteArray blockAdd = ("per-app-proxy-block-list-" + system + "-add").toLatin1();
    update("per_app_mode", choice(perAppMode.constData(), {{"off", "OFF"}, {"on", "ON"}, {"bypass", "BYPASS"}}), true);

    // Happ desktop: tun-enable / proxy-enable pick how traffic reaches the core (both: TUN and the system proxy).
    const auto tun = boolean("tun-enable"), proxy = boolean("proxy-enable");
    if (tun || proxy) {
        const bool useTun = tun.value_or(false), useProxy = proxy.value_or(false);
        if (useTun || useProxy) update("desktop_tunnel_mode", QVariant(useTun && useProxy ? QStringLiteral("MIXED") : useTun ? QStringLiteral("TUN") : QStringLiteral("SYSTEM_PROXY")), true);
    }
    // Happ desktop's tun-type ("default" is Happ's own TUN: Xray's here) and tun-mode (sing-box's stack).
    update("desktop_tun_provider", choice("tun-type", {{"default", "XRAY"}, {"xray", "XRAY"}, {"singbox", "SINGBOX"}, {"tun2proxy", "TUN2PROXY"}}), true);
    update("desktop_tun_stack", choice("tun-mode", {{"system", "SYSTEM"}, {"gvisor", "GVISOR"}, {"mixed", "MIXED"}}), true);
    auto split = [](const QString &v, const QString &separators) {
        QStringList r;
        QString current;
        for (const QChar c : v) {
            if (separators.contains(c)) {
                if (!current.trimmed().isEmpty()) r << current.trimmed();
                current.clear();
            } else {
                current += c;
            }
        }
        if (!current.trimmed().isEmpty()) r << current.trimmed();
        return r;
    };
    if (const auto set = text(perAppSet.constData())) {
        update("per_app_packages", QVariant(split(*set, QStringLiteral(","))), true);
    } else if (const auto add = text(perAppAdd.constData())) {
        QStringList apps = settings.list(QStringLiteral("per_app_packages"));
        for (const QString &a : split(*add, QStringLiteral(",")))
            if (!apps.contains(a)) apps << a;
        update("per_app_packages", QVariant(apps), true);
    }
    if (const auto set = text(blockSet.constData())) {
        update("per_app_block", QVariant(split(*set, QStringLiteral(","))), true);
    } else if (const auto add = text(blockAdd.constData())) {
        QStringList apps = settings.list(QStringLiteral("per_app_block"));
        for (const QString &a : split(*add, QStringLiteral(",")))
            if (!apps.contains(a)) apps << a;
        update("per_app_block", QVariant(apps), true);
    }
    QStringList current = split(settings.text(QStringLiteral("excluded_routes")), QStringLiteral("\n"));
    if (const auto set = text("exclude-routes-set")) {
        update("excluded_routes", QVariant(split(*set, QStringLiteral(", \n")).join(QLatin1Char('\n'))), true);
    } else if (const auto add = text("exclude-routes")) {
        for (const QString &r : split(*add, QStringLiteral(", \n")))
            if (!current.contains(r)) current << r;
        update("excluded_routes", QVariant(current.join(QLatin1Char('\n'))), true);
    }
    return tunnelChanged;
}

}  // namespace limcore::ProviderHeaders
