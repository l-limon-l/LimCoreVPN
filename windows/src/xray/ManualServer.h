#pragma once

#include <QJsonObject>
#include <QString>
#include <QStringList>
#include <QVariantMap>

namespace limcore {

/**
 * Happ's manual entry («Ручной ввод», docs/happ-spec/happ-desktop.md C1): a server typed in field
 * by field, turned into an Xray config with one proxy outbound and stored like any JSON profile.
 * A port of shared/xray/ManualServer.kt (same fields and output): every field is text as typed;
 * blank ones are left out so Xray's defaults apply.
 */
struct ManualServer {
    QString protocol = QStringLiteral("vless");
    QString name;
    QString address;
    QString port = QStringLiteral("443");
    /** UUID (VLESS, VMess), password (Trojan, Shadowsocks, Socks) or auth (Hysteria). */
    QString secret;
    QString flow;
    /** VLESS encryption, VMess security or Shadowsocks method. */
    QString encryption;
    QString user;
    /** Shadowsocks: UDP over TCP («UDP через TCP»). */
    bool uot = false;
    // WireGuard.
    QString secretKey;
    QString localAddress = QStringLiteral("10.0.0.2/32");
    QString peerPublicKey;
    QString preSharedKey;
    QString reserved;
    QString wgMtu = QStringLiteral("1420");
    QString allowedIps = QStringLiteral("0.0.0.0/0, ::/0");
    /** PersistentKeepalive in seconds. Empty leaves it off. */
    QString wgKeepAlive;
    /** DNS server IP addresses for the WireGuard outbound, separated by commas. */
    QString wgDns;
    /** AmneziaWG [Interface] options only, one Key = Value per line. */
    QString awgOptions;
    // Hysteria2.
    QString obfsPassword;
    QString hopPorts;
    QString hopInterval = QStringLiteral("30");
    QString udpIdleTimeout;
    // Transport.
    QString network = QStringLiteral("tcp");
    QString headerType = QStringLiteral("none");
    QString host;
    QString path;
    QString xhttpMode = QStringLiteral("auto");
    QString xhttpExtra;
    QString serviceName;
    QString authority;
    bool multiMode = false;
    QString kcpMtu, kcpTti, kcpCwndMultiplier, kcpMaxSendingWindow;
    QString finalMask;
    // TLS / REALITY.
    QString security = QStringLiteral("none");
    QString sni;
    QString fingerprint;
    QString alpn;
    bool allowInsecure = false;
    QString pinnedPeerCertSha256;
    QString verifyPeerCertByName;
    QString echConfigList;
    QString publicKey;
    QString shortId;
    QString spiderX;
    QString mldsa65Verify;
    /** Custom: an outbound object, or a whole config with "outbounds". */
    QString customJson;

    /** What's wrong with a field; the form names it. */
    enum class Problem { None, Address, Port, Secret, Keys, Number, Json, Amnezia };

    /** The Xray config (as text); empty with [problem] set when a field is wrong. */
    QString toConfig(Problem *problem = nullptr) const;

    bool hasTransport() const;
    bool hasSecurity() const;

    /** From QML's form (keys as the field names above). */
    static ManualServer fromMap(const QVariantMap &map);
    /** The text for a problem. */
    static QString problemText(Problem problem);

    static const QStringList Protocols;
    static const QStringList Flows;
    static const QStringList VmessSecurity;
    static const QStringList SsMethods;
    static const QStringList Networks;
    static const QStringList HeaderTypes;
    static const QStringList KcpHeaderTypes;
    static const QStringList XhttpModes;
    static const QStringList Securities;
    static const QStringList Fingerprints;
    static const QStringList Alpns;
    static QString label(const QString &protocol);
};

}  // namespace limcore
