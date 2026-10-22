#pragma once

#include "app/ServerListModel.h"
#include "core/AppLog.h"
#include "core/ConnectionManager.h"
#include "core/CoreClient.h"
#include "core/Pinger.h"
#include "core/ServiceManager.h"
#include "core/Promo.h"
#include "core/Telemetry.h"
#include "core/Updater.h"
#include "data/ConnectionOptions.h"
#include "data/ProfileRepository.h"
#include "data/Settings.h"
#include "data/TrafficStats.h"

#include <QObject>
#include <QSet>
#include <QTimer>
#include <QVariantMap>
#include <QWindow>
#include <memory>

namespace limcore {

/**
 * Everything the Windows app is made of, as one object QML talks to (`App`): settings,
 * servers, the connection, the service, pings, toasts and the app's actions. The Compose
 * app's DesktopApp, ported.
 */
class AppController : public QObject {
    Q_OBJECT
    Q_PROPERTY(Settings *settings READ settings CONSTANT)
    Q_PROPERTY(ServerListModel *servers READ servers CONSTANT)
    Q_PROPERTY(ConnectionManager *connection READ connection CONSTANT)
    Q_PROPERTY(ServiceManager *service READ service CONSTANT)
    Q_PROPERTY(CoreClient *core READ core CONSTANT)
    Q_PROPERTY(Updater *updater READ updater CONSTANT)
    Q_PROPERTY(Promo *promo READ promo CONSTANT)
    Q_PROPERTY(AppLog *log READ log CONSTANT)
    Q_PROPERTY(QString version READ version CONSTANT)
    Q_PROPERTY(bool isAdmin READ isAdmin CONSTANT)
    Q_PROPERTY(bool isPackaged READ isPackaged CONSTANT)
    /** Linux: Steam's Game Mode (full screen, no tray, Steam's keyboard) and a Steam Deck. */
    Q_PROPERTY(bool gameMode READ gameMode CONSTANT)
    Q_PROPERTY(bool steamDeck READ steamDeck CONSTANT)
    /** Delay per profile id: absent = not measured, -2 = measuring, -1 = failed, else ms. */
    Q_PROPERTY(QVariantMap pings READ pings NOTIFY pingsChanged)
    /** Bumps with every delay result; rows read theirs with pingOf (App.pings copies the whole map). */
    Q_PROPERTY(int pingRevision READ pingRevision NOTIFY pingsChanged)
    /** Ids of subscriptions being downloaded. */
    Q_PROPERTY(QStringList refreshing READ refreshing NOTIFY refreshingChanged)
    Q_PROPERTY(QString message READ message NOTIFY messageChanged)
    /** A running DPI bypass ("zapret"), empty if none: it breaks the VPN. */
    Q_PROPERTY(QString interceptor READ interceptor NOTIFY interceptorChanged)
    /** Its programs for the conflict dialog ("zapret (winws.exe)"). */
    Q_PROPERTY(QStringList interceptorPrograms READ interceptorPrograms NOTIFY interceptorChanged)
    /** Minutes the system clock is off from subscription servers' time; 0 while it's right. */
    Q_PROPERTY(int clockSkewMinutes READ clockSkewMinutes NOTIFY clockSkewChanged)
    Q_PROPERTY(QString selectedId READ selectedId NOTIFY selectionChanged)
    Q_PROPERTY(QString selectedName READ selectedName NOTIFY selectionChanged)
    Q_PROPERTY(QString selectedFlag READ selectedFlag NOTIFY selectionChanged)
    /** This PC's hwid/os/osVersion/model, and what subscription requests really send. */
    Q_PROPERTY(QVariantMap realDevice READ realDevice CONSTANT)
    Q_PROPERTY(QVariantMap device READ device NOTIFY deviceChanged)
    Q_PROPERTY(bool serviceBusy READ serviceBusy NOTIFY serviceBusyChanged)
    /** Today / month / total traffic and the first day counted. */
    Q_PROPERTY(QVariantMap trafficSummary READ trafficSummary NOTIFY trafficSummaryChanged)
    /** Routing profiles {id, name} and the active one's id. */
    Q_PROPERTY(QVariantList routingProfiles READ routingProfiles NOTIFY routingChanged)
    Q_PROPERTY(QString activeRoutingId READ activeRoutingId NOTIFY routingChanged)
    Q_PROPERTY(QString activeRoutingName READ activeRoutingName NOTIFY routingChanged)
    Q_PROPERTY(bool launchAtLogin READ launchAtLogin WRITE setLaunchAtLogin NOTIFY launchAtLoginChanged)
    Q_PROPERTY(QStringList autoCredentials READ autoCredentials NOTIFY autoCredentialsChanged)
    Q_PROPERTY(QStringList autoHttpCredentials READ autoHttpCredentials NOTIFY autoCredentialsChanged)
    Q_PROPERTY(bool hasData READ hasData NOTIFY hasDataChanged)
    /** Telemetry is set up in this build (Telemetry::Endpoint): its settings and "Send to the developer" show. */
    Q_PROPERTY(bool telemetryEnabled READ telemetryEnabled CONSTANT)
    /** The last run crashed and error reports are set to "Ask": the window offers to send this. */
    Q_PROPERTY(bool crashPending READ crashPending NOTIFY crashPendingChanged)

public:
    explicit AppController(bool autostarted, QObject *parent = nullptr);
    ~AppController() override;

    Settings *settings() const { return m_settings.get(); }
    ServerListModel *servers() const { return m_servers.get(); }
    ConnectionManager *connection() const { return m_connection.get(); }
    ServiceManager *service() const { return m_service.get(); }
    CoreClient *core() const { return m_core.get(); }
    Updater *updater() const { return m_updater.get(); }
    Promo *promo() const { return m_promo.get(); }
    AppLog *log() const { return &AppLog::instance(); }
    QString version() const { return QStringLiteral(LIMCORE_VERSION); }
    bool isAdmin() const;
    bool isPackaged() const;
    QVariantMap pings() const { return m_pings; }
    int pingRevision() const { return m_pingRevision; }
    /** One server's delay: undefined = not measured, -2 = measuring, < 0 = failed. */
    Q_INVOKABLE QVariant pingOf(const QString &profileId) const { return m_pings.value(profileId); }
    QStringList refreshing() const;
    QString message() const { return m_message; }
    QString selectedId() const;
    QString selectedName() const;
    QString selectedFlag() const;
    QVariantMap realDevice() const;
    QVariantMap device() const;
    bool serviceBusy() const { return m_service->busy(); }
    QVariantMap trafficSummary() const;
    QVariantList routingProfiles() const;
    QString activeRoutingId() const;
    QString activeRoutingName() const;
    bool launchAtLogin() const;
    void setLaunchAtLogin(bool enabled);
    QStringList autoCredentials();
    QStringList autoHttpCredentials();
    bool hasData() const;
    bool telemetryEnabled() const { return m_telemetry->enabled(); }
    bool crashPending() const { return !m_pendingCrash.isEmpty(); }
    /** Sends the last run's crash report; [always] also sets error reports to "Send automatically". */
    Q_INVOKABLE void sendCrashReport(bool always);
    Q_INVOKABLE void declineCrashReport();
    /**
     * Sends the logs (scrubbed) to the developer; logsSent answers with the code for support.
     * [extra] is appended as is (the Decky plugin's own logs).
     */
    Q_INVOKABLE void sendLogs(const QString &note, const QString &extra = QString());
    /** An error in the Decky plugin itself, sent like a crash when error reports are "Send automatically". */
    void reportPluginError(const QString &message, const QString &stack, const QString &log);

    /**
     * The self-test (LIMCORE_SELFTEST): actions that leave the app — UAC, the browser, Explorer,
     * quitting, the clipboard, the core — only log what they would do.
     */
    void setTestMode(bool on);
    bool testMode() const { return m_testMode; }
    /**
     * Linux --headless: LimCore without a window, driven by the Decky plugin in a Steam Deck's
     * Game Mode. Always TUN (nothing else reaches games), no automatic updates or connect on open.
     */
    void setHeadless(bool on);
    bool headless() const { return m_headless; }

    /** Called once the window is up: service, core, updates on start, autoconnect. */
    void start();
    /** Before the process exits. */
    void shutdown();

    Q_INVOKABLE void showMessage(const QString &text, int ms = 3500);
    QString interceptor() const { return m_interceptor; }
    QStringList interceptorPrograms() const { return m_interceptorPrograms; }
    int clockSkewMinutes() const { return m_clockSkewMinutes; }
    /** Stops the bypass (its service or process; through the LimCore service, which has the rights). */
    Q_INVOKABLE void stopInterceptors();
    Q_INVOKABLE void consumeMessage();

    /** Pasted text: a subscription URL, share links, Xray JSON or a limcore:// / happ:// link. */
    Q_INVOKABLE void importText(const QString &text);
    /** limcore://, happ:// links (from the clipboard or a second launch); true if it was one. */
    Q_INVOKABLE bool handleDeepLink(const QString &text);
    Q_INVOKABLE void addSubscription(const QString &url, const QString &name, bool hideSettings, bool allowInsecure);
    Q_INVOKABLE void refresh(const QString &subscriptionId);
    Q_INVOKABLE void refreshAll();
    Q_INVOKABLE void deleteSubscription(const QString &id);
    Q_INVOKABLE void deleteProfile(const QString &id);
    Q_INVOKABLE void togglePin(const QString &subscriptionId);
    Q_INVOKABLE QString subscriptionUrl(const QString &subscriptionId) const;
    Q_INVOKABLE void select(const QString &profileId);
    /** Selects and connects (the server's own entry in its context menu). */
    Q_INVOKABLE void connectTo(const QString &profileId);

    Q_INVOKABLE void pingProfiles(const QStringList &ids);
    Q_INVOKABLE void pingGroup(const QString &groupId);
    Q_INVOKABLE void pingAll();
    Q_INVOKABLE bool groupPinging(const QString &groupId) const;

    /** The server's share link, or its config as JSON. */
    Q_INVOKABLE QString shareText(const QString &profileId) const;
    Q_INVOKABLE QString editableJson(const QString &profileId) const;
    Q_INVOKABLE QString profileName(const QString &profileId) const;
    /** Servers as {id, name, flag} in the stored order: all, or one group's ("manual" = added by hand). */
    Q_INVOKABLE QVariantList serverEntries(const QString &groupId = QString()) const;
    /** The tray's first level: subscriptions (pinned first) and "My servers", as {id, title, count}. */
    Q_INVOKABLE QVariantList serverGroups() const;
    /** Saves an edited server once Xray accepts its config; profileSaved(error) answers. */
    /** Opens the server editor (Happ's "Редактирование конфигурации сервера"). */
    Q_INVOKABLE void editProfile(const QString &profileId) { emit editRequested(profileId); }
    /** Opens a subscription's window: "edit", "settings" or "routing". */
    Q_INVOKABLE void openSubscription(const QString &id, const QString &what) { emit subscriptionRequested(id, what); }
    Q_INVOKABLE void saveProfileJson(const QString &profileId, const QString &name, const QString &json);

    Q_INVOKABLE void setTunnelMode(bool tun, bool systemProxy);
    Q_INVOKABLE void installService(bool connectAfter = false);
    Q_INVOKABLE void uninstallService();

    /** A subscription's own options for its edit, settings and routing pages (empty if gone). */
    Q_INVOKABLE QVariantMap subscriptionInfo(const QString &id) const;
    /** One of those options: autoUpdate, autoUpdateHours, updateOnOpen, pingOnOpen, sort ("" = as in
     *  Settings), timeout (0 = as in Settings), sendHwid, routingEnabled, routingProfileId ("" = the active one). */
    Q_INVOKABLE void setSubscriptionOption(const QString &id, const QString &key, const QVariant &value);
    /** The edit dialog: title, URL (kept when hidden) and the download options. */
    Q_INVOKABLE void editSubscription(const QString &id, const QString &title, const QString &url, bool hideSettings, bool encrypted,
                                      bool allowInsecure, bool hwidInCookie);

    /** A routing profile as editable fields (lists one item per line, hosts "host ip"); a new one for "". */
    Q_INVOKABLE QVariantMap routingProfile(const QString &id) const;
    /** Saves an edited or new profile; returns an error ("name taken") or "". */
    Q_INVOKABLE QString saveRoutingProfile(const QVariantMap &fields);
    /** Happ's JSON of a profile, or its limcore://routing/add link. */
    Q_INVOKABLE QString exportRouting(const QString &id, bool asLink) const;
    Q_INVOKABLE QStringList domainStrategies() const;
    /** A profile's own geo files: "none" (it has none), "missing", "downloading" or "ready". */
    Q_INVOKABLE QString geoState(const QString &profileId) const;
    /** Downloads a profile's geo files (through the core, so the service gets them where it reads). */
    Q_INVOKABLE void downloadGeo(const QString &profileId);
    /** Whether the text is an IPv4 network (10.0.0.0/8) or address. */
    Q_INVOKABLE bool validCidr(const QString &text) const;
    /** This PC's IPv4 addresses on its networks, for "Current IP" when LAN connections are allowed. */
    Q_INVOKABLE QStringList localAddresses() const;
    Q_INVOKABLE void setActiveRouting(const QString &id);
    Q_INVOKABLE void deleteRouting(const QString &id);
    Q_INVOKABLE void importRouting(const QString &text);

    Q_INVOKABLE void resetUserData();
    Q_INVOKABLE void resetSettings();
    Q_INVOKABLE void resetTunnel();
    Q_INVOKABLE void resetTraffic();
    Q_INVOKABLE void setDevice(const QString &hwid, const QString &os, const QString &osVersion, const QString &model);
    Q_INVOKABLE QString randomHwid() const;
    Q_INVOKABLE bool validDeviceValue(const QString &value) const;

    /** The clipboard's text or, for a picture (a screenshot), the QR codes in it, one per line. */
    Q_INVOKABLE QString clipboardText() const;
    /** The QR codes in an image file the user picked, one per line; empty (and a message) if there's none. */
    Q_INVOKABLE QString qrFromFile(const QUrl &file);
    Q_INVOKABLE void copyText(const QString &text);
    Q_INVOKABLE void openUrl(const QString &url);
    /** The last part of a log: "app", "core", "access", "service", "console". */
    Q_INVOKABLE QString readLog(const QString &which) const;
    Q_INVOKABLE void clearLogs();
    /** Logs and a summary in a zip in Downloads, shown in Explorer. */
    Q_INVOKABLE void createReport();
    /**
     * Running programs for the per-app list, as Happ's picker shows them: {name, path, app} where
     * path uses forward slashes (as Xray's process rules match it) and app means it has a window.
     */
    Q_INVOKABLE QVariantList runningProcesses() const;
    /** The file name of a local file URL (from a file dialog). */
    Q_INVOKABLE QString fileName(const QUrl &url) const;
    /** The full path of a local file URL, with forward slashes (Xray's process rules match those). */
    Q_INVOKABLE QString filePath(const QUrl &url) const;
    /** Asks the window to show itself (a second launch, a tray click). */
    Q_INVOKABLE void requestShow() { emit showRequested(); }
    Q_INVOKABLE void quit();
    /** Starts the app again once this one has quit (a setting that applies on start); a connection comes back. */
    Q_INVOKABLE void restart();
    /** The argument restart() starts the app with, before the old process id. */
    static inline const QString RestartArg = QStringLiteral("--restart-after");
    /** Dark or light native title bar (DWMWA_USE_IMMERSIVE_DARK_MODE) to match the app theme. */
    Q_INVOKABLE void setDarkTitleBar(QWindow *window, bool dark);
    /** Whether Windows apps use the dark theme (for the "system" theme). */
    Q_INVOKABLE bool systemDark() const;
    /** The Windows accent colour (#RRGGBB), empty if it can't be read. */
    Q_INVOKABLE QString systemAccent() const;
    /** Saves a picture of the window (LIMCORE_GRAB checks). */
    Q_INVOKABLE void grabWindow(QWindow *window, const QString &path);
    bool gameMode() const;
    bool steamDeck() const;
    /** Game Mode: Steam's on-screen keyboard for a text field that took the focus. */
    Q_INVOKABLE void showKeyboard();

signals:
    void pingsChanged();
    void refreshingChanged();
    void messageChanged();
    void interceptorChanged();
    /** A bypass was found on opening the app or connecting: the window asks to unload it, as Happ does. */
    void interceptorFound();
    void clockSkewChanged();
    /** Ctrl+wheel over the window: +1 bigger, -1 smaller (the window steps the interface scale). */
    void zoomRequested(int direction);
    /** The clock turned out wrong (once per run, unless the user turned the warning off): the window says so, as Happ does. */
    void clockSkewFound();
    void selectionChanged();
    void deviceChanged();
    void serviceBusyChanged();
    void trafficSummaryChanged();
    void routingChanged();
    void geoChanged();
    void launchAtLoginChanged();
    void autoCredentialsChanged();
    void hasDataChanged();
    void profileSaved(const QString &profileId, const QString &error);
    void showRequested();
    void editRequested(const QString &profileId);
    void subscriptionRequested(const QString &id, const QString &what);
    void quitRequested();
    void crashPendingChanged();
    void logsSent(const QString &code, const QString &error);

private:
    /** Shows [path] in the file manager (Linux). */
    void revealFile(const QString &path) const;
    void updateOnStart();
    /** "Connect on open": the server Settings → Subscriptions → "Connect to" picks, then connect. */
    void autoConnect();
    void backgroundUpdates();
    void refreshQuietly(const QString &subscriptionId, bool background);
    QString reportSummary() const;
    /** What "Send to the developer" and error reports carry, without this PC's HWID. */
    QString withoutHwid(QString text) const;
    QString telemetryMode() const;
    void pingTelemetry();

    bool m_autostarted;
    bool m_testMode = false;
    bool m_headless = false;
    QString m_testClipboard;
    QSet<QString> m_geoDownloads;
    std::unique_ptr<Settings> m_settings;
    std::unique_ptr<TrafficStats> m_traffic;
    std::unique_ptr<ProfileRepository> m_repository;
    std::unique_ptr<ConnectionOptions> m_options;
    std::unique_ptr<CoreClient> m_core;
    std::unique_ptr<ServiceManager> m_service;
    std::unique_ptr<ConnectionManager> m_connection;
    std::unique_ptr<Pinger> m_pinger;
    std::unique_ptr<Updater> m_updater;
    std::unique_ptr<Promo> m_promo;
    std::unique_ptr<ServerListModel> m_servers;
    std::unique_ptr<Telemetry> m_telemetry;
    /** The previous run's crash report (CrashGuard), until sent or declined. */
    QString m_pendingCrash;
    QTimer m_telemetryTimer;
    DeviceIdentity m_realDevice;

    QVariantMap m_pings;
    int m_pingRevision = 0;
    QString m_message;
    QTimer m_messageTimer;
    /** The connection was up at the last status change (the interceptor check runs once per connection). */
    bool m_wasConnected = false;
    QString m_interceptor;
    QStringList m_interceptorPrograms;
    void checkInterceptors();
    void setInterceptor(const QString &name, const QStringList &programs = {});
    int m_clockSkewMinutes = 0;
    bool m_clockWarned = false;
    void onServerClock(qint64 skewSeconds);
    QTimer m_updateTimer;
    QTimer m_promoTimer;
    QTimer m_pingSortTimer;
};

}  // namespace limcore
