#include "xray/ServerResolver.h"

#include <QHostAddress>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkAccessManager>
#include <QNetworkReply>
#include <QRegularExpression>
#include <QUrlQuery>
#include <memory>

namespace limcore::ServerResolver {

namespace {

bool isIpv4(const QString &s)
{
    static const QRegularExpression re(QStringLiteral("^\\d{1,3}(\\.\\d{1,3}){3}$"));
    return re.match(s).hasMatch();
}

bool isDomain(const QString &address) { return !isIpv4(address) && !address.contains(QLatin1Char(':')) && address.contains(QLatin1Char('.')); }

/** Only send the hostname of a well-formed WireGuard endpoint to DoH. */
QString peerDomain(const QString &endpoint)
{
    static const QRegularExpression pattern(QStringLiteral(R"(\A([a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)+\.?):([0-9]{1,5})\z)"));
    const auto match = pattern.match(endpoint);
    if (!match.hasMatch()) return {};
    const int port = match.captured(2).toInt();
    const auto host = match.captured(1);
    return port > 0 && port <= 65535 && host.size() <= 253 && isDomain(host) ? host : QString();
}

QList<QJsonObject> serverObjects(const QJsonObject &outbound)
{
    const QJsonObject settings = outbound.value(QStringLiteral("settings")).toObject();
    QList<QJsonObject> result;
    for (const auto *key : {"vnext", "servers"})
        for (const auto &v : settings.value(QLatin1String(key)).toArray())
            if (v.isObject()) result << v.toObject();
    if (settings.contains(QStringLiteral("address")) && settings.contains(QStringLiteral("port"))) result << settings;
    return result;
}

/** Sets serverName/Host to [domain] wherever they were left to default to the address. */
QJsonObject pinnedStream(QJsonObject stream, const QString &domain)
{
    // Xray takes an empty Host from a TLS or REALITY server name: one the config set stays in charge.
    const QString security = stream.value(QStringLiteral("security")).toString();
    const auto serverName = [&](const char *key) { return stream.value(QLatin1String(key)).toObject().value(QStringLiteral("serverName")).toString(); };
    const bool namedByConfig = (security == QLatin1String("tls") && !serverName("tlsSettings").isEmpty())
        || (security == QLatin1String("reality") && !serverName("realitySettings").isEmpty());
    if (security == QLatin1String("tls")) {
        QJsonObject tls = stream.value(QStringLiteral("tlsSettings")).toObject();
        if (tls.value(QStringLiteral("serverName")).toString().isEmpty()) {
            tls.insert(QStringLiteral("serverName"), domain);
            stream.insert(QStringLiteral("tlsSettings"), tls);
        }
    }
    if (namedByConfig) return stream;
    for (const auto *key : {"wsSettings", "httpupgradeSettings", "xhttpSettings", "splithttpSettings"}) {
        if (!stream.value(QLatin1String(key)).isObject()) continue;
        QJsonObject transport = stream.value(QLatin1String(key)).toObject();
        if (transport.value(QStringLiteral("host")).toString().isEmpty()) {
            transport.insert(QStringLiteral("host"), domain);
            stream.insert(QLatin1String(key), transport);
        }
    }
    return stream;
}

void query(QNetworkAccessManager *network, const QStringList &urls, const QString &domain, int timeoutMs, std::function<void(const QString &)> done)
{
    if (urls.isEmpty()) return done({});
    QUrl url(urls.first());
    QUrlQuery q(url);
    q.addQueryItem(QStringLiteral("name"), domain);
    q.addQueryItem(QStringLiteral("type"), QStringLiteral("A"));
    url.setQuery(q);
    QNetworkRequest request(url);
    request.setRawHeader("Accept", "application/dns-json");
    request.setTransferTimeout(timeoutMs);
    QNetworkReply *reply = network->get(request);
    QObject::connect(reply, &QNetworkReply::finished, reply, [=] {
        reply->deleteLater();
        const QString ip = reply->error() == QNetworkReply::NoError ? parseAnswer(reply->readAll()) : QString();
        if (!ip.isEmpty()) return done(ip);
        query(network, urls.mid(1), domain, timeoutMs, done);
    });
}

}  // namespace

QSet<QString> serverDomains(const QString &configJson)
{
    QSet<QString> result;
    const QJsonArray outbounds = QJsonDocument::fromJson(configJson.toUtf8()).object().value(QStringLiteral("outbounds")).toArray();
    for (const auto &o : outbounds) {
        const auto outbound = o.toObject();
        if (outbound.value(QStringLiteral("protocol")).toString() == QLatin1String("wireguard")) {
            for (const auto &peer : outbound.value(QStringLiteral("settings"))[QStringLiteral("peers")].toArray()) {
                const auto domain = peerDomain(peer.toObject().value(QStringLiteral("endpoint")).toString());
                if (!domain.isEmpty()) result.insert(domain);
            }
            continue;
        }
        for (const auto &server : serverObjects(outbound)) {
            const QString address = server.value(QStringLiteral("address")).toString();
            if (isDomain(address)) result.insert(address);
        }
    }
    return result;
}

QString apply(const QString &configJson, const QMap<QString, QString> &ips)
{
    if (ips.isEmpty()) return configJson;
    QJsonObject config = QJsonDocument::fromJson(configJson.toUtf8()).object();
    QJsonArray outbounds;
    for (const auto &element : config.value(QStringLiteral("outbounds")).toArray()) {
        QJsonObject outbound = element.toObject();
        if (!element.isObject() || !outbound.value(QStringLiteral("settings")).isObject()) {
            outbounds << element;
            continue;
        }
        QJsonObject settings = outbound.value(QStringLiteral("settings")).toObject();
        if (outbound.value(QStringLiteral("protocol")).toString() == QLatin1String("wireguard")) {
            // Both WG and AWG store the endpoint on each peer. They have no SNI or Host to pin.
            auto peers = settings.value(QStringLiteral("peers")).toArray();
            for (qsizetype i = 0; i < peers.size(); ++i) {
                auto peer = peers.at(i).toObject();
                const auto endpoint = peer.value(QStringLiteral("endpoint")).toString();
                const auto domain = peerDomain(endpoint);
                if (domain.isEmpty()) continue;
                const auto ip = ips.value(domain);
                const QHostAddress address(ip);
                if (address.isNull() || !address.scopeId().isEmpty()) continue;
                const bool ipv6 = address.protocol() == QAbstractSocket::IPv6Protocol;
                if (!ipv6 && address.toString() != ip) continue;
                const auto host = ipv6 ? QLatin1Char('[') + address.toString() + QLatin1Char(']') : ip;
                peer.insert(QStringLiteral("endpoint"), host + endpoint.mid(domain.size()));
                peers[i] = peer;
            }
            if (!peers.isEmpty()) settings.insert(QStringLiteral("peers"), peers);
            outbound.insert(QStringLiteral("settings"), settings);
            outbounds << outbound;
            continue;
        }
        QString domain;
        auto replaceIn = [&](QJsonObject server) {
            const QString address = server.value(QStringLiteral("address")).toString();
            if (!ips.contains(address)) return server;
            if (domain.isEmpty()) domain = address;
            server.insert(QStringLiteral("address"), ips.value(address));
            return server;
        };
        auto mapServers = [&](const QString &key) {
            QJsonArray list;
            for (const auto &v : settings.value(key).toArray()) list << (v.isObject() ? QJsonValue(replaceIn(v.toObject())) : v);
            settings.insert(key, list);
        };
        if (settings.value(QStringLiteral("vnext")).isArray()) mapServers(QStringLiteral("vnext"));
        else if (settings.value(QStringLiteral("servers")).isArray()) mapServers(QStringLiteral("servers"));
        else if (settings.contains(QStringLiteral("address"))) settings = replaceIn(settings);
        if (domain.isEmpty()) {
            outbounds << outbound;
            continue;
        }
        outbound.insert(QStringLiteral("settings"), settings);
        outbound.insert(QStringLiteral("streamSettings"), pinnedStream(outbound.value(QStringLiteral("streamSettings")).toObject(), domain));
        outbounds << outbound;
    }
    config.insert(QStringLiteral("outbounds"), outbounds);
    return QString::fromUtf8(QJsonDocument(config).toJson(QJsonDocument::Compact));
}

QString parseAnswer(const QByteArray &body)
{
    for (const auto &a : QJsonDocument::fromJson(body).object().value(QStringLiteral("Answer")).toArray()) {
        const QJsonObject answer = a.toObject();
        if (answer.value(QStringLiteral("type")).toInt() != 1) continue;
        const QString data = answer.value(QStringLiteral("data")).toString();
        return isIpv4(data) ? data : QString();
    }
    return {};
}

void resolve(QNetworkAccessManager *network, const QSet<QString> &domains, const QString &dohUrl, const QString &dohIp,
             std::function<void(const QMap<QString, QString> &)> done, int timeoutMs)
{
    QStringList urls;
    if (dohUrl.startsWith(QLatin1String("https://"))) urls << dohUrl;
    if (!dohIp.trimmed().isEmpty()) urls << QStringLiteral("https://%1/dns-query").arg(dohIp.trimmed());
    if (domains.isEmpty() || urls.isEmpty()) return done({});
    struct State {
        QMap<QString, QString> ips;
        qsizetype left;
    };
    auto state = std::make_shared<State>(State{{}, domains.size()});
    for (const QString &domain : domains) {
        query(network, urls, domain, timeoutMs, [state, domain, done](const QString &ip) {
            if (!ip.isEmpty()) state->ips.insert(domain, ip);
            if (--state->left == 0) done(state->ips);
        });
    }
}

}  // namespace limcore::ServerResolver
