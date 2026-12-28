#include "parser/SubscriptionParser.h"

#include "data/SubscriptionChoices.h"
#include "parser/ManualLinks.h"
#include "parser/ShareUrl.h"
#include "xray/XrayConfigBuilder.h"

#include <QJsonArray>
#include <QRegularExpression>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSet>

namespace limcore::SubscriptionParser {

namespace {

const QSet<QString> ProxyProtocols{
    QStringLiteral("vless"), QStringLiteral("vmess"), QStringLiteral("trojan"), QStringLiteral("shadowsocks"),
    QStringLiteral("hysteria"), QStringLiteral("wireguard"), QStringLiteral("socks"), QStringLiteral("http"),
};

QString str(const QJsonObject &o, const char *key) { return o.value(QLatin1String(key)).toString(); }

QString transportOf(const QJsonObject &outbound)
{
    const QJsonObject stream = outbound.value(QLatin1String("streamSettings")).toObject();
    const QString protocol = str(outbound, "protocol");
    if (protocol == QLatin1String("wireguard"))
        return outbound.value(QStringLiteral("settings")).toObject().value(QStringLiteral("amnezia")).isObject()
            ? QStringLiteral("AMNEZIAWG / UDP") : QStringLiteral("WIREGUARD / UDP");
    const bool hysteria = protocol == QLatin1String("hysteria");
    QStringList parts;
    // Hysteria is its own transport: "HYSTERIA2 / TLS", not "HYSTERIA / HYSTERIA / TLS".
    if (!protocol.isEmpty()) parts << (hysteria ? QStringLiteral("HYSTERIA2") : protocol.toUpper());
    if (protocol != QLatin1String("shadowsocks") && !hysteria) {
        const auto network = stream.value(QLatin1String("network"));
        parts << (network.isString() ? network.toString() : QStringLiteral("tcp")).toUpper();
    }
    const QString security = str(stream, "security");
    if (!security.isEmpty() && security != QLatin1String("none")) parts << security.toUpper();
    return parts.join(QStringLiteral(" / "));
}

/** Address of the first proxy outbound, used for latency tests. */
QPair<QString, int> firstServer(const QJsonObject &config)
{
    for (const auto &v : config.value(QLatin1String("outbounds")).toArray()) {
        const QJsonObject settings = v.toObject().value(QLatin1String("settings")).toObject();
        if (!v.toObject().value(QLatin1String("settings")).isObject()) continue;
        if (const auto wg = XrayConfigBuilder::wireGuardEndpoint(settings)) return *wg;
        std::optional<QJsonObject> server;
        for (const char *key : {"vnext", "servers"}) {
            const auto list = settings.value(QLatin1String(key)).toArray();
            if (!list.isEmpty() && list.first().isObject()) {
                server = list.first().toObject();
                break;
            }
        }
        if (!server && settings.contains(QLatin1String("address"))) server = settings;
        if (!server) continue;
        if (!server->value(QLatin1String("address")).isString()) continue;
        const auto port = server->value(QLatin1String("port"));
        if (!port.isDouble() || port.toDouble() != double(port.toInt())) continue;
        return {server->value(QLatin1String("address")).toString(), port.toInt()};
    }
    return {QString(), 0};
}

std::optional<QList<ImportedServer>> parseXrayJson(const QString &text)
{
    QJsonParseError error;
    const auto doc = QJsonDocument::fromJson(text.toUtf8(), &error);
    if (error.error != QJsonParseError::NoError) return std::nullopt;
    QList<QJsonObject> configs;
    if (doc.isArray()) {
        for (const auto &v : doc.array())
            if (v.isObject()) configs << v.toObject();
    } else if (doc.isObject()) {
        configs << doc.object();
    } else {
        return std::nullopt;
    }
    QList<ImportedServer> result;
    int index = 0;
    for (const auto &config : configs) {
        if (!config.value(QLatin1String("outbounds")).isArray()) continue;
        const auto [address, port] = firstServer(config);
        ImportedServer s;
        const auto remarks = config.value(QLatin1String("remarks"));
        s.name = remarks.isString() ? remarks.toString() : (address.isEmpty() ? QStringLiteral("Config %1").arg(index + 1) : address);
        s.json = QString::fromUtf8(QJsonDocument(config).toJson(QJsonDocument::Compact));
        s.address = address;
        s.port = port;
        s.description = config.value(QLatin1String("meta")).toObject().value(QLatin1String("serverDescription")).toString();
        for (const auto &o : config.value(QLatin1String("outbounds")).toArray())
            if (ProxyProtocols.contains(str(o.toObject(), "protocol"))) {
                s.transport = transportOf(o.toObject());
                break;
            }
        result << s;
        ++index;
    }
    return result;
}

/** Titles may be sent as "base64:<data>" to carry non-ASCII text in a header. */
QString decodeTitle(const QString &value)
{
    if (!value.startsWith(QLatin1String("base64:"))) return value;
    return decodeBase64(value.mid(7)).value_or(value);
}

}  // namespace

Body parseBody(const QString &body)
{
    static const QRegularExpression param(QStringLiteral("^#\\s*([A-Za-z][A-Za-z0-9-]{1,63})\\s*:\\s*(.*)$"));
    auto clean = [](QString text) {
        text = text.trimmed();
        if (text.startsWith(QChar(0xFEFF))) text = text.mid(1).trimmed();
        return text;
    };
    QString text = clean(body);
    // A colon never occurs in either base64 alphabet.
    if (!text.contains(QLatin1Char(':')) && !text.startsWith(QLatin1Char('[')) && !text.startsWith(QLatin1Char('{')))
        if (auto decoded = decodeBase64(text)) text = clean(*decoded);
    Body result;
    if (ManualLinks::isWireGuardConfig(text)) {
        if (const auto config = ManualLinks::parseWireGuardConfig(text))
            if (const auto servers = parseXrayJson(QString::fromUtf8(QJsonDocument(*config).toJson(QJsonDocument::Compact))))
                result.servers = *servers;
        return result;
    }
    if (text.startsWith(QLatin1Char('[')) || text.startsWith(QLatin1Char('{'))) {
        if (auto servers = parseXrayJson(text)) {
            result.servers = std::move(*servers);
            return result;
        }
    }
    for (QStringView raw : QStringView(text).tokenize(QLatin1Char('\n'))) {
        const QString line = raw.trimmed().toString();
        if (line.isEmpty()) continue;
        if (line.startsWith(QLatin1Char('#'))) {
            const auto m = param.match(line);
            if (m.hasMatch()) result.parameters.insert(m.captured(1).toLower(), m.captured(2).trimmed());
        } else if (ManualLinks::isLink(line)) {
            if (const auto config = ManualLinks::parse(line))
                if (const auto servers = parseXrayJson(QString::fromUtf8(QJsonDocument(*config).toJson(QJsonDocument::Compact))); servers && !servers->isEmpty())
                    result.servers << servers->first();
        } else if (ShareLinkParser::isShareLink(line)) {
            const auto parsed = ShareLinkParser::parse(line);
            if (!parsed) continue;
            ImportedServer s;
            s.name = parsed->name;
            s.outbound = parsed->outbound;
            s.address = parsed->outbound.address;
            s.port = parsed->outbound.port;
            result.servers << s;
        } else if (RoutingImport::isLink(line)) {
            result.routingLinks << line;
        }
    }
    return result;
}

QList<ImportedServer> parse(const QString &body) { return parseBody(body).servers; }

std::optional<bool> flag(const QString &value)
{
    const QString v = value.trimmed().toLower();
    if (v == QLatin1String("1") || v == QLatin1String("true")) return true;
    if (v == QLatin1String("0") || v == QLatin1String("false")) return false;
    return std::nullopt;
}

SubscriptionMeta parseMeta(const QMap<QString, QString> &headers)
{
    QMap<QString, QString> h;
    for (auto it = headers.cbegin(); it != headers.cend(); ++it) h.insert(it.key().toLower(), it.value());
    QMap<QString, QString> userInfo;
    for (const QString &part : h.value(QStringLiteral("subscription-userinfo")).split(QLatin1Char(';')))
        userInfo.insert(before(part, QStringLiteral("=")).trimmed(), after(part, QStringLiteral("=")).trimmed());
    auto text = [&](const char *name) -> std::optional<QString> {
        const auto key = QLatin1String(name);
        if (!h.contains(key)) return std::nullopt;
        const QString v = h.value(key).trimmed();
        return v.isEmpty() ? std::nullopt : std::optional<QString>(v);
    };
    auto boolean = [&](const char *name) -> std::optional<bool> {
        const auto key = QLatin1String(name);
        return h.contains(key) ? flag(h.value(key)) : std::nullopt;
    };
    auto number = [&](const char *name) -> qint64 {
        bool ok = false;
        const qint64 v = userInfo.value(QLatin1String(name)).toLongLong(&ok);
        return ok ? v : 0;
    };
    auto isHttp = [](const QString &v) { return isWebAddress(QUrl(v, QUrl::StrictMode)); };

    SubscriptionMeta m;
    if (h.contains(QStringLiteral("profile-title"))) m.title = decodeTitle(h.value(QStringLiteral("profile-title")));
    m.upload = number("upload");
    m.download = number("download");
    m.total = number("total");
    m.expire = number("expire");
    m.updateIntervalHours = h.value(QStringLiteral("profile-update-interval")).trimmed().toInt();
    m.supportUrl = h.value(QStringLiteral("support-url"));
    m.webPageUrl = h.value(QStringLiteral("profile-web-page-url"));
    if (h.contains(QStringLiteral("announce"))) m.announce = decodeTitle(h.value(QStringLiteral("announce")));
    m.pingOnOpen = boolean("subscription-ping-onopen-enabled");
    if (const auto result = text("ping-result")) {
        const QString r = result->toLower();
        if (r == QLatin1String("time")) m.pingResult = QStringLiteral("TIME");
        else if (r == QLatin1String("icon")) m.pingResult = QStringLiteral("ICON");
    }
    if (const auto color = text("ping-color")) {
        const QString c = color->toLower();
        if (c == QLatin1String("latency")) m.pingColor = QStringLiteral("LATENCY");
        else if (c == QLatin1String("availability")) m.pingColor = QStringLiteral("AVAILABILITY");
    }
    m.hideSettings = boolean("hide-settings");
    m.hideUrl = boolean("hide-url");
    m.pinned = boolean("subscription-pin");
    const auto sortType = text("subscriptions-sort-type") ? text("subscriptions-sort-type") : text("subscription-sort-type");
    if (sortType == QStringLiteral("without")) m.sort = ServerSort::None;
    else if (sortType == QStringLiteral("ping")) m.sort = ServerSort::Ping;
    else if (sortType == QStringLiteral("alphabet")) m.sort = ServerSort::Name;
    m.updateOnOpen = boolean("subscription-auto-update-open-enable");
    m.autoUpdate = boolean("subscription-auto-update-enable");
    if (const auto t = text("subscription-request-timeout")) {
        bool ok = false;
        const int v = t->toInt(&ok);
        if (ok) m.requestTimeoutSeconds = qBound(5, v, 15);
    }
    m.routingEnabled = boolean("routing-enable");
    m.routing = text("routing");
    m.expandNow = boolean("subscriptions-expand-now") == true;
    m.autoSwitch = boolean("auto-switch");
    m.autoConnect = boolean("subscription-autoconnect");
    if (const auto t = text("subscription-autoconnect-type")) {
        const QString v = t->toLower();
        if (v == QLatin1String("lastused")) m.autoConnectType = AutoConnectType::LastUsed;
        else if (v == QLatin1String("lowestdelay")) m.autoConnectType = AutoConnectType::LowestDelay;
        else if (v == QLatin1String("random")) m.autoConnectType = AutoConnectType::Random;
    }
    m.expireNotify = boolean("notification-subs-expire");
    m.expireBanner = boolean("sub-expire");
    m.renewUrl = text("sub-expire-button-link");
    if (const auto infoText = text("sub-info-text")) {
        SubscriptionInfo info;
        info.text = decodeTitle(*infoText);
        info.color = text("sub-info-color") ? text("sub-info-color")->toLower() : QStringLiteral("blue");
        if (const auto b = text("sub-info-button-text")) info.buttonText = decodeTitle(*b);
        info.buttonUrl = text("sub-info-button-link").value_or(QString());
        m.info = info;
    }
    if (const auto v = text("new-url"); v && isHttp(*v)) m.newUrl = v;
    if (const auto v = text("new-domain"); v && !v->contains(QLatin1Char('/')) && !v->contains(QLatin1Char('?'))
        && !v->contains(QLatin1Char('#')) && !v->contains(QLatin1Char('@')) && isHttp(QStringLiteral("https://") + *v))
        m.newDomain = v;
    if (const auto v = text("fallback-url"); v && isHttp(*v)) m.fallbackUrl = v;
    m.userAgent = text("change-user-agent");
    m.hwidRequired = boolean("subscription-always-hwid-enable");
    m.headers = h;
    return m;
}

QMap<QString, QString> bodyParams(const QString &body) { return parseBody(body).parameters; }

QStringList routingLinks(const QString &body) { return parseBody(body).routingLinks; }

}  // namespace limcore::SubscriptionParser
