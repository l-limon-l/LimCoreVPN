#pragma once

#include <QMap>
#include <QSet>
#include <QString>
#include <functional>

class QNetworkAccessManager;

namespace limcore::ServerResolver {

/**
 * Happ's "Resolve server": server domains are resolved over DoH before connecting and replaced
 * by their IPs, so a poisoned or blocked system resolver can't stop the connection. The TLS
 * server name and the transport's Host stay the original domain.
 */

/** Domains of the servers in a config's proxy outbounds. */
QSet<QString> serverDomains(const QString &configJson);
/** Replaces server domains found in [ips] and pins SNI/Host to the original names. */
QString apply(const QString &configJson, const QMap<QString, QString> &ips);
/** First A record in a DoH JSON answer, or empty. */
QString parseAnswer(const QByteArray &body);

/**
 * A records of [domains] over DoH (the JSON API of Cloudflare/Google-style servers): [dohUrl]
 * first, then the same path on [dohIp] in case the name itself is blocked. Names that fail
 * are left out of the result.
 */
void resolve(QNetworkAccessManager *network, const QSet<QString> &domains, const QString &dohUrl, const QString &dohIp,
             std::function<void(const QMap<QString, QString> &ips)> done, int timeoutMs = 5000);

}  // namespace limcore::ServerResolver
