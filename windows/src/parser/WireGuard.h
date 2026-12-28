#pragma once

#include "xray/ManualServer.h"

#include <QMap>
#include <optional>

namespace limcore {

/** Common validation and Xray settings for the manual form, share links and .conf files. */
struct WireGuard {
    struct Peer {
        QString endpoint, publicKey, preSharedKey, allowedIps, keepAlive;
    };
    QString secretKey, address, mtu, reserved, dns;
    QList<Peer> peers;
    QMap<QString, QString> options;
    bool requireAmnezia = false;
    bool strictKeys = true;

    static QString endpoint(const QString &host, int port);
    static QString optionName(const QString &name);
    static std::optional<WireGuard> fromConf(const QString &text, const QMap<QString, QString> &ifaceDefaults,
                                             const QMap<QString, QString> &peerDefaults);
    /** Recognised query keys only. Unrelated URL parameters do not become device options. */
    void readQuery(const QMap<QString, QString> &query);
    bool readOptions(const QString &text);
    ManualServer::Problem settings(QJsonObject &out) const;
};

}  // namespace limcore
