#pragma once

#include "core/CoreClient.h"
#include "core/CoreWatchdog.h"
#include "core/SleepRecovery.h"
#include "data/ConnectionOptions.h"
#include "data/TrafficStats.h"

#include <QElapsedTimer>
#include <QFuture>
#include <QNetworkAccessManager>
#include <QNetworkProxy>
#include <QObject>
#include <QTimer>
#include <QVariantMap>
#include <deque>
#include <functional>
#include <optional>

namespace limcore {

/** Desktop-specific configuration for the shared Windows and Linux core. */
namespace DesktopConfig {

inline const QString TunName = QStringLiteral("LimCore");
// Our own subnet: 172.19.0.1 and fdfe:dcba:9876::1 are the Xray/sing-box defaults, which Happ
// and other clients already hold, and Windows refuses an address twice.
inline const QString TunAddress4 = QStringLiteral("10.199.36.1/30");
inline const QString TunAddress6 = QStringLiteral("fd6c:696d:636f::1/126");
inline const QString Block6Tag = QStringLiteral("limcore-block6");
inline const QString PerAppDirectTag = QStringLiteral("limcore-app-direct");

/**
 * Xray's TUN inbound for Linux and Windows (Wintun) assigns addresses, DNS and system
 * routes, and binds outbounds to the physical interface so the core's own connections don't
 * loop back into the tunnel. IPv6 is routed in too; with [ipv4Only], sniffed names use IPv4
 * and unidentified IPv6 literals are blocked, so traffic can't
 * leak around the tunnel. An empty [dns] announces none.
 */
QString withXrayTun(const QString &configJson, int mtu, const QString &dns, const QString &excludedRoutes, bool ipv4Only);
/**
 * Per-app proxy (Happ's "Настройки прокси для приложений") with Xray's `process` rules:
 * BYPASS sends the programs direct, ON proxies only them. Placed after the config's DNS rules.
 */
QString withAppServer(const QString &configJson, const QString &secondaryJson, const QStringList &apps, int index);
QString withPerApp(const QString &configJson, const QString &mode, const QStringList &apps);
/** B7: the block list's programs go to a blackhole, by the very first rule, in every mode. */
inline const QString BlockAppsTag = QStringLiteral("limcore-app-block");
QString withBlockedApps(const QString &configJson, const QStringList &apps);
/** The tun inbound without its IPv6 address and route, for a Linux system with IPv6 turned off. */
QString withoutTunIpv6(const QString &configJson);

/** The hidden loopback inbound the core watchdog probes when the config has no other one (Xray TUN). */
inline const QString WatchTag = QStringLiteral("limcore-watch");
/**
 * The loopback port the core watchdog (CoreWatchdog) probes: the watchdog inbound, else the
 * SOCKS/HTTP inbound "tun-in" (system proxy, a TUN provider in front), else a local SOCKS or HTTP
 * inbound reachable on 127.0.0.1. 0 when the config has none.
 */
int watchPort(const QString &configJson);
/**
 * Adds the watchdog's inbound (SOCKS on 127.0.0.1:[port] with a one-time account, so nothing
 * can use it; the watchdog's probe gets a 407) unless the config already has one it can probe.
 */
QString withWatchInbound(const QString &configJson, int port, const QString &user, const QString &password);
/** A proxy into the core through the inbound watchPort() picks, with its account (B11's IP lookup). */
std::optional<QNetworkProxy> loopbackProxy(const QString &configJson);
/** "ip=…" and "loc=…" of Cloudflare's /cdn-cgi/trace, or a bare address (ipify): {ip, country}. */
QVariantMap parseExitIp(const QByteArray &body);

/** A TUN another program makes (Happ's tun-type): the options the core hands to it. */
struct TunProvider {
    QString provider;  // singbox | tun2proxy
    QString stack;     // system | gvisor | mixed
    int mtu = 1500;
    QString dns;
    QString excludedRoutes;
    QString perAppMode;  // sing-box only
    QStringList perAppApps;
    QStringList perAppBlock;  // B7
    /** The user's own sing-box configuration (C4); empty: LimCore's. Per-app proxy is off with it. */
    QString custom;
};
inline const QString TunProviderKey = QStringLiteral("limcoreTun");
/** Windows' Tcpip6 DisabledComponents [value] leaves IPv6 on for a new adapter (the TUN). */
inline bool ipv6OnInterfaces(quint32 value) { return value != 0xFF && !(value & 0x10); }
/**
 * A config whose SOCKS inbound "tun-in" the core puts behind sing-box or tun2proxy
 * (cmd/limcore-core/tunprovider.go): limcoreTun carries the tunnel's options; IPv6 is routed in
 * and, with [ipv4Only], handled by Xray's IPv4 policy as with its own TUN.
 */
QString withTunProvider(const QString &configJson, const TunProvider &tun, bool ipv4Only);

}  // namespace DesktopConfig

/** A change in the core counters. Inbounds count each user's bytes once
 * even if the routing configuration chains several outbounds. */
struct TrafficSample {
    TrafficAmount proxy, direct, user;
    static TrafficSample between(const CoreStats &current, const CoreStats &previous, const QStringList &proxyTags,
                                 const QStringList &directTags);
};

/**
 * Connects the selected server: builds its Xray config (XrayConfigBuilder + ConnectionOptions),
 * runs it in the core, and points Windows at it (system proxy or Xray's TUN with system routes).
 */
class ConnectionManager : public QObject {
    Q_OBJECT
    Q_PROPERTY(State state READ state NOTIFY statusChanged)
    Q_PROPERTY(bool up READ isUp NOTIFY statusChanged)
    Q_PROPERTY(QString profileName READ profileName NOTIFY statusChanged)
    Q_PROPERTY(QString mode READ modeName NOTIFY statusChanged)
    Q_PROPERTY(qint64 since READ since NOTIFY statusChanged)
    Q_PROPERTY(QString error READ error NOTIFY statusChanged)
    /** proxyUp/proxyDown/directUp/directDown (bytes/s) and proxyUpTotal… (bytes) of this connection. */
    Q_PROPERTY(QVariantMap traffic READ traffic NOTIFY trafficChanged)
    /** {ip, country} the sites see through the connection, looked up when main_stats is on (B11). */
    Q_PROPERTY(QVariantMap exitIp READ exitIp NOTIFY exitIpChanged)

public:
    enum class State { Disconnected, Connecting, Connected, Disconnecting };
    Q_ENUM(State)

    static inline const QString ErrorNeedsService = QStringLiteral("needs-service");
    static inline const QString ErrorServiceOutdated = QStringLiteral("service-outdated");
    /** C10: update.json asks this version to update first, or blocks it. */
    static inline const QString ErrorUpdateRequired = QStringLiteral("update-required");
    static inline const QString ErrorVersionBlocked = QStringLiteral("version-blocked");

    /** The texts A3.3 asks for, one per way the service can fail; [detail] is its error, if any. */
    static QString serviceUnavailableText(const QString &detail);
    static QString serviceHungText();
    static QString serviceStoppedText(const QString &reason);
    static QString serviceNoRightsText();
    static QString serviceRestartFailedText();
    /** The text for a core error that is about the service, else [error] itself. */
    static QString serviceErrorText(const QString &error);

    ConnectionManager(Settings &settings, ProfileRepository &repository, ConnectionOptions &options, TrafficStats &traffic, CoreClient &core,
                      QObject *parent = nullptr);

    State state() const { return m_state; }
    bool isUp() const { return m_state == State::Connected || m_state == State::Connecting; }
    QString profileName() const { return m_profileName; }
    QString modeName() const { return m_mode ? m_mode->name() : QString(); }
    qint64 since() const { return m_since; }
    QString error() const { return m_error; }
    QVariantMap traffic() const { return m_traffic; }
    QVariantMap exitIp() const { return m_exitIp; }

    /** The installed LimCore service runs an older core than this app ships. */
    std::function<bool()> serviceOutdated = [] { return false; };
    /** C10: the updater's gate ("required", "blocked" or ""); anything but "" refuses to connect. */
    std::function<QString()> updateGate = [] { return QString(); };
    /** Whether this process may run a TUN itself (it is elevated). */
    std::function<bool()> isAdmin = [] { return false; };
    /** While true a pending reconnect waits (a setting is being typed in). */
    std::function<bool()> holdReconnect = [] { return false; };
    /** The geo files of a routing profile, downloaded first if missing (RoutingManager::ensureFiles). */
    std::function<void(const QString &profileId, std::function<void(bool ok)> done)> ensureGeoFiles = [](const QString &, std::function<void(bool)> done) { done(false); };

    /**
     * Xray's error when it can't use the geo files (failed to load / open / unmarshal geoip.dat or
     * geosite.dat, a code not found in them, invalid wire-format data): the text the geo error
     * dialog shows, empty for any other error.
     */
    static QString geoErrorText(const QString &error);

    /**
     * "Server dead or DNS blocked" (A4) from the DNS counts of a TUN connection [elapsedMs] old:
     * -1 every one of at least DnsMinQueries queries failed after DnsWindowMs, 1 one was answered
     * (healthy, no more checks), 0 not decided yet. After DnsGiveUpMs without enough queries the
     * check ends (1).
     */
    static int dnsVerdict(qint64 elapsedMs, qint64 answered, qint64 failed);
    static constexpr qint64 DnsWindowMs = 20'000;
    static constexpr qint64 DnsMinQueries = 5;
    static constexpr qint64 DnsGiveUpMs = 60'000;
    static QString serverUnreachableText();
    /** The fixed local ports of [config]'s SOCKS/HTTP inbounds (A6: the ones that can be taken). */
    static QList<quint16> fixedInboundPorts(const QString &configJson);
    static QString samePortsText();

    /** A6: ends the program holding a port; empty on success, else why not. Then connects again. */
    Q_INVOKABLE QString killPortOwner(qint64 pid);

    Q_INVOKABLE void toggle();
    /** Connects to the selected server, or reconnects if already connected (server or settings changed). */
    Q_INVOKABLE void connectSelected();
    Q_INVOKABLE void disconnectNow();
    /** Restore any interrupted change before other connection work. */
    void recoverProxy();
    /** A manual reset also stops a leftover core if the UI already says disconnected. */
    void resetTunnel(std::function<void(bool)> done);
    /** Applies changed settings or another server if a connection is up; a burst of calls
     *  (several settings changed at once) reconnects once. */
    Q_INVOKABLE void reconnectIfActive();
    Q_INVOKABLE void clearError();
    /** On app exit: the system proxy must not keep pointing at a core that is gone. */
    void shutdown();
    /** The system goes to sleep (SleepWatch): the connection is remembered, nothing is turned off. */
    void prepareForSleep();
    /** The system woke up (SleepWatch::woke): a surviving tunnel is kept, a lost one reconnected (A1). */
    void resumeFromSleep(quint64 wakeId, qint64 atMs);
    SleepRecovery &sleepRecovery() { return m_sleep; }

    /** The config the core runs for [profile] in [mode]. */
    QString buildConfig(const Profile &profile, TunnelMode mode);

signals:
    /** A new connect/disconnect command supersedes any deferred startup choice. */
    void connectionRequested();
    void statusChanged();
    void trafficChanged();
    void exitIpChanged();
    /** Connecting failed: the core's own [error] (untranslated) in [mode], for telemetry. */
    void connectFailed(const QString &error, const QString &mode);
    /** Xray refused the routing profile's geo files (geoErrorText): update them, or connect without the profile. */
    void geoFailed(const QString &text);
    /** A connection with the routing profile left out ("Запустить") came up or failed. */
    void connectedWithoutRouting(bool ok);
    /** B5: [product] ([file]) sends our connections back into the TUN; [ourFiles] go to its exceptions. */
    void trafficIntercepted(const QString &product, const QString &file, const QStringList &ourFiles);
    /** A6: the core couldn't open [port]: another program ([name], [pid], [path]; empty if unknown) has it. */
    void portBusy(int port, const QString &name, qint64 pid, const QString &path);
    /** A4: every DNS query through the TUN failed; the connection was ended. [profileId] is that server. */
    void serverUnreachable(const QString &profileId, const QString &name);
    /** The core used the processor heavily with little traffic; [report] says where the time went. */
    void coreCpuReport(const QString &report);
    /** The core stopped answering on its local inbound and the connection was restarted (A2). */
    void coreRestarted();

private:
    using Step = std::function<void(std::function<void()> finished)>;
    void enqueue(Step step);
    void runNext();
    void connectStep(std::function<void()> finished);
    void requestDisconnect(bool force, std::function<void(bool)> done);
    void stopSession(std::function<void(const QString &)> done);
    void showDisconnected(const QString &message);
#if defined(Q_OS_LINUX) || defined(Q_OS_WIN)
    void lockdown(int operation, std::function<void(bool)> done, const QString &config = {});
#endif
    void startCore(const QString &config, const QString &name, TunnelMode mode, std::function<void()> finished);
    /** Points the core at the geo data the routing profile wants, downloading it if needed. */
    void prepareAssets(const Profile &profile, std::function<void(const QString &error)> then);
    void startResolved(const QString &config, const Profile &profile, TunnelMode mode, std::function<void()> finished);
    void setStatus(State state, const QString &name = {}, std::optional<TunnelMode> mode = std::nullopt, qint64 since = 0, const QString &error = {});
    void changeProxy(bool enable, std::function<void(bool)> done);
    /** The DNS server the TUN announces for [profile]. */
    QString tunDnsServer(const Profile *profile) const;
    /** The watchdog found the core hung: the same connection again, without an error shown. */
    void restartHungCore(int port);
    /** The service's heartbeat answers and their events (A3): a connection it ended is ended here too. */
    void serviceEvent(const QString &kind, const QString &detail);
    void serviceLost(bool hung);
    /** Ends a connection the service lost, with [message] shown. */
    void dropConnection(const QString &message);
    /** Stops the core and connects the selected server again (watchdog, wake from sleep). */
    void restartStep(std::function<void()> finished);
    /** Whether the running core and its tunnel (or local proxy) are still there. */
    void checkTunnel(std::function<void(bool alive)> done);
    /** Statistics and the watchdog for the connection the core runs. */
    void monitor();
    /** B5: five seconds into a TUN connection, whether a web filter sends its connections back in. */
    void checkInterception(qint64 since);
    void startStats(const QString &config);
    void stopStats();
    void pollStats();
    void accountTraffic(const CoreStats &stats, bool showSpeed);
    void finalSample(std::function<void()> done);

    Settings &m_settings;
    ProfileRepository &m_repository;
    ConnectionOptions &m_options;
    TrafficStats &m_trafficStats;
    CoreClient &m_core;
    QNetworkAccessManager m_network;
    void lookupExitIp();
    void clearExitIp();
    void requestExitIp(int attempt);
    QNetworkAccessManager *m_exitNetwork = nullptr;
    QVariantMap m_exitIp;

    State m_state = State::Disconnected;
    QString m_profileName;
    std::optional<TunnelMode> m_mode;
    qint64 m_since = 0;
    QString m_error;
    QVariantMap m_traffic;
    QFuture<bool> m_proxyJob;
    bool m_systemProxySet = false;
    bool m_shuttingDown = false;

    std::deque<Step> m_queue;
    bool m_running = false;

    QTimer m_reconnectTimer;
    QTimer m_statsTimer;
    bool m_statsPending = false;
    quint64 m_statsGeneration = 0;
    QStringList m_proxyTags, m_directTags, m_allTags;
    CoreStats m_lastStats;
    QElapsedTimer m_sampleTime;
    int m_ticks = 0;
    /** The SOCKS inbound a TUN provider talks to, kept while it runs (A5). */
    struct ProviderSocks {
        QString kind;
        int port = 0;
        QString user, password;
    } m_providerSocks;
    /** The DNS check of this connection is over (A4). */
    bool m_dnsDecided = false;
    /** A leftover core of ours on a port was stopped once for this connect (A6). */
    bool m_portCleanupTried = false;
    CoreWatchdog m_watchdog;
    SleepRecovery m_sleep;
    /** The config the core runs now and its mode (empty while not connected). */
    QString m_runningConfig;
    std::optional<TunnelMode> m_runningMode;
};

}  // namespace limcore
