#pragma once

#include "data/Models.h"
#include "data/RoutingProfile.h"

#include <QJsonObject>
#include <QPair>
#include <QSet>
#include <QString>
#include <QStringList>
#include <optional>

namespace limcore {

/** Where traffic enters Xray. Every variant uses the XrayConfigBuilder::TunTag tag. */
struct LocalInbound {
    enum class Kind { Tun, Socks, Proxy };
    Kind kind = Kind::Tun;
    int port = 0;
    QString username;
    QString password;
    bool allowLan = false;

    static LocalInbound tun() { return {}; }
    /** A loopback SOCKS inbound that only accepts these credentials. */
    static LocalInbound socks(int port, const QString &user, const QString &pass) { return {Kind::Socks, port, user, pass, false}; }
    /** Proxy-only mode: apps use this SOCKS inbound directly (empty user = no auth). */
    static LocalInbound proxy(int port, bool allowLan, const QString &user = {}, const QString &pass = {})
    {
        return {Kind::Proxy, port, user, pass, allowLan};
    }
};

/** A local inbound for other apps or LAN devices; an empty username means no authorization. */
struct ProxyInbound {
    int port = 0;
    QString username;
    QString password;
};

/** SOCKS5 and/or HTTP inbounds for other apps or LAN devices. */
struct LocalProxy {
    std::optional<ProxyInbound> socks;
    std::optional<ProxyInbound> http;
    bool allowLan = false;
};

/** User options applied on top of any server config. */
struct ConfigTweaks {
    FragmentSettings fragment;
    MuxSettings mux;
    std::optional<LocalProxy> localProxy;
    std::optional<RoutingProfile> routing;
    /**
     * The tags (lower-cased) of the profile's own geoip.dat / geosite.dat: geoip:/geosite: rules
     * naming others are dropped, so a typo or an older file can't make Xray refuse the config.
     * Empty: the files couldn't be read and every rule stays.
     */
    std::optional<QSet<QString>> geoipTags, geositeTags;
    /** The profile DNS's queryStrategy from the IP preference (UseIPv4, UseIP). */
    QString dnsQueryStrategy;
    /** Off: the tunnel inbound doesn't sniff domains. */
    bool sniffing = true;
    /** Local DNS: tunnel DNS queries go to Xray's DNS, which also listens on this port. */
    std::optional<int> localDnsPort;
    /** Enforce DNS routing in the native core, including full JSON subscriptions. */
    bool dnsThroughVpn = false;
    /** BitTorrent goes direct, past the server (providers flag torrents seen on their servers). */
    bool torrentBypass = false;
    /** With torrentBypass, these processes (torrent clients) go direct too. */
    QStringList torrentProcesses;
};

/** Builds the Xray JSON config the core runs. */
namespace XrayConfigBuilder {

/** Must match libcore.TunInboundTag: traffic stats are read from this inbound. */
inline const QString TunTag = QStringLiteral("tun-in");
inline const QString ProxyTag = QStringLiteral("proxy");
inline const QString FragmentTag = QStringLiteral("fragment");
/** The fragment outbound's "noises": one per line of the packet field; randrange drawn as hex (C5). */
QJsonArray noiseEntries(const FragmentSettings &f);
inline const QString LocalDnsTag = QStringLiteral("dns-in");
inline const QString RoutingDirectTag = QStringLiteral("limcore-direct");
inline const QString RoutingBlockTag = QStringLiteral("limcore-block");
inline const QString ProfileDnsTag = QStringLiteral("limcore-dns");
/** Common BitTorrent ports (as in the OpenWrt app): DHT and peers that sniffing doesn't recognize. */
inline const QString TorrentPorts = QStringLiteral("6881-6889,51413");
inline const QString LocalSocksTag = QStringLiteral("local-socks");
inline const QString LocalHttpTag = QStringLiteral("local-http");
constexpr int TunMtu = 1500;
constexpr int EditorSocksPort = 10808;
constexpr int EditorHttpPort = 10809;

QString build(const Profile &profile, const LocalInbound &inbound = LocalInbound::tun());
QString applyTweaks(const QString &configJson, const ConfigTweaks &tweaks);
/** First plain-IP DNS server of a JSON config, or empty. */
QString jsonDnsServer(const QString &configJson);
/** Preferred IP type "IPv6": freedom outbounds without a strategy try IPv6 first. */
QString preferIpv6(const QString &configJson);
QString withLogs(const QString &configJson, const QString &errorLog, const QString &accessLog, const QString &level = QStringLiteral("info"));
/** A light config for delay tests: outbounds only, everything sent to one proxy outbound. */
QString buildForDelayTest(const Profile &profile, const QString &target = {});
/** Address of the server behind [tag] (or the first proxy outbound), for TCP/ICMP pings. */
std::optional<QPair<QString, int>> serverOf(const Profile &profile, const QString &tag = {});
/** A WireGuard peer's endpoint as address and port. */
std::optional<QPair<QString, int>> wireGuardEndpoint(const QJsonObject &settings);
/**
 * Whether the server answers only over UDP (Hysteria2, WireGuard): a TCP ping can't reach it, so
 * delay tests ping it by ICMP instead.
 */
bool isUdpServer(const Profile &profile, const QString &tag = {});
/** Outbound tags the config's balancers can choose from. */
QStringList balancerMembers(const Profile &profile);

/**
 * B3: why the new Xray won't run this server: Shadowsocks with method none/plain, or VLESS/
 * VMess/Trojan without TLS/REALITY (VMess also with encryption none/zero) to a public address.
 * The first proxy outbound is checked, and a balancer only when every member is such. Empty
 * when the server is fine.
 */
QString plaintextReason(const Profile &profile);
/** The same for one outbound of a config (empty: encrypted, a private address, or not a proxy). */
QString plaintextReason(const QJsonObject &outbound);

/** The inbound tags under which the config's loopback outbounds send their traffic through the rules again. */
QStringList loopbackTags(const QJsonObject &config);
/** A complete config around a single parsed server. */
QString fromOutbound(const Outbound &outbound, const LocalInbound &inbound = LocalInbound::tun());
/** Compact JSON for a QR code. */
QString shareJson(const Profile &profile);
/** The config shown in the server editor, pretty-printed. */
QString editableJson(const Profile &profile);
/** A subscription's full config with its inbounds replaced by ours. */
QString adaptJson(const QString &configJson, const LocalInbound &inbound = LocalInbound::tun());
/** Credentials of the first inbound of [protocol] in a JSON config, for "from JSON" auth. */
std::optional<QPair<QString, QString>> jsonInboundAccount(const QString &configJson, const QString &protocol);
/** Tags of freedom outbounds other than the fragment helper. */
QStringList directOutboundTags(const QString &configJson);
QJsonObject outboundJson(const Outbound &o);

}  // namespace XrayConfigBuilder

}  // namespace limcore
