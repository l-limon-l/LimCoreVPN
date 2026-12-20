#include "parser/SubscriptionParser.h"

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
        if (!config.contains(QLatin1String("outbounds"))) continue;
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

QList<ImportedServer> parse(const QString &body)
{
    QString text = body.trimmed();
    if (text.startsWith(QChar(0xFEFF))) text.remove(0, 1);
    if (text.startsWith(QLatin1Char('[')) || text.startsWith(QLatin1Char('{'))) {
        if (auto servers = parseXrayJson(text)) return *servers;
    }
    const QStringList rawLines = text.split(QLatin1Char('\n'));
    bool anyLink = false;
    for (const QString &l : rawLines) anyLink = anyLink || ShareLinkParser::isShareLink(l.trimmed().remove(QLatin1Char('\r')));
    QString lines = text;
    if (!anyLink) lines = decodeBase64(text).value_or(text);
    QList<ImportedServer> result;
    for (QString line : lines.split(QLatin1Char('\n'))) {
        line = line.trimmed();
        if (ManualLinks::isLink(line)) {
            // hysteria2://, socks:// and wireguard:// links are kept as the Xray JSON of the server they describe.
            if (const auto config = ManualLinks::parse(line))
                if (const auto servers = parseXrayJson(QString::fromUtf8(QJsonDocument(*config).toJson(QJsonDocument::Compact))); servers && !servers->isEmpty())
                    result << servers->first();
            continue;
        }
        if (!ShareLinkParser::isShareLink(line)) continue;
        const auto parsed = ShareLinkParser::parse(line);
        if (!parsed) continue;
        ImportedServer s;
        s.name = parsed->name;
        s.outbound = parsed->outbound;
        s.address = parsed->outbound.address;
        s.port = parsed->outbound.port;
        result << s;
    }
    return result;
}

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
    auto isHttp = [](const QString &v) { return v.startsWith(QLatin1String("http://")) || v.startsWith(QLatin1String("https://")); };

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
    if (const auto v = text("new-domain"); v && !v->contains(QLatin1Char('/')) && !v->contains(QLatin1Char(' '))) m.newDomain = v;
    if (const auto v = text("fallback-url"); v && isHttp(*v)) m.fallbackUrl = v;
    m.userAgent = text("change-user-agent");
    m.hwidRequired = boolean("subscription-always-hwid-enable");
    m.headers = h;
    return m;
}

QMap<QString, QString> bodyParams(const QString &body)
{
    static const QRegularExpression param(QStringLiteral("^#\\s*([A-Za-z][A-Za-z0-9-]{1,63})\\s*:\\s*(.*)$"));
    auto scan = [](const QString &text) {
        QMap<QString, QString> params;
        for (const QString &line : text.split(QLatin1Char('\n'))) {
            const auto m = param.match(line.trimmed());
            if (m.hasMatch()) params.insert(m.captured(1).toLower(), m.captured(2).trimmed());
        }
        return params;
    };
    const QString text = body.trimmed();
    if (text.startsWith(QLatin1Char('{')) || text.startsWith(QLatin1Char('['))) return {};
    QMap<QString, QString> params = scan(text);
    if (params.isEmpty())
        if (const auto decoded = decodeBase64(QString(text).remove(QLatin1Char('\n')).remove(QLatin1Char('\r')))) params = scan(*decoded);
    return params;
}

QStringList routingLinks(const QString &body)
{
    auto scan = [](const QString &text) {
        QStringList links;
        for (const QString &line : text.split(QLatin1Char('\n')))
            if (RoutingImport::isLink(line)) links << line.trimmed();
        return links;
    };
    QStringList links = scan(body);
    // A base64 list of links carries them inside.
    if (links.isEmpty() && !body.trimmed().startsWith(QLatin1Char('{')) && !body.trimmed().startsWith(QLatin1Char('[')))
        if (const auto decoded = decodeBase64(QString(body).remove(QLatin1Char('\n')).remove(QLatin1Char('\r')).trimmed())) links = scan(*decoded);
    return links;
}

}  // namespace limcore::SubscriptionParser
