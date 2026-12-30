#pragma once

#include "app/ServerListModel.h"
#include "core/AppLog.h"
#include "core/ConflictNotice.h"
#include "core/ConnectionManager.h"
#include "core/CoreClient.h"
#include "data/SubscriptionChoices.h"
#include "core/CpuWatch.h"
#include "core/Pinger.h"
#include "core/ServiceManager.h"
#include "core/SleepWatch.h"
#include "core/Promo.h"
#include "core/RoutingManager.h"
#include "core/Telemetry.h"
#include "core/Updater.h"
#include "data/ConnectionOptions.h"
#include "data/ProfileRepository.h"
#include "data/Settings.h"
#include "data/TrafficStats.h"

#include <QObject>
#include <QSet>
#include <QTimer>
#include <QElapsedTimer>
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
    /** C11: «Сборка от 03.12.2026» in About, the date of the code (app/BuildInfo). */
    Q_PROPERTY(QString buildDate READ buildDate CONSTANT)
    Q_PROPERTY(bool isAdmin READ isAdmin CONSTANT)
    /** Routing changed while connected: it applies on the next connection (C3, ReconnectHint). */
    Q_PROPERTY(bool pendingReconnect READ pendingReconnect NOTIFY pendingReconnectChanged)
    Q_PROPERTY(bool isPackaged READ isPackaged CONSTANT)
    /** Linux: Steam's Game Mode (full screen, no tray, Steam's keyboard) and a Steam Deck. */
    Q_PROPERTY(bool gameMode READ gameMode CONSTANT)
    Q_PROPERTY(bool steamDeck READ steamDeck CONSTANT)
    /** Delay per profile id: absent = not measured, -2 = measuring, -1 = failed, else ms. */
    Q_PROPERTY(QVariantMap pings READ pings NOTIFY pingsChanged)
    Q_PROPERTY(bool anyPinging READ anyPinging NOTIFY pingsChanged)
    /** Bumps once per batch; rows read theirs with pingOf (App.pings copies the whole map). */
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
    /** Bumps with every change of the routing profiles, their owners and geo files (pages re-read theirs). */
    Q_PROPERTY(int routingRevision READ routingRevision NOTIFY routingChanged)
    /** Bumps whenever servers or subscriptions change (bindings that read them through methods). */
    Q_PROPERTY(int dataRevision READ dataRevision NOTIFY dataRevisionChanged)
    /** The routing profile the selected server connects with, empty if none. */
    Q_PROPERTY(QString activeRoutingName READ activeRoutingName NOTIFY routingChanged)
    Q_PROPERTY(bool launchAtLogin READ launchAtLogin WRITE setLaunchAtLogin NOTIFY launchAtLoginChanged)
    Q_PROPERTY(QStringList autoCredentials READ autoCredentials NOTIFY autoCredentialsChanged)
    Q_PROPERTY(QStringList autoHttpCredentials READ autoHttpCredentials NOTIFY autoCredentialsChanged)
    Q_PROPERTY(bool hasData READ hasData NOTIFY hasDataChanged)
    /** B6: geo downloads for the banner and the manager window (RoutingManager::downloadList). */
    Q_PROPERTY(QVariantList geoDownloads READ geoDownloads NOTIFY geoChanged)
    /** Telemetry is set up in this build (Telemetry::Endpoint): its settings and "Send to the developer" show. */
    Q_PROPERTY(bool telemetryEnabled READ telemetryEnabled CONSTANT)
    /** The last run crashed and error reports are set to "Ask": the window offers to send this. */
    Q_PROPERTY(bool crashPending READ crashPending NOTIFY crashPendingChanged)
    Q_PROPERTY(bool cpuReportPending READ cpuReportPending NOTIFY cpuReportPendingChanged)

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
    QString buildDate() const;
    bool isAdmin() const;
    bool isPackaged() const;
    QVariantMap pings() const { return m_pings; }
    bool anyPinging() const { return !m_pendingByGroup.isEmpty(); }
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
    int routingRevision() const { return m_routingRevision; }
    int dataRevision() const { return m_dataRevision; }
    QString activeRoutingName() const;
    RoutingManager *routing() const { return m_routing.get(); }
    bool launchAtLogin() const;
    void setLaunchAtLogin(bool enabled);
    QStringList autoCredentials();
    QStringList autoHttpCredentials();
    bool hasData() const;
    bool telemetryEnabled() const { return m_testMode || m_telemetry->enabled(); }
    bool crashPending() const { return !m_pendingCrash.isEmpty(); }
    /** Sends the last run's crash report; [always] also sets error reports to "Send automatically". */
    Q_INVOKABLE void sendCrashReport(bool always);
    Q_INVOKABLE void declineCrashReport();
    /** A high CPU report, the core's or the app's own (error reports set to "Ask"): send it, or always send such reports. */
    bool cpuReportPending() const { return !m_pendingCpuReport.isEmpty(); }
    Q_INVOKABLE void sendCpuReport(bool always);
    Q_INVOKABLE void declineCpuReport();
    /**
     * Sends the logs (scrubbed) to the developer; logsSent answers with the code for support.
     * [extra] is the Decky log. False means another report is in progress:
     * do not consume its progress, completion signal or cancellation.
     */
    Q_INVOKABLE bool sendLogs(const QString &note, const QString &extra = QString());
    Q_INVOKABLE void cancelSendLogs();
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
     * Game Mode. Always TUN (nothing else reaches games), no connect on open.
     */
    void setHeadless(bool on);
    bool headless() const { return m_headless; }

    /** Called once the window is up: service, core, updates on start, autoconnect. */
    void start();
    /** Before the process exits. */
    void shutdown();
    void watchFrames(QWindow *window);

    Q_INVOKABLE void showMessage(const QString &text, int ms = 3500);
    QString interceptor() const { return m_interceptor; }
    QStringList interceptorPrograms() const { return m_interceptorPrograms; }
    int clockSkewMinutes() const { return m_clockSkewMinutes; }
    /** Stops the bypass (its service or process; through the LimCore service, which has the rights). */
    Q_INVOKABLE void stopInterceptors();
    Q_INVOKABLE void consumeMessage();

    /** Pasted text: a subscription URL, share links, Xray JSON or an app link. */
    Q_INVOKABLE void importText(const QString &text);
    /** limcore://, happ:// and incy:// links (from the clipboard or a second launch). */
    Q_INVOKABLE bool handleDeepLink(const QString &text);
    /** Unwrap a provider link or base64 subscription URL for the subscription editor. */
    Q_INVOKABLE QString subscriptionLinkOf(const QString &text) const { return decodedSubscriptionLink(text.trimmed()).trimmed(); }
    Q_INVOKABLE void addSubscription(const QString &url, const QString &name, bool hideSettings, bool allowInsecure);
    /** B4: the user agreed: everything is wiped (as «Сбросить всё»), then the subscription is added. */
    Q_INVOKABLE void resetAndAddSubscription(const QString &url, const QString &name, bool hideSettings, bool allowInsecure);
    Q_INVOKABLE void refresh(const QString &subscriptionId);
    Q_INVOKABLE void refreshAll();
    Q_INVOKABLE void deleteSubscription(const QString &id);
    Q_INVOKABLE void deleteProfile(const QString &id);
    /** Every server added by hand (links, JSON, manual entry): the «Мои серверы» group's Delete. */
    Q_INVOKABLE void deleteManualServers();
    Q_INVOKABLE void togglePin(const QString &subscriptionId);
    Q_INVOKABLE QString subscriptionUrl(const QString &subscriptionId) const;
    Q_INVOKABLE void select(const QString &profileId);
    /** Selects and connects (the server's own entry in its context menu). */
    Q_INVOKABLE void connectTo(const QString &profileId);
    /** Pings the servers and connects the fastest one but [excludeId] (the server-dead window, A4). */
    Q_INVOKABLE void connectFastestExcept(const QString &excludeId);
    QVariantList geoDownloads() const;
    /** B6: download a profile's geo files again, forget a failed card, open the profile's page. */
    Q_INVOKABLE void retryGeo(const QString &profileId);
    Q_INVOKABLE void dismissGeo(const QString &profileId);
    Q_INVOKABLE void openRoutingProfile(const QString &profileId);
    /** B3: why the core won't run this server unencrypted; empty if it's fine. */
    Q_INVOKABLE QString plaintextReason(const QString &profileId) const;

    Q_INVOKABLE void pingProfiles(const QStringList &ids);
    Q_INVOKABLE void pingGroup(const QString &groupId);
    Q_INVOKABLE void pingAll();
    Q_INVOKABLE void cancelPings(const QString &groupId = QString());
    Q_INVOKABLE bool groupPinging(const QString &groupId) const;

    /** The server's share link, or its config as JSON. */
    Q_INVOKABLE QString shareText(const QString &profileId) const;
    /** C1: the manual entry's choices (protocols, flows, methods, networks…) for its dropdowns. */
    Q_INVOKABLE QVariantMap manualOptions() const;
    /** C1: a server typed in field by field; checked by the core, added, then manualServerAdded. */
    Q_INVOKABLE void addManualServer(const QVariantMap &fields);
    /** B8: a QR code of [text] as a PNG data URL for an Image; empty if the text is too long for one. */
    Q_INVOKABLE QString qrImage(const QString &text) const;
    Q_INVOKABLE QString editableJson(const QString &profileId) const;
    Q_INVOKABLE QString profileName(const QString &profileId) const;
    /**
     * Whether a server's delay shows as a dot: Settings → Ping → result, or with "As the provider
     * sets" its subscription's ping-result (hand-added servers: time).
     */
    Q_INVOKABLE bool pingAsIcon(const QString &profileId) const;
    /** Whether a server's delay color says only that it answered (Settings → Ping → color, or ping-color). */
    Q_INVOKABLE bool pingByAvailability(const QString &profileId) const;
    /** Servers as {id, name, flag}: all in storage order, or one group in its selected sort order. */
    Q_INVOKABLE QVariantList serverEntries(const QString &groupId = QString()) const;
    /** The tray's first level: subscriptions (pinned first) and "My servers", as {id, title, count}. */
    Q_INVOKABLE QVariantList serverGroups() const;
    /** Saves an edited server once Xray accepts its config; profileSaved(error) answers. */
    /** Opens the server editor (Happ's "Редактирование конфигурации сервера"). */
    Q_INVOKABLE void editProfile(const QString &profileId) { emit editRequested(profileId); }
    /** Opens a subscription's window ("edit", "settings") or its routing page ("routing"; "manual" = the server list). */
    Q_INVOKABLE void openSubscription(const QString &id, const QString &what) { emit subscriptionRequested(id, what); }
    Q_INVOKABLE void saveProfileJson(const QString &profileId, const QString &name, const QString &json);

    Q_INVOKABLE QVariantMap capturePreset(const QString &name) const;
    Q_INVOKABLE bool applyPreset(const QVariantMap &preset, bool validateOnly = false);
    Q_INVOKABLE void setTunnelMode(bool tun, bool systemProxy);
    Q_INVOKABLE void installService(bool connectAfter = false);
    /** A3.4 «Сбросить службу»: disconnect, restart the service with administrator rights, say how it went. */
    Q_INVOKABLE void resetService();
    Q_INVOKABLE void uninstallService();

    /** A subscription's own options for its edit, settings and routing pages (empty if gone). */
    Q_INVOKABLE QVariantMap subscriptionInfo(const QString &id) const;
    /** One of those options: autoUpdate, autoUpdateHours, updateOnOpen, pingOnOpen, sort ("" = as in
     *  Settings), timeout (0 = as in Settings), sendHwid. */
    Q_INVOKABLE void setSubscriptionOption(const QString &id, const QString &key, const QVariant &value);
    /** A subscription's own device data (advanced settings); empty values send the app-wide ones. */
    Q_INVOKABLE void setSubscriptionDevice(const QString &id, const QString &hwid, const QString &os, const QString &osVersion, const QString &model);
    /** The edit dialog: title, URL (kept when hidden) and the download options. */
    Q_INVOKABLE void editSubscription(const QString &id, const QString &title, const QString &url, bool hideSettings, bool encrypted,
                                      bool allowInsecure, bool hwidInCookie);

    // ---- Routing profiles (docs/happ-spec/routing.md); an owner is "0" (the server list) or a subscription id ----
    /** Owners with profiles, as the library lists them: {ownerId, ownerName, json, profiles: [{name, selected, downloading, error, notAvailable}]}. */
    Q_INVOKABLE QVariantList routingLibrary() const;
    /** The owner picker's choices: {id, name}, the server list first, no JSON subscriptions. */
    Q_INVOKABLE QVariantList routingOwnerChoices() const;
    /** One owner: {id, name, json, serverList, enabled, selected, ignoreProfile, providerDisabled, profiles}. */
    Q_INVOKABLE QVariantMap routingOwner(const QString &ownerId) const;
    /** A profile's fields, geo state (times, sizes, downloading, progress, error) and whether it's restricted; empty if gone. */
    Q_INVOKABLE QVariantMap routingProfileInfo(const QString &ownerId, const QString &name) const;
    /** Saves one field at once; returns an error to show ("" = saved). */
    Q_INVOKABLE QString setRoutingField(const QString &ownerId, const QString &name, const QString &key, const QVariant &value);
    /** An outbound's ("proxy", "direct", "block") rules for the list editor, and saving them. */
    Q_INVOKABLE QString routingRules(const QString &ownerId, const QString &name, const QString &outbound) const;
    Q_INVOKABLE void saveRoutingRules(const QString &ownerId, const QString &name, const QString &outbound, const QString &text);
    /** The outbound's rules in the profile's default snapshot; empty if it has none. */
    Q_INVOKABLE bool hasRoutingDefaults(const QString &ownerId, const QString &name) const;
    Q_INVOKABLE QString routingDefaultRules(const QString &ownerId, const QString &name, const QString &outbound) const;
    Q_INVOKABLE QString addLocalNetworks(const QString &text) const;
    /** One asynchronous read per tag page. The request id excludes results from a previous page. */
    Q_INVOKABLE uint requestRoutingTags(const QString &ownerId, const QString &name, const QString &kind);
    Q_INVOKABLE void toggleRoutingTag(const QString &ownerId, const QString &name, const QString &outbound, const QString &tag);
    /** The name dialog: a new default profile; returns the error ("" = created, its editor opens). */
    Q_INVOKABLE QString createRoutingProfile(const QString &ownerId, const QString &name);
    Q_INVOKABLE void deleteRoutingProfile(const QString &ownerId, const QString &name);
    Q_INVOKABLE void refreshRoutingGeo(const QString &ownerId, const QString &name);
    Q_INVOKABLE void selectRoutingProfile(const QString &ownerId, const QString &name);
    /** False when it can't be switched (no profiles: the page says so; JSON subscriptions). */
    Q_INVOKABLE bool setRoutingEnabled(const QString &ownerId, bool enabled);
    Q_INVOKABLE void setRoutingIgnore(const QString &ownerId, bool ignore);
    /** happ://routing/add/… of a profile, or its JSON. */
    Q_INVOKABLE QString exportRoutingProfile(const QString &ownerId, const QString &name, bool asLink = true) const;
    /** Copies the owner's selected profile's link, or says there's none. */
    Q_INVOKABLE void exportSelectedRouting(const QString &ownerId);
    /**
     * Imports a routing link or payload (clipboard, QR, a link). Without [ownerId] the owner picker
     * asks where to put it (routingAsked "owner"), a taken name asks to replace it ("replace");
     * then the profile's editor opens (routingOpened).
     */
    Q_INVOKABLE void importRouting(const QString &text, const QString &ownerId = QString());
    /** An image with a QR code (Settings → Routing rules → QR code), imported as the clipboard is. */
    Q_INVOKABLE void importRoutingQr(const QUrl &file);
    /** The owner picker's answer for the import waiting for it. */
    Q_INVOKABLE void chooseRoutingOwner(const QString &ownerId);
    /** The replace question's answer for the import or copy waiting for it. */
    Q_INVOKABLE void confirmRoutingReplace(bool replace);
    /** Profiles of other owners that can be copied into [ownerId]: {ownerId, name, label}. */
    Q_INVOKABLE QVariantList routingCopySources(const QString &ownerId) const;
    Q_INVOKABLE void copyRouting(const QString &fromOwner, const QString &fromName, const QString &toOwner);
    /** Pages ask the window's routing dialogs: "owner" {purpose}, "name" {ownerId}, "copy" {ownerId}. */
    Q_INVOKABLE void askRouting(const QString &kind, const QVariantMap &args = {}) { emit routingAsked(kind, args); }
    /** The geo error dialog: re-download the profile's files, or connect without the profile. */
    Q_INVOKABLE void updateFailedGeo();
    Q_INVOKABLE void connectWithoutRouting();
    /** The owner and profile name the geo error dialog is about. */
    Q_INVOKABLE QVariantMap failedGeoProfile() const { return m_failedGeo; }
    Q_INVOKABLE QStringList routeOrders() const { return RoutingProfile::RouteOrders; }
    Q_INVOKABLE QStringList domainStrategies() const { return RoutingProfile::DomainStrategies; }
    Q_INVOKABLE bool isTestMode() const { return m_testMode; }
    /** Whether the text is an IPv4 network (10.0.0.0/8) or address. */
    Q_INVOKABLE bool validCidr(const QString &text) const;
    /** This PC's IPv4 addresses on its networks, for "Current IP" when LAN connections are allowed. */
    Q_INVOKABLE QStringList localAddresses() const;

    Q_INVOKABLE void resetUserData();
    Q_INVOKABLE void resetSettings();
    /** Reconnects now so pending changes apply. */
    Q_INVOKABLE void reconnectNow();
    /** The default sing-box configuration as a start for a custom one: tunTemplateReady (C4). */
    Q_INVOKABLE void requestTunTemplate();
    /** Why [text] can't be the custom TUN configuration, empty when it can. */
    Q_INVOKABLE QString tunCustomProblem(const QString &text) const;
    /** C12: ConnectionOptions::perAppLimit for the settings' values (passed in, so QML rebinds). */
    Q_INVOKABLE QString perAppLimit(const QString &tunnelMode, const QString &tunProvider, const QString &tunCustom) const
    {
        return ConnectionOptions::perAppLimit(tunnelMode, tunProvider, tunCustom);
    }
    bool pendingReconnect() const { return m_pendingReconnect; }
    Q_INVOKABLE void resetTunnel();
    Q_INVOKABLE void resetTraffic();
    Q_INVOKABLE void setDevice(const QString &hwid, const QString &os, const QString &osVersion, const QString &model);
    Q_INVOKABLE QString randomHwid() const;
    Q_INVOKABLE int invalidDevicePosition(const QString &value) const;
    Q_INVOKABLE QString normalizedDeviceValue(const QString &value) const;

    /** The clipboard's text or, for a picture (a screenshot), the QR codes in it, one per line. */
    Q_INVOKABLE QString clipboardText() const;
    /** A configuration file's text (.conf, .json, .txt), or the QR codes in the picture. */
    Q_INVOKABLE QString importFile(const QUrl &file);
    /** The QR codes in an image file the user picked, one per line; empty (and a message) if there's none. */
    Q_INVOKABLE QString qrFromFile(const QUrl &file);
    Q_INVOKABLE void copyText(const QString &text);
    Q_INVOKABLE void openUrl(const QString &url);
    Q_INVOKABLE void openDefaultApps();
    /** About → Check for updates; a newer version then installs as the automatic check would. */
    Q_INVOKABLE void checkUpdates();
    /** The last part of a log: "app", "core", "access", "service", "console". */
    Q_INVOKABLE QString readLog(const QString &which) const;
    Q_INVOKABLE void clearLogs();
    /** Logs and a summary in a zip in Downloads, shown in Explorer. */
    Q_INVOKABLE void createReport();
    /**
     * Running programs for the per-app list, as Happ's picker shows them: {name, path, app} where
     * path uses forward slashes (as Xray's process rules match it) and app means it has a window.
     */
    QVariantList runningProcesses() const;
    Q_INVOKABLE void requestRunningProcesses();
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
    void routingTagsReady(uint request, const QStringList &tags, const QString &error);
    void runningProcessesReady(const QVariantList &processes);
    void pendingReconnectChanged();
    /** C9: a system notification (the tray shows it), e.g. a subscription updated in the background. */
    void notificationRequested(const QString &title, const QString &text);
    void tunTemplateReady(const QString &config, const QString &error);
    /** C1: the manual server was added ([error] empty) or why not. */
    void manualServerAdded(const QString &error);
    /** B8: the server menu's «Поделиться QR-кодом» (the window lives in Main.qml). */
    void shareQrRequested(const QString &profileId, const QString &name);
    /** B2: pasted [text] gave nothing; [reason] says why (the window shows it and offers the text itself). */
    void importFailed(const QString &reason, const QString &text);
    /** B4: the subscription link asks to reset the app first; [url] is the link without that mark. */
    void subscriptionResetRequested(const QString &url, const QString &name, bool hideSettings, bool allowInsecure);
    void pingsChanged();
    void refreshingChanged();
    void subscriptionUpdated(const QString &id);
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
    void dataRevisionChanged();
    void geoChanged();
    /** The window's routing dialogs: "owner" {purpose}, "name" {ownerId}, "replace", "copy" {ownerId}, "geoError" {text}. */
    void routingAsked(const QString &kind, const QVariantMap &args);
    /** A profile was created or imported by the user: its editor opens. */
    void routingOpened(const QString &ownerId, const QString &name);
    void launchAtLoginChanged();
    void autoCredentialsChanged();
    void hasDataChanged();
    void profileSaved(const QString &profileId, const QString &error);
    void showRequested();
    void showServersRequested();
    void editRequested(const QString &profileId);
    void subscriptionRequested(const QString &id, const QString &what);
    void quitRequested();
    void crashPendingChanged();
    void cpuReportPendingChanged();
    void logsProgress(int sent, int total);
    void logsSent(const QString &code, const QString &error);

private:
    /** Shows [path] in the file manager (Linux). */
    void revealFile(const QString &path) const;
    void updateOnStart();
    /** "Connect on open": the server Settings → Subscriptions → "Connect to" picks, then connect. */
    void autoConnect();
    /** Connects the server with the lowest delay among [ids]. */
    void connectFastest(const QStringList &ids, bool onOpen = false);
    void finishFastest();
    void cancelStartupChoice();
    void prunePings();
    void discardPings(const QSet<QString> &ids, const QStringList &replacements = {});
    void pingSweep(const QString &groupId, bool onOpen = false);
    void finishPing(const QString &group);
    void backgroundUpdates();
    /** After a wake: subscription updates that fell due in sleep run once the network is back (A1.3). */
    void updatesAfterWake();
    void refreshQuietly(const QString &subscriptionId, bool background);
    QString reportSummary(bool includeNames = true) const;
    QSet<QString> deviceIds() const;
    /** What "Send to the developer" and error reports carry, without this PC's HWID. */
    QString withoutHwid(QString text) const;
    QString telemetryMode() const;
    void pingTelemetry();
    /** A high CPU report goes out, waits for the dialog or is dropped, as error reports are set. */
    void offerCpuReport(const QString &report);
    /** The app's own high CPU report: what it was showing and doing (CpuWatch). */
    QString appCpuReport(double cores) const;

    bool m_autostarted;
    static QVariantList readRunningProcesses();
    uint m_tagRequest = 0;
    bool m_readingProcesses = false;
    bool m_testMode = false;
    bool m_pendingReconnect = false;
    void setPendingReconnect(bool pending);
    bool m_headless = false;
    QString m_testClipboard;
    std::unique_ptr<Settings> m_settings;
    std::unique_ptr<TrafficStats> m_traffic;
    std::unique_ptr<ProfileRepository> m_repository;
    std::unique_ptr<ConnectionOptions> m_options;
    std::unique_ptr<CoreClient> m_core;
    std::unique_ptr<ServiceManager> m_service;
    std::unique_ptr<ConnectionManager> m_connection;
    std::unique_ptr<RoutingManager> m_routing;
    std::unique_ptr<Pinger> m_pinger;
    std::unique_ptr<Updater> m_updater;
    std::unique_ptr<Promo> m_promo;
    std::unique_ptr<ServerListModel> m_servers;
    std::unique_ptr<Telemetry> m_telemetry;
    Telemetry::Task m_logTask;
    /** The previous run's crash report (CrashGuard), until sent or declined. */
    QString m_pendingCrash;
    QString m_pendingCpuReport;
    CpuWatch m_cpuWatch;
    int m_cpuResets = 0;
    int m_cpuRefreshChanges = 0;
    SleepWatch m_sleepWatch;
    /** Bumped by each wake: an older wake's wait for the network gives up. */
    quint64 m_wakeUpdates = 0;
    qint64 m_startedMs = 0;
    QTimer m_telemetryTimer;
    DeviceIdentity m_realDevice;

    QVariantMap m_pings;
    int m_pingRevision = 0;
    int m_routingRevision = 0;
    int m_dataRevision = 0;
    /** The routing import or copy waiting for the owner picker or the replace question. */
    std::optional<RoutingImport> m_pendingImport;
    QString m_pendingOwner;
    QVariantMap m_pendingCopy;
    QVariantMap m_failedGeo;
    void finishRoutingImport(const QString &ownerId, bool replace);
    void routingOutcome(const RoutingManager::Outcome &out, int skippedRules);
    QString m_message;
    QTimer m_messageTimer;
    ConflictNotice m_conflictNotice;
    QString m_interceptor;
    QStringList m_interceptorPrograms;
    void checkInterceptors(ConflictNotice::Reason reason);
    void setInterceptor(const QString &name, const QStringList &programs = {});
    int m_clockSkewMinutes = 0;
    bool m_clockWarned = false;
    void onServerClock(qint64 skewSeconds);
    QTimer m_updateTimer;
    QTimer m_promoTimer;
    QTimer m_pingSortTimer;
    QTimer m_pingNotifyTimer;
    QHash<QString, int> m_pendingByGroup;
    QSet<QString> m_pingSweeps;
    struct PendingPing { QString group; quint64 token = 0; };
    QHash<QString, PendingPing> m_runningPings;
    QList<Profile> m_pingSnapshot;
    quint64 m_pingToken = 0;
    bool m_startupChoiceAllowed = true;
    QStringList m_fastestIds;
    void watchPresetNetworks();
    void checkFailover();
    bool failoverEnabled(const Profile &profile) const;
    void findReplacement(const Profile &profile, int generation);
    QElapsedTimer m_failoverClock;
    QTimer m_failoverTimer;
    QList<QPair<qint64, QString>> m_switchHistory;
    int m_failoverGeneration = 0;
    int m_failedChecks = 0;
    bool m_checkingServer = false;
    bool m_uploadSeen = false;
    bool m_noReplacement = false;
};

}  // namespace limcore
