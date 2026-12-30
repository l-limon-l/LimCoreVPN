#include <QMetaEnum>
#include "app/AppController.h"

#include "app/BuildInfo.h"
#include "data/ImportFiles.h"
#include "data/SubscriptionChoices.h"
#include "core/CoreErrors.h"
#include "core/QrWriter.h"
#include "xray/ManualServer.h"

#include <QJsonDocument>
#include <QJsonParseError>
#include <QNetworkInformation>
#include <QFutureWatcher>
#include <QtConcurrent/QtConcurrentRun>
#include "app/PresetWifi.h"

#include "core/AppPaths.h"
#include "core/CrashGuard.h"
#include "core/GeoData.h"
#include "core/LogArchive.h"
#include "core/Lang.h"
#include "core/QrReader.h"
#include "data/DeepLink.h"
#include "parser/ShareLinkParser.h"
#include "parser/ShareUrl.h"
#include "system/WindowsSystem.h"
#include "vpn/Ipv4Routes.h"
#include "xray/XrayConfigBuilder.h"

#include <QClipboard>
#include <QColor>
#include <QDateTime>
#include <QDesktopServices>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QGuiApplication>
#include <QJsonArray>
#include <QJsonObject>
#include <QLocale>
#include <QMimeData>
#include <QNetworkInterface>
#include <QRandomGenerator>
#include <QProcess>
#include <QQuickWindow>
#include <QStandardPaths>
#include <QRegularExpression>
#include <QScreen>
#include <QSysInfo>
#include <QThread>
#include <QWindow>
#include <iterator>
#include <QSet>
#include <QUrl>
#include <QUuid>

#ifdef Q_OS_WIN
#include <windows.h>
#include <dwmapi.h>
#include <tlhelp32.h>
#endif

namespace limcore {

namespace {

/** The last [maxBytes] of a text file. */
QString tail(const QString &path, qint64 maxBytes)
{
    QFile f(path);
    if (!f.open(QIODevice::ReadOnly)) return {};
    const qint64 start = qMax<qint64>(0, f.size() - maxBytes);
    f.seek(start);
    QString text = QString::fromUtf8(f.readAll());
    if (start > 0) text = text.section(QLatin1Char('\n'), 1);
    return text;
}

}  // namespace

AppController::AppController(bool autostarted, QObject *parent) : QObject(parent), m_autostarted(autostarted)
{
    const QString data = AppPaths::dataDir();
    AppLog::instance().setFile(AppPaths::logsDir() + QStringLiteral("/app.log"));
    m_settings = std::make_unique<Settings>(data + QStringLiteral("/settings.json"));
    Lang::setRussian(Lang::russianFor(m_settings->text(QStringLiteral("language"))));
    m_traffic = std::make_unique<TrafficStats>(data + QStringLiteral("/traffic.json"));
    if (!qEnvironmentVariableIsEmpty("LIMCORE_SELFTEST"))
        m_realDevice = {QStringLiteral("0000000000000000"), QStringLiteral("Test OS"), QStringLiteral("1"), QStringLiteral("Test PC")};
    else
        m_realDevice = {ProfileRepository::hwidOf(WindowsSystem::machineId()), WindowsSystem::osName(), WindowsSystem::osVersion(), WindowsSystem::model()};
    m_repository = std::make_unique<ProfileRepository>(data + QStringLiteral("/profiles.json"), m_realDevice);
    m_options = std::make_unique<ConnectionOptions>(*m_settings, *m_repository);
    m_core = std::make_unique<CoreClient>();
    m_service = std::make_unique<ServiceManager>(m_core.get());
    m_connection = std::make_unique<ConnectionManager>(*m_settings, *m_repository, *m_options, *m_traffic, *m_core);
    m_routing = std::make_unique<RoutingManager>(data + QStringLiteral("/routing.json"), *m_settings, *m_repository, *m_core);
    m_routing->load();
    m_options->setRouting(&m_routing->store());
    m_pinger = std::make_unique<Pinger>(*m_settings, *m_options, *m_core);
    m_failoverClock.start();
    connect(&m_failoverTimer, &QTimer::timeout, this, &AppController::checkFailover);
    connect(m_connection.get(), &ConnectionManager::trafficChanged, this, [this] {
        if (m_connection->traffic().value(QStringLiteral("proxyUp")).toLongLong() > 0) m_uploadSeen = true;
    });
    connect(m_connection.get(), &ConnectionManager::statusChanged, this, [this] {
        ++m_failoverGeneration;
        m_failedChecks = 0;
        m_checkingServer = m_uploadSeen = m_noReplacement = false;
        if (m_connection->state() == ConnectionManager::State::Connected) m_failoverTimer.start(15000);
        else m_failoverTimer.stop();
    });
    m_updater = std::make_unique<Updater>();
    m_updater->setBeta(m_settings->text(QStringLiteral("update_channel")) == QLatin1String("BETA"));
    // Where the site is blocked, updates come through the servers (the selected one first).
    m_updater->setRelay(m_core.get(), [this] {
        const StoredData &data = m_repository->data();
        QList<const Profile *> order;
        if (const Profile *selected = m_repository->selectedProfile()) order << selected;
        for (const Profile &p : data.profiles)
            if (order.size() < 4 && !order.contains(&p)) order << &p;
        QStringList configs;
        for (const Profile *p : order)
            configs << XrayConfigBuilder::applyTweaks(XrayConfigBuilder::buildForDelayTest(*p), m_options->configTweaks(nullptr, true));
        return configs;
    });
    m_promo =std::make_unique<Promo>(data + QStringLiteral("/promo"));
    // Reconcile the measurements before the list sorts the refreshed rows.
    connect(m_repository.get(), &ProfileRepository::dataChanged, this, &AppController::prunePings);
    m_servers = std::make_unique<ServerListModel>(*m_repository, *m_settings);
    m_pendingCrash = CrashGuard::install(data, version());
    m_telemetry = std::make_unique<Telemetry>(*m_settings, data + QStringLiteral("/telemetry-queue.json"), [this] {
#ifdef Q_OS_WIN
        const QString platform = QStringLiteral("windows");
#else
        // The Decky plugin's LimCore in a Steam Deck's Game Mode counts on its own.
        const QString platform = m_headless ? QStringLiteral("decky") : QStringLiteral("linux");
#endif
        return Telemetry::ClientInfo{platform, version(), QSysInfo::prettyProductName(), QSysInfo::currentCpuArchitecture(),
                                     Lang::russian() ? QStringLiteral("ru") : QStringLiteral("en"), m_realDevice.model};
    });

    m_repository->defaults = [this] { return m_options->subscriptionDefaults(); };
    m_repository->onProviderHeaders = [this](const Subscription &subscription, const SubscriptionMeta &meta, bool first) {
        static const QStringList logged{
            QStringLiteral("profile-title"), QStringLiteral("subscription-userinfo"), QStringLiteral("profile-update-interval"),
            QStringLiteral("support-url"), QStringLiteral("profile-web-page-url"), QStringLiteral("announce"), QStringLiteral("routing"),
            QStringLiteral("hide-settings"), QStringLiteral("ping-type"), QStringLiteral("fragmentation-enable"), QStringLiteral("mux-enable"),
            QStringLiteral("new-url"), QStringLiteral("fallback-url"),
        };
        QStringList known;
        for (const QString &key : meta.headers.keys())
            if (logged.contains(key.toLower())) known << key.toLower();
        known.sort();
        if (!known.isEmpty()) AppLog::i(subscription.title() + QStringLiteral(": provider headers ") + known.join(QStringLiteral(", ")), AppLog::Tag::Subscription);
        if (m_options->applyProviderHeaders(subscription, meta, first)) m_connection->reconnectIfActive();
    };
    // A provider's routing: the header, routing lines of the body and routing-enable.
    m_options->onProviderRouting = [this](const Subscription &subscription, const SubscriptionMeta &meta) {
        QStringList links;
        if (meta.routing && !meta.routing->trimmed().isEmpty()) links << meta.routing->trimmed();
        links += meta.routingLinks;
        m_routing->applyProvider(subscription.id, links, meta.routingEnabled);
    };
    m_options->geoDirOf = [this](const QString &profileId) { return m_routing->geoDir(profileId); };
    m_options->jsonOwner = [this](const QString &ownerId) { return m_routing->isJsonOwner(ownerId); };
    m_connection->ensureGeoFiles = [this](const QString &profileId, std::function<void(bool)> done) { m_routing->ensureFiles(profileId, std::move(done)); };
    // While connected the geo files come through the VPN, by the core's own SOCKS inbound (GitHub
    // may be reachable only that way).
    m_routing->downloadProxy = [this]() -> QString {
        if (m_connection->state() != ConnectionManager::State::Connected) return {};
        const auto account = m_options->inboundAccount(QStringLiteral("socks"), m_repository->selectedProfile());
        QUrl proxy;
        proxy.setScheme(QStringLiteral("socks5"));
        proxy.setHost(QStringLiteral("127.0.0.1"));
        proxy.setPort(m_settings->number(QStringLiteral("local_socks_port")));
        if (!account.first.isEmpty()) {
            proxy.setUserName(account.first);
            proxy.setPassword(account.second);
        }
        return proxy.toString(QUrl::FullyEncoded);
    };
    connect(m_routing.get(), &RoutingManager::changed, this, [this] {
        ++m_routingRevision;
        emit routingChanged();
        if (m_connection->state() == ConnectionManager::State::Connected) setPendingReconnect(true);
    });
    connect(m_routing.get(), &RoutingManager::geoChanged, this, [this] {
        ++m_routingRevision;
        emit routingChanged();
        emit geoChanged();
    });
    connect(m_routing.get(), &RoutingManager::message, this, [this](const QString &text) { showMessage(text); });
    connect(m_connection.get(), &ConnectionManager::geoFailed, this, [this](const QString &text) {
        const Profile *selected = m_repository->selectedProfile();
        const auto routing = m_options->routingFor(selected);
        m_failedGeo = {{QStringLiteral("ownerId"), routing ? routing->ownerId : QString()},
                       {QStringLiteral("name"), routing ? routing->entry.profile.name : QString()},
                       {QStringLiteral("text"), text}};
        emit routingAsked(QStringLiteral("geoError"), m_failedGeo);
    });
    connect(m_connection.get(), &ConnectionManager::connectedWithoutRouting, this, [this](bool ok) {
        showMessage(ok ? Lang::t(QStringLiteral("Подключено без маршрутизации (без geo файлов)"), QStringLiteral("Connected without routing (without geo files)"))
                       : Lang::t(QStringLiteral("Не удалось подключиться даже без маршрутизации"), QStringLiteral("Couldn't connect even without routing")));
    });
    m_connection->serviceOutdated = [this] {
#ifndef Q_OS_WIN
        // Updating it asks for a password, which Game Mode and the plugin's headless LimCore can't:
        // there an old service keeps working (it only adds to its requests).
        if (m_headless || WindowsSystem::gameMode()) return false;
#endif
        return m_service->state() == ServiceManager::State::NeedsUpdate;
    };
    m_connection->isAdmin = [] { return WindowsSystem::isAdmin(); };
    // A port, DNS or password being typed is applied once the field loses focus.
    m_connection->holdReconnect = [] {
        const QObject *focus = QGuiApplication::focusObject();
        return focus && (focus->inherits("QQuickTextInput") || focus->inherits("QQuickTextEdit"));
    };
    m_servers->ping = [this](const QString &id) {
        const auto it = m_pings.constFind(id);
        return it == m_pings.cend() ? qint64(-1) : it.value().toLongLong();
    };

    connect(m_repository.get(), &ProfileRepository::dataChanged, this, [this] {
        ++m_dataRevision;
        emit dataRevisionChanged();
        emit selectionChanged();
        emit hasDataChanged();
        // A deleted subscription takes its routing profiles along; the selected server decides the profile in use.
        m_routing->prune();
        ++m_routingRevision;
        emit routingChanged();
    });
    connect(m_repository.get(), &ProfileRepository::refreshingChanged, this, [this] {
        const auto refreshing = m_repository->refreshing();
        m_pingSweeps.removeIf([&](const QString &id) { return !groupPinging(id) && !refreshing.contains(id); });
        emit refreshingChanged();
    });
    connect(m_repository.get(), &ProfileRepository::serverClock, this, &AppController::onServerClock);
    connect(m_service.get(), &ServiceManager::busyChanged, this, &AppController::serviceBusyChanged);
    connect(m_traffic.get(), &TrafficStats::changed, this, &AppController::trafficSummaryChanged);
    // Like Happ, a DPI bypass (zapret, GoodbyeDPI) is pointed out on opening the app and on
    // connecting (not on every automatic reconnect, see ConflictNotice), and can be stopped: its resent packets miss the VPN's binding and loop through
    // the tunnel (on a Steam Deck zapret took the whole network down). The core finds it, see
    // interceptors.go.
    connect(m_connection.get(), &ConnectionManager::connectionRequested, this, &AppController::cancelStartupChoice);
    connect(m_connection.get(), &ConnectionManager::statusChanged, this, [this] {
        // A new connection (or none) has whatever changed before it.
        if (m_connection->state() != ConnectionManager::State::Connected) setPendingReconnect(false);
        const auto reason = m_conflictNotice.onState(m_connection->state());
        if (reason && !m_testMode) checkInterceptors(*reason);
    });
    // Updates are not optional: a new version found on start or every hour is
    // downloaded and installed right away. A connection that was up comes back after it.
    // C10: the version gate survives a restart and a failed check (it's for this version only).
    {
        const QString saved = m_settings->text(QStringLiteral("update_gate"));
        if (saved.section(QLatin1Char('@'), 1) == QLatin1String(LIMCORE_VERSION)) m_updater->restoreGate(saved.section(QLatin1Char('@'), 0, 0));
    }
    m_connection->updateGate = [this] { return m_updater->gate(); };
    connect(m_updater.get(), &Updater::changed, this, [this] {
        if (m_updater->state() == QLatin1String("available") && !m_testMode && m_updater->installsByItself()) m_updater->install();
        const QString state = m_updater->state();
        if (state == QLatin1String("available") || state == QLatin1String("upToDate")) {
            const QString gate = m_updater->gate();
            m_settings->set(QStringLiteral("update_gate"), gate.isEmpty() ? QString() : gate + QLatin1Char('@') + QStringLiteral(LIMCORE_VERSION));
            if (!gate.isEmpty() && m_connection->isUp()) m_connection->disconnectNow();
        }
    });
    connect(m_updater.get(), &Updater::quitRequested, this, [this] {
        m_settings->set(QStringLiteral("resume_after_update"), m_connection->isUp());
        quit();
    });
    connect(m_settings.get(), &Settings::changed, this,
            [this, previousPerAppMode = m_settings->text(QStringLiteral("per_app_mode"))](const QString &key) mutable {
        if (key == QLatin1String("language")) Lang::setRussian(Lang::russianFor(m_settings->text(key)));
        // Part D: the provider's app-auto-start (and a settings import) set "autostart"; the system's
        // own entry (the Run key, ~/.config/autostart) is what starts LimCore, so it follows.
        if (key == QLatin1String("autostart") && !m_testMode && m_settings->flag(key) != WindowsSystem::launchAtLogin()) {
            WindowsSystem::setLaunchAtLogin(m_settings->flag(key));
            emit launchAtLoginChanged();
        }
        if (key == QLatin1String("update_channel")) {
            m_updater->setBeta(m_settings->text(key) == QLatin1String("BETA"));
            if (!m_testMode) m_updater->check();
        }
        if (key == QLatin1String("per_app_mode")) {
            const QString mode = m_settings->text(key);
            const QString remember = mode == QLatin1String("OFF") ? previousPerAppMode : mode;
            if (remember == QLatin1String("ON") || remember == QLatin1String("BYPASS"))
                m_settings->set(QStringLiteral("per_app_last_mode"), remember);
            previousPerAppMode = mode;
        }
        if (key.startsWith(QLatin1String("device_"))) emit deviceChanged();
        if (key == QLatin1String("auto_proxy_user") || key == QLatin1String("auto_http_user")) emit autoCredentialsChanged();
        // Settings that go into the running config: a connection that's up restarts with them.
        // Routing changes apply on the next connect (the routing pages say so).
        static const QSet<QString> restartKeys{
            QStringLiteral("dns_through_vpn"),
            QStringLiteral("desktop_tunnel_mode"), QStringLiteral("desktop_bypass_local"), QStringLiteral("desktop_proxy_exceptions"),
            QStringLiteral("desktop_tun_dns"), QStringLiteral("desktop_tun_provider"), QStringLiteral("desktop_tun_stack"), QStringLiteral("local_dns"), QStringLiteral("local_dns_port"), QStringLiteral("dns_from_json"),
            QStringLiteral("sniffing"), QStringLiteral("torrent_bypass"), QStringLiteral("resolve_server"), QStringLiteral("resolve_dns_domain"), QStringLiteral("resolve_dns_ip"),
            QStringLiteral("core_log_level"), QStringLiteral("per_app_mode"), QStringLiteral("per_app_packages"), QStringLiteral("per_app_servers"), QStringLiteral("per_app_driver"), QStringLiteral("ip_mode"),
            QStringLiteral("per_app_block"), QStringLiteral("desktop_tun_custom"), QStringLiteral("kill_switch"), QStringLiteral("kill_switch_lan"),
            QStringLiteral("vpn_mtu"), QStringLiteral("vpn_dns"), QStringLiteral("excluded_routes"), QStringLiteral("local_proxy"),
            QStringLiteral("local_socks_port"), QStringLiteral("socks_auth"), QStringLiteral("local_proxy_user"), QStringLiteral("local_proxy_password"),
            QStringLiteral("local_http"), QStringLiteral("local_http_port"), QStringLiteral("http_auth"), QStringLiteral("http_user"),
            QStringLiteral("http_password"), QStringLiteral("allow_lan"),
        };
        if (restartKeys.contains(key) || key.startsWith(QLatin1String("fragment_")) || key.startsWith(QLatin1String("noise_"))
            || key.startsWith(QLatin1String("mux")))
            m_connection->reconnectIfActive();
    });

    // Telemetry: a failed connection is counted (anonymous classes) and, if allowed, reported with the logs' tail.
    connect(m_connection.get(), &ConnectionManager::connectFailed, this, [this](const QString &error, const QString &mode) {
        if (m_testMode) return;
        m_telemetry->countError(error);
        const QString log = readLog(QStringLiteral("app")).right(16 * 1024) + QStringLiteral("\n== core\n") + readLog(QStringLiteral("core")).right(32 * 1024);
        m_telemetry->reportError(QStringLiteral("[%1] %2").arg(mode, error), withoutHwid(log), Telemetry::classify(error));
    });
    // The watchdog restarted a hung core: counted in the daily ping as its own class, nothing else sent.
    connect(m_connection.get(), &ConnectionManager::coreRestarted, this, [this] {
        if (!m_testMode) m_telemetry->countError(QStringLiteral("core watchdog restart"));
    });
    // The core noticed itself busy with little traffic: its profile goes as an error report with the logs' tail.
    // The report names the program: the core, the TUN provider (sing-box) or a DPI bypass.
    connect(m_connection.get(), &ConnectionManager::coreCpuReport, this, [this](const QString &report) {
        AppLog::e(QStringLiteral("a program of the connection is using the processor heavily:\n") + report, AppLog::Tag::Core);
        offerCpuReport(report);
    });
    // The app itself busy for a minute: what it was showing goes the same way.
    m_startedMs = QDateTime::currentMSecsSinceEpoch();
    connect(&m_cpuWatch, &CpuWatch::busy, this, [this](double cores) {
        const QString report = appCpuReport(cores);
        AppLog::e(QStringLiteral("LimCore is using the processor heavily:\n") + report, AppLog::Tag::Ui);
        offerCpuReport(report);
    });
    if (!m_testMode) {
        connect(m_servers.get(), &QAbstractItemModel::modelReset, this, [this] { ++m_cpuResets; });
        connect(this, &AppController::refreshingChanged, this, [this] { ++m_cpuRefreshChanges; });
        m_cpuWatch.takeActivity = [this, revision = m_pingRevision]() mutable {
            const QString activity = QStringLiteral("modelResets=%1 pingUpdates=%2 refreshChanges=%3 end(pinging=%4 refreshing=%5 state=%6)")
                .arg(m_cpuResets).arg(m_pingRevision - revision).arg(m_cpuRefreshChanges)
                .arg(anyPinging()).arg(refreshing().size())
                .arg(QString::fromLatin1(QMetaEnum::fromType<ConnectionManager::State>().valueToKey(int(m_connection->state()))));
            revision = m_pingRevision;
            m_cpuResets = m_cpuRefreshChanges = 0;
            return activity;
        };
        m_cpuWatch.start();
    }
    // The daily ping, checked hourly: the app often runs for days.
    m_telemetryTimer.setInterval(60 * 60 * 1000);
    connect(&m_telemetryTimer, &QTimer::timeout, this, &AppController::pingTelemetry);

    m_messageTimer.setSingleShot(true);
    m_messageTimer.setInterval(3500);
    connect(&m_messageTimer, &QTimer::timeout, this, &AppController::consumeMessage);
    // Hourly check; a subscription is updated when its interval (own, global or provider's) has passed.
    m_updateTimer.setInterval(60 * 60 * 1000);
    connect(&m_updateTimer, &QTimer::timeout, this, &AppController::backgroundUpdates);
    // The promo cards every 15 minutes too, so a changed card shows without restarting LimCore.
    m_promoTimer.setInterval(15 * 60 * 1000);
    connect(&m_promoTimer, &QTimer::timeout, this, [this] { m_promo->refresh(); });
    // "Sort by delay" re-sorts once a burst of results has come in.
    m_pingNotifyTimer.setSingleShot(true);
    m_pingNotifyTimer.setInterval(100);
    connect(&m_pingNotifyTimer, &QTimer::timeout, this, [this] {
        ++m_pingRevision;
        emit pingsChanged();
    });
    m_pingSortTimer.setSingleShot(true);
    m_pingSortTimer.setInterval(180);
    connect(&m_pingSortTimer, &QTimer::timeout, m_servers.get(), &ServerListModel::updatePings);
    connect(this, &AppController::pingsChanged, this, &AppController::finishFastest);
}

AppController::~AppController() = default;

bool AppController::isAdmin() const { return WindowsSystem::isAdmin(); }
bool AppController::isPackaged() const { return WindowsSystem::isPackaged(); }

void AppController::start()
{
    AppLog::i(QStringLiteral("LimCore %1, %2, Qt %3").arg(version(), isAdmin() ? QStringLiteral("administrator") : QStringLiteral("user"), QString::fromLatin1(qVersion())),
              AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Device_OS: ") + m_realDevice.os, AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Ver_OS: ") + m_realDevice.osVersion, AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Device_model: ") + m_realDevice.model, AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Device_Locale: ") + QLocale::territoryToCode(QLocale::system().territory()), AppLog::Tag::Init);
    AppLog::i(QStringLiteral("data folder: ") + QDir::toNativeSeparators(AppPaths::dataDir()), AppLog::Tag::Init);
    AppLog::i(QStringLiteral("loaded %1 subscriptions, %2 servers").arg(m_repository->data().subscriptions.size()).arg(m_repository->data().profiles.size()),
              AppLog::Tag::Subscription);
    // Left over from a crash while connected: give the user their proxy settings back.
    if (!m_testMode) m_connection->recoverProxy();

    connect(m_service.get(), &ServiceManager::stateChanged, this, [this] {
        // The first answer from the service decides where the core runs.
    });
    m_service->refresh();
    // The service check answers asynchronously; the core is set up once it has.
    QTimer::singleShot(0, this, [this] {
        auto setupCore = [this] {
            auto afterStop = [this] {
                m_core->setup(AppPaths::coreDir(), [this](const QString &error) {
                    if (!error.isEmpty()) AppLog::e(QStringLiteral("core setup: ") + error, AppLog::Tag::Core);
                    else AppLog::i(QStringLiteral("Xray %1, assets %2").arg(m_core->xrayVersion(), QDir::toNativeSeparators(AppPaths::coreDir())), AppLog::Tag::Core);
                    if (!m_testMode) watchPresetNetworks();
                    updateOnStart();
                    m_routing->checkGeoFiles();
                    if (!m_testMode) checkInterceptors(ConflictNotice::Reason::NewConnection);
                    // The global switch, or a subscription's own (its provider's subscription-ping-onopen-enabled).
                    if (m_settings->flag(QStringLiteral("ping_on_open"))) pingSweep({}, true);
                    else
                        for (const Subscription &s : m_repository->data().subscriptions)
                            if (s.pingOnOpen) pingSweep(s.id, true);
                    const bool resume = m_settings->flag(QStringLiteral("resume_after_update"));
                    m_settings->set(QStringLiteral("resume_after_update"), false);
                    const bool reconnect = resume || (m_autostarted && m_settings->flag(QStringLiteral("autostart")) && m_settings->flag(QStringLiteral("was_connected")));
                    if (m_startupChoiceAllowed) {
                        if (reconnect) m_connection->connectSelected();
                        else if (!m_headless) autoConnect();
                    }
                });
            };
            // A tunnel left by a previous run of the app (it crashed): start clean.
            if (m_core->viaService()) m_core->stop([afterStop](const QString &) { afterStop(); });
            else afterStop();
        };
        if (m_service->state() != ServiceManager::State::Unknown) return setupCore();
        auto connection = std::make_shared<QMetaObject::Connection>();
        *connection = connect(m_service.get(), &ServiceManager::stateChanged, this, [connection, setupCore] {
            QObject::disconnect(*connection);
            setupCore();
        });
    });
    m_updateTimer.start();
    // Sleep and wake (A1): the connection is kept or brought back, subscription updates wait for the network.
    connect(&m_sleepWatch, &SleepWatch::aboutToSleep, this, [this] {
        m_connection->prepareForSleep();
        m_updateTimer.stop();
    });
    connect(&m_sleepWatch, &SleepWatch::woke, this, [this](quint64 id, qint64 atMs) {
        m_connection->resumeFromSleep(id, atMs);
        updatesAfterWake();
    });
    if (!m_testMode) m_sleepWatch.start();
    if (!m_testMode) {
        if (!m_pendingCrash.isEmpty()) {
            const QString reports = m_settings->text(QStringLiteral("telemetry_errors"));
            if (reports == QLatin1String("ALWAYS")) sendCrashReport(false);
            // Headless (the Decky plugin's LimCore): the plugin asks, through the control socket.
            else if (reports == QLatin1String("NEVER")) declineCrashReport();
            else emit crashPendingChanged();
        }
        pingTelemetry();
        m_telemetryTimer.start();
    }
    if (!m_testMode) m_updater->check();
    if (!m_testMode) {
        m_promo->refresh();
        m_promoTimer.start();
    }
}

void AppController::shutdown()
{
    CrashGuard::cleanExit();
    m_connection->shutdown();
    m_traffic->flush();
    m_core->shutdown();
}

void AppController::quit()
{
    if (m_testMode) return AppLog::i(QStringLiteral("self-test: would quit"));
    emit quitRequested();
}

void AppController::restart()
{
    if (m_testMode) return AppLog::i(QStringLiteral("self-test: would restart"));
    // The new one waits for this one to quit: it holds the single-instance socket and the service connection.
    QProcess next;
#ifdef Q_OS_WIN
    next.setProgram(QCoreApplication::applicationFilePath());
#else
    // The AppImage itself, not the program inside its mount (gone once this one quits).
    const QString appImage = WindowsSystem::appImage();
    next.setProgram(appImage.isEmpty() ? QCoreApplication::applicationFilePath() : appImage);
#endif
    next.setArguments({RestartArg, QString::number(QCoreApplication::applicationPid())});
#ifndef Q_OS_WIN
    // Without this run's AppImage variables, as the updater does.
    QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
    for (const char *name : {"APPIMAGE", "APPDIR", "ARGV0", "OWD", "LD_LIBRARY_PATH", "QT_PLUGIN_PATH", "QML_IMPORT_PATH", "QML2_IMPORT_PATH"})
        env.remove(QLatin1String(name));
    next.setProcessEnvironment(env);
#endif
    next.setWorkingDirectory(QDir::homePath());
    if (!next.startDetached()) return showMessage(Lang::t(QStringLiteral("Не удалось перезапустить приложение"), QStringLiteral("Couldn't restart the app")));
    m_settings->set(QStringLiteral("resume_after_update"), m_connection->isUp());
    emit quitRequested();
}

void AppController::setHeadless(bool on)
{
    m_headless = on;
    m_updater->setRestartExternally(on);
    m_options->forceTunnelMode(on ? std::optional<TunnelMode>(TunnelMode{TunnelMode::Tun}) : std::nullopt);
}

void AppController::setTestMode(bool on)
{
    m_testMode = on;
    m_routing->setTestMode(on);
    // No core: a connection attempt fails at once instead of touching the network.
    if (on) m_core->setExecutable(QStringLiteral("self-test-no-core.exe"), QString());
}

void AppController::checkInterceptors(ConflictNotice::Reason reason)
{
    m_core->call(QStringLiteral("interceptors"), {}, 5000, [this, reason](const QJsonObject &result, const QString &error) {
        if (!error.isEmpty()) return;
        QStringList names, programs;
        for (const auto &v : result.value(QStringLiteral("names")).toArray()) names << v.toString();
        for (const auto &v : result.value(QStringLiteral("labels")).toArray()) programs << v.toString();
        const bool show = ConflictNotice::shows(reason, programs, m_interceptorPrograms);
        setInterceptor(names.join(QStringLiteral(", ")), programs);
        if (names.isEmpty()) return;
        AppLog::i(programs.join(QStringLiteral(", ")) + QStringLiteral(" is running and may break the VPN"), AppLog::Tag::Init);
        if (show) emit interceptorFound();
    });
}

void AppController::setInterceptor(const QString &name, const QStringList &programs)
{
    if (name == m_interceptor && programs == m_interceptorPrograms) return;
    m_interceptor = name;
    m_interceptorPrograms = programs;
    emit interceptorChanged();
}

void AppController::onServerClock(qint64 skewSeconds)
{
    // VMess and REALITY refuse clients whose clock is off by about two minutes or more.
    constexpr qint64 Limit = 180;
    const int minutes = qAbs(skewSeconds) > Limit ? int(qAbs(skewSeconds) / 60) : 0;
    if (minutes == m_clockSkewMinutes) return;
    m_clockSkewMinutes = minutes;
    emit clockSkewChanged();
    if (minutes == 0) return;
    AppLog::i(QStringLiteral("the system clock is %1 s %2 the server's time").arg(qAbs(skewSeconds)).arg(skewSeconds > 0 ? QStringLiteral("ahead of") : QStringLiteral("behind")),
              AppLog::Tag::Init);
    if (m_clockWarned || !m_settings->flag(QStringLiteral("clock_warning"))) return;
    m_clockWarned = true;
    emit clockSkewFound();
}

void AppController::stopInterceptors()
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would stop ") + m_interceptor);
    const QString name = m_interceptor;
    m_core->call(QStringLiteral("stopInterceptors"), {}, 15000, [this, name](const QJsonObject &result, const QString &error) {
        if (!error.isEmpty() || !result.value(QStringLiteral("left")).toArray().isEmpty()) {
            AppLog::e(QStringLiteral("stopping ") + name + QStringLiteral(": ") + error, AppLog::Tag::Init);
            return showMessage(m_core->viaService()
                                   ? Lang::t(QStringLiteral("Не удалось завершить %1: ").arg(name), QStringLiteral("Couldn't stop %1: ").arg(name)) + error
                                   : Lang::t(QStringLiteral("Не удалось завершить %1: нужна служба LimCore или права администратора").arg(name),
                                             QStringLiteral("Couldn't stop %1: it needs the LimCore service or administrator rights").arg(name)));
        }
        AppLog::i(name + QStringLiteral(" stopped"), AppLog::Tag::Init);
        setInterceptor({});
        showMessage(Lang::t(QStringLiteral("Процессы выгружены: %1").arg(name), QStringLiteral("Processes unloaded: %1").arg(name)));
    });
}

void AppController::showMessage(const QString &text, int ms)
{
    m_message = text;
    emit messageChanged();
    m_messageTimer.start(ms);
}

void AppController::consumeMessage()
{
    if (m_message.isEmpty()) return;
    m_message.clear();
    emit messageChanged();
}

QStringList AppController::refreshing() const { return m_repository->refreshing().values(); }

QString AppController::buildDate() const
{
    const QDate date = limcore::buildDate();
    return date.isValid() ? date.toString(QStringLiteral("dd.MM.yyyy")) : QString();
}

QString AppController::selectedId() const { return m_repository->data().selectedProfileId; }

QString AppController::selectedName() const
{
    const Profile *p = m_repository->selectedProfile();
    return p ? ServerListModel::splitFlag(p->name).second : QString();
}

QString AppController::selectedFlag() const
{
    const Profile *p = m_repository->selectedProfile();
    return p ? ServerListModel::splitFlag(p->name).first : QString();
}

QVariantMap AppController::realDevice() const
{
    return {{QStringLiteral("hwid"), m_realDevice.hwid},
            {QStringLiteral("os"), m_realDevice.os},
            {QStringLiteral("osVersion"), m_realDevice.osVersion},
            {QStringLiteral("model"), m_realDevice.model}};
}

QVariantMap AppController::device() const
{
    const DeviceIdentity d = m_realDevice.overriddenBy(m_settings->customDevice());
    return {{QStringLiteral("hwid"), d.hwid}, {QStringLiteral("os"), d.os}, {QStringLiteral("osVersion"), d.osVersion}, {QStringLiteral("model"), d.model}};
}

QVariantMap AppController::trafficSummary() const
{
    const TrafficSummary s = TrafficStats::summarize(m_traffic->days());
    return {{QStringLiteral("today"), s.today.total()},
            {QStringLiteral("month"), s.month.total()},
            {QStringLiteral("total"), s.total.total()},
            {QStringLiteral("since"), s.since}};
}

QString AppController::activeRoutingName() const
{
    const auto routing = m_options->routingFor(m_repository->selectedProfile());
    return routing ? routing->entry.profile.name : QString();
}

bool AppController::launchAtLogin() const { return WindowsSystem::launchAtLogin(); }

void AppController::setLaunchAtLogin(bool enabled)
{
    WindowsSystem::setLaunchAtLogin(enabled);
    m_settings->set(QStringLiteral("autostart"), enabled);
    emit launchAtLoginChanged();
}

QStringList AppController::autoHttpCredentials()
{
    const QString user = m_settings->text(QStringLiteral("auto_http_user"));
    if (user.isEmpty()) {
        QMetaObject::invokeMethod(this, [this] { m_options->autoProxyCredentials(QStringLiteral("http")); }, Qt::QueuedConnection);
        return {QString(), QString()};
    }
    return {user, m_settings->text(QStringLiteral("auto_http_password"))};
}

QStringList AppController::autoCredentials()
{
    const QString user = m_settings->text(QStringLiteral("auto_proxy_user"));
    if (user.isEmpty()) {
        // Made outside the binding that asked; autoCredentialsChanged follows.
        QMetaObject::invokeMethod(this, [this] { m_options->autoProxyCredentials(); }, Qt::QueuedConnection);
        return {QString(), QString()};
    }
    return {user, m_settings->text(QStringLiteral("auto_proxy_password"))};
}

bool AppController::hasData() const { return !m_servers->empty(); }

// ---- Adding and updating ----

void AppController::importText(const QString &text)
{
    const QString trimmed = decodedSubscriptionLink(text.trimmed());
    if (trimmed.isEmpty()) return emit importFailed(ImportErrors::emptyClipboard(), {});
    if (handleDeepLink(trimmed)) return;
    if (const auto clean = resetDemand(trimmed)) return emit subscriptionResetRequested(*clean, {}, false, false);
    m_repository->import(trimmed, [this, trimmed](int added, const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("import failed"));
            return emit importFailed(error, trimmed);
        }
        showMessage(Lang::t(QStringLiteral("Добавлено серверов: %1"), QStringLiteral("Servers added: %1")).arg(added));
    }, [this](const QString &id) { if (!groupPinging(id)) pingGroup(id); });
}

bool AppController::handleDeepLink(const QString &text)
{
    // happ://, limcore://, incy:// routing links and v2RayTun's import_route.
    if (RoutingImport::isLink(text)) {
        importRouting(text);
        return true;
    }
    const auto link = DeepLink::parse(text);
    if (!link) return false;
    switch (link->kind) {
    case DeepLink::Kind::Add: {
        const auto clean = resetDemand(decodedSubscriptionLink(link->payload));
        if (link->withUi || clean) emit showServersRequested();
        if (clean) {
            emit subscriptionResetRequested(*clean, {}, false, false);
            break;
        }
        m_repository->import(link->payload, [this](int added, const QString &error) {
            showMessage(error.isEmpty() ? Lang::t(QStringLiteral("Добавлено серверов: %1"), QStringLiteral("Servers added: %1")).arg(added) : error);
        }, [this](const QString &id) { if (!groupPinging(id)) pingGroup(id); });
        break;
    }
    case DeepLink::Kind::Connect: m_connection->connectSelected(); break;
    case DeepLink::Kind::Disconnect:
    case DeepLink::Kind::Close: m_connection->disconnectNow(); break;
    case DeepLink::Kind::Toggle: m_connection->toggle(); break;
    case DeepLink::Kind::AddRouting:
    case DeepLink::Kind::RoutingOff: importRouting(text); break;
    case DeepLink::Kind::Open:
    case DeepLink::Kind::Scan: emit showRequested(); break;
    case DeepLink::Kind::Encrypted: showMessage(Lang::t(QStringLiteral("Зашифрованные ссылки Happ может открыть только сам Happ"), QStringLiteral("Encrypted Happ links can only be opened by Happ itself"))); break;
    }
    return true;
}

void AppController::resetAndAddSubscription(const QString &url, const QString &name, bool hideSettings, bool allowInsecure)
{
    AppLog::i(QStringLiteral("confirmed a subscription reset"), AppLog::Tag::Subscription);
    resetUserData();
    // Never a second question: the mark is gone from [url], and stripped again in case it isn't.
    addSubscription(resetDemand(url).value_or(url), name, hideSettings, allowInsecure);
}

void AppController::addSubscription(const QString &given, const QString &name, bool hideSettings, bool allowInsecure)
{
    const QString url = decodedSubscriptionLink(given);
    if (const auto clean = resetDemand(url); clean) return emit subscriptionResetRequested(*clean, name, hideSettings, allowInsecure);
    Subscription options;
    options.url = url.trimmed();
    options.customName = name.trimmed();
    options.hideSettings = hideSettings;
    options.allowInsecure = allowInsecure;
    AppLog::i(QStringLiteral("adding subscription"), AppLog::Tag::Subscription);
    m_repository->addIdentified(options.url, options, [this](const QString &id, const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("subscription not added"), AppLog::Tag::Subscription);
            return showMessage(error);
        }
        int count = 0;
        for (const auto &p : m_repository->data().profiles) count += p.subscriptionId == id;
        AppLog::i(QStringLiteral("subscription: %1 servers").arg(count), AppLog::Tag::Subscription);
        showMessage(Lang::t(QStringLiteral("Добавлено серверов: %1"), QStringLiteral("Servers added: %1")).arg(count));
        if (!groupPinging(id)) pingGroup(id);
    });
}

void AppController::refresh(const QString &subscriptionId) { refreshQuietly(subscriptionId, false); }

void AppController::refreshQuietly(const QString &subscriptionId, bool background)
{
    const Subscription *before = m_repository->subscription(subscriptionId);
    if (!before || m_repository->refreshing().contains(subscriptionId)) return;
    AppLog::i(QStringLiteral("updating subscription"), AppLog::Tag::Subscription);
    m_repository->refresh(subscriptionId, [this, subscriptionId, background](const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("subscription update failed"), AppLog::Tag::Subscription);
            // B1: a failed update never clears the subscription.
            int kept = 0;
            for (const auto &p : m_repository->data().profiles) kept += p.subscriptionId == subscriptionId;
            if (kept > 0) AppLog::i(QStringLiteral("keeping %1 saved servers").arg(kept), AppLog::Tag::Subscription);
            if (!background) showMessage(error);
            return;
        }
        const Subscription *s = m_repository->subscription(subscriptionId);
        if (!s) return;
        int count = 0;
        for (const auto &p : m_repository->data().profiles) count += p.subscriptionId == subscriptionId;
        auto gb = [](qint64 bytes) { return QString::number(bytes / 1073741824.0, 'f', 1) + QStringLiteral(" GB"); };
        const QString traffic = s->total > 0 || s->upload + s->download > 0
            ? QStringLiteral(", traffic %1 of %2").arg(gb(s->upload + s->download), s->total > 0 ? gb(s->total) : QStringLiteral("∞"))
            : QString();
        AppLog::i(QStringLiteral("subscription: %1 servers%2").arg(count).arg(traffic), AppLog::Tag::Subscription);
        emit subscriptionUpdated(subscriptionId);
        // C9: «Уведомление после обновления», for updates the user didn't start.
        if (background && notifiesAfterUpdate(*s, m_settings->flag(QStringLiteral("sub_update_notifications"))))
            emit notificationRequested(s->title(), Lang::t(QStringLiteral("Подписка обновлена: серверов — %1"), QStringLiteral("Subscription updated: %1 servers")).arg(count));
    });
}

void AppController::refreshAll()
{
    for (const auto &s : m_repository->data().subscriptions) refresh(s.id);
}

void AppController::updateOnStart()
{
    const bool everyOnOpen = m_settings->flag(QStringLiteral("sub_update_on_start"));
    for (const auto &s : m_repository->data().subscriptions)
        if (everyOnOpen || s.updateOnOpen) refreshQuietly(s.id, true);
}

void AppController::backgroundUpdates()
{
    if (!m_testMode) m_updater->check();
    if (!m_settings->flag(QStringLiteral("sub_auto_update"))) return;
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    for (const auto &s : m_repository->data().subscriptions) {
        if (!s.autoUpdate) continue;
        const int hours = s.effectiveIntervalHours(m_settings->number(QStringLiteral("sub_interval_hours")));
        if (now - s.updatedAt >= qint64(hours) * 3'600'000) refreshQuietly(s.id, true);
    }
}

void AppController::updatesAfterWake()
{
    m_updateTimer.stop();
    const quint64 wake = ++m_wakeUpdates;
    auto run = [this, wake] {
        if (wake != m_wakeUpdates) return;
        ++m_wakeUpdates;
        backgroundUpdates();
        m_updateTimer.start();
    };
    AppLog::i(QStringLiteral("subscription updates wait for the network"), AppLog::Tag::Subscription);
    // At the latest after two minutes: without a reachability backend, or with one that keeps quiet.
    QTimer::singleShot(120'000, this, run);
    QNetworkInformation *network = QNetworkInformation::loadDefaultBackend() ? QNetworkInformation::instance() : nullptr;
    if (!network || !network->supports(QNetworkInformation::Feature::Reachability)) {
        // No way to ask: a short pause for the adapter to come up.
        QTimer::singleShot(15'000, this, run);
        return;
    }
    // Every 3 s; the first check waits too: right after a wake the reachability may still be the one
    // from before the sleep.
    auto check = std::make_shared<std::function<void()>>();
    *check = [this, network, wake, run, check] {
        if (wake == m_wakeUpdates && network->reachability() != QNetworkInformation::Reachability::Online)
            return void(QTimer::singleShot(3'000, this, *check));
        if (wake == m_wakeUpdates) {
            AppLog::i(QStringLiteral("the network is back, updating subscriptions that are due"), AppLog::Tag::Subscription);
            run();
        }
        *check = nullptr;  // breaks the check → lambda → check cycle
    };
    QTimer::singleShot(3'000, this, *check);
}

void AppController::deleteSubscription(const QString &id) { m_repository->deleteSubscription(id); }
void AppController::deleteProfile(const QString &id) { m_repository->deleteProfile(id); }

void AppController::deleteManualServers() { m_repository->deleteManualServers(); }

void AppController::togglePin(const QString &subscriptionId)
{
    m_repository->updateSubscription(subscriptionId, [](Subscription &s) { s.pinned = !s.pinned; });
}

QString AppController::subscriptionUrl(const QString &subscriptionId) const
{
    const Subscription *s = m_repository->subscription(subscriptionId);
    return s && !s->encrypted ? s->url : QString();
}

bool AppController::failoverEnabled(const Profile &profile) const
{
    const auto *selected = m_repository->selectedProfile();
    if (!selected || selected->id != profile.id || selected->isBalancer()
        || selected->subscriptionId != profile.subscriptionId || selected->xrayJson != profile.xrayJson
        || selected->outbound != profile.outbound || m_connection->state() != ConnectionManager::State::Connected)
        return false;
    const auto *subscription = m_repository->subscription(profile.subscriptionId);
    if (subscription && subscription->autoSwitch) return *subscription->autoSwitch;
    return m_settings->flag(QStringLiteral("auto_switch"));
}

void AppController::checkFailover()
{
    const bool active = m_uploadSeen;
    m_uploadSeen = false;
    const auto *profile = m_repository->selectedProfile();
    if (!profile || !failoverEnabled(*profile)) {
        m_failedChecks = 0;
        return;
    }
    if (!active || m_checkingServer) return;
    const auto now = m_failoverClock.elapsed();
    while (!m_switchHistory.isEmpty() && now - m_switchHistory.first().first >= 3600000)
        m_switchHistory.removeFirst();
    if (m_switchHistory.size() >= 5 || (!m_switchHistory.isEmpty() && now - m_switchHistory.last().first < 120000))
        return;
    m_checkingServer = true;
    const auto checked = [this, current = *profile, generation = m_failoverGeneration](qint64 ms) {
        if (generation != m_failoverGeneration) return;
        m_checkingServer = false;
        if (!failoverEnabled(current) || ms >= 0) {
            m_failedChecks = 0;
            m_noReplacement = false;
            return;
        }
        if (++m_failedChecks < 2) return;
        m_failedChecks = 0;
        findReplacement(current, generation);
    };
    m_core->call(QStringLiteral("probeActive"), {{QStringLiteral("url"), m_settings->text(QStringLiteral("ping_url"))}}, 8000,
        [this, checked, current = *profile, generation = m_failoverGeneration](const QJsonObject &result, const QString &error) {
            if (generation != m_failoverGeneration) return;
            const int live = result.value(QStringLiteral("result")).toInt(-1);
            if (!error.isEmpty() || live < 0) m_pinger->probe(current, checked);
            else checked(live > 0 ? 0 : Pinger::Failed);
        });
}

void AppController::findReplacement(const Profile &profile, int generation)
{
    const auto now = m_failoverClock.elapsed();
    QList<Profile> candidates;
    for (const auto &p : m_repository->data().profiles) {
        if (p.subscriptionId != profile.subscriptionId || p.id == profile.id || p.isBalancer()
            || (!p.outbound && !p.isJson())) continue;
        if (std::any_of(m_switchHistory.cbegin(), m_switchHistory.cend(), [&](const auto &item) {
            return item.second == p.id && now - item.first < 600000;
        })) continue;
        candidates.append(p);
    }
    std::shuffle(candidates.begin(), candidates.end(), *QRandomGenerator::global());
    if (candidates.size() > 8) candidates.resize(8);
    struct Batch { qsizetype left; qint64 best = -1; Profile winner; };
    auto batch = std::make_shared<Batch>();
    batch->left = candidates.size();
    m_checkingServer = true;
    const auto finish = [this, profile, batch, generation] {
        if (generation != m_failoverGeneration) return;
        m_checkingServer = false;
        if (!failoverEnabled(profile)) return;
        const auto *winner = m_repository->data().profile(batch->winner.id);
        if (batch->best < 0 || !winner || winner->subscriptionId != profile.subscriptionId
            || winner->outbound != batch->winner.outbound || winner->xrayJson != batch->winner.xrayJson) {
            if (!m_noReplacement)
                showMessage(Lang::t(QStringLiteral("Нет доступной замены для %1"), QStringLiteral("No working alternative for %1")).arg(profile.name));
            m_noReplacement = true;
            return;
        }
        m_switchHistory.append(qMakePair(m_failoverClock.elapsed(), profile.id));
        select(batch->winner.id);
        showMessage(Lang::t(QStringLiteral("%1 не отвечает. Переключение на %2"), QStringLiteral("%1 is unavailable. Switching to %2"))
                        .arg(profile.name, batch->winner.name));
    };
    if (candidates.isEmpty()) return finish();
    for (const auto &p : candidates) {
        m_pinger->probe(p, [batch, finish, p](qint64 ms) {
            if (ms >= 0 && (batch->best < 0 || ms < batch->best)) {
                batch->best = ms;
                batch->winner = p;
            }
            if (--batch->left == 0) finish();
        });
    }
}

void AppController::select(const QString &profileId)
{
    if (!m_repository->data().profile(profileId)) return;
    cancelStartupChoice();
    if (profileId == selectedId()) return;
    m_repository->select(profileId);
    m_connection->reconnectIfActive();
}

void AppController::connectTo(const QString &profileId)
{
    if (!m_repository->data().profile(profileId)) return;
    select(profileId);
    if (!m_connection->isUp()) m_connection->connectSelected();
}

// ---- Pings ----

void AppController::pingProfiles(const QStringList &ids)
{
    if (ids.isEmpty()) return;
    QList<Profile> fresh;
    const auto &data = m_repository->data();
    const auto token = ++m_pingToken;
    QHash<QString, const Profile *> index;
    if (ids.size() > 1) {
        index.reserve(data.profiles.size());
        for (const auto &p : data.profiles) index.insert(p.id, &p);
    }
    for (const QString &id : ids) {
        if (m_pings.value(id, 0).toLongLong() == -2) continue;
        const Profile *p = ids.size() == 1 ? data.profile(id) : index.value(id);
        if (!p) continue;
        fresh << *p;
        m_pings.insert(id, -2);
        const auto group = p->subscriptionId.isEmpty() ? ServerListModel::ManualGroup : p->subscriptionId;
        ++m_pendingByGroup[group];
        m_runningPings.insert(id, {group, token});
    }
    if (fresh.isEmpty()) return;
    m_pingSnapshot = data.profiles;
    ++m_pingRevision;
    emit pingsChanged();
    for (const Profile &p : fresh) {
        const QString group = p.subscriptionId.isEmpty() ? ServerListModel::ManualGroup : p.subscriptionId;
        // A pingsChanged listener may cancel before a job even enters the queue.
        if (m_runningPings.value(p.id).token != token) continue;
        m_pinger->delay(p, [this, id = p.id, group, token](qint64 ms) {
            if (m_runningPings.value(id).token != token) return;
            m_runningPings.remove(id);
            m_pings.insert(id, ms);
            finishPing(group);
            // Bound UI work during bursts, but publish the last result promptly.
            // Restarting the sort timer on every sample could postpone sorting forever.
            if (!anyPinging()) m_pingNotifyTimer.start(0);
            else if (!m_pingNotifyTimer.isActive()) m_pingNotifyTimer.start(100);
            if (m_servers->sortedByPing()) {
                if (!anyPinging()) m_pingSortTimer.start(0);
                else if (!m_pingSortTimer.isActive()) m_pingSortTimer.start(180);
            }
        });
    }
}

void AppController::finishPing(const QString &group)
{
    if (--m_pendingByGroup[group] != 0) return;
    m_pendingByGroup.remove(group);
    // The last probe can finish before a slow subscription download.
    if (!m_repository->refreshing().contains(group)) m_pingSweeps.remove(group);
}

void AppController::cancelPings(const QString &groupId)
{
    if (groupId.isEmpty()) m_pingSweeps.clear();
    else m_pingSweeps.remove(groupId);
    QSet<QString> ids;
    for (auto it = m_runningPings.cbegin(); it != m_runningPings.cend(); ++it) {
        if (groupId.isEmpty() || it->group == groupId) ids.insert(it.key());
    }
    discardPings(ids);
}

void AppController::discardPings(const QSet<QString> &ids, const QStringList &replacements)
{
    if (ids.isEmpty()) return pingProfiles(replacements);
    for (const auto &id : std::as_const(m_fastestIds)) {
        if (ids.contains(id)) { cancelStartupChoice(); break; }
    }
    m_pinger->cancelQueued(ids);
    for (const auto &id : ids) {
        m_pings.remove(id);
        const auto pending = m_runningPings.take(id);
        if (!pending.group.isEmpty()) finishPing(pending.group);
    }
    if (m_pings.isEmpty()) m_pingSnapshot.clear();
    if (!anyPinging()) m_pingNotifyTimer.stop();
    // Register the replacements and notify the UI once, without an idle frame.
    if (!replacements.isEmpty()) return pingProfiles(replacements);
    ++m_pingRevision;
    emit pingsChanged();
    if (m_servers->sortedByPing()) m_pingSortTimer.start(0);
}

void AppController::prunePings()
{
    const auto &current = m_repository->data().profiles;
    if ((m_pings.isEmpty() && m_pingSweeps.isEmpty()) || current.isSharedWith(m_pingSnapshot)) return;
    QHash<QString, const Profile *> live;
    live.reserve(current.size());
    for (const auto &p : current) live.insert(p.id, &p);
    QSet<QString> removed;
    for (const auto &p : std::as_const(m_pingSnapshot)) {
        if (!m_pings.contains(p.id)) continue;
        const auto *now = live.value(p.id);
        // A subscription can keep a display name and id while changing its endpoint.
        if (!now || now->subscriptionId != p.subscriptionId || now->outbound != p.outbound ||
            now->xrayJson != p.xrayJson || now->address != p.address || now->port != p.port)
            removed.insert(p.id);
    }
    QStringList missing;
    if (!m_pingSweeps.isEmpty()) {
        for (const auto &p : current) {
            if (m_pingSweeps.contains(p.subscriptionId) && (removed.contains(p.id) || !m_pings.contains(p.id)))
                missing << p.id;
        }
    }
    m_pingSnapshot = current;
    discardPings(removed, missing);
}

void AppController::pingSweep(const QString &groupId, bool onOpen)
{
    QStringList ids;
    for (const auto &p : m_repository->data().profiles) {
        const auto group = p.subscriptionId.isEmpty() ? ServerListModel::ManualGroup : p.subscriptionId;
        if (!groupId.isEmpty() && group != groupId) continue;
        if (onOpen && m_pings.contains(p.id)) continue;
        if (!p.subscriptionId.isEmpty()) m_pingSweeps.insert(p.subscriptionId);
        ids << p.id;
    }
    pingProfiles(ids);
}

void AppController::pingGroup(const QString &groupId) { pingSweep(groupId); }

void AppController::pingAll() { pingSweep({}); }

bool AppController::groupPinging(const QString &groupId) const
{
    return m_pendingByGroup.contains(groupId);
}

// ---- Servers ----

QString AppController::shareText(const QString &profileId) const
{
    const Profile *p = m_repository->data().profile(profileId);
    if (!p) return {};
    if (p->outbound) return ShareLinkEncoder::encode(p->name, *p->outbound);
    return XrayConfigBuilder::shareJson(*p);
}

QVariantMap AppController::manualOptions() const
{
    QVariantMap labels;
    for (const QString &p : ManualServer::Protocols) labels.insert(p, ManualServer::label(p));
    return {
        {QStringLiteral("protocols"), ManualServer::Protocols},   {QStringLiteral("labels"), labels},
        {QStringLiteral("flows"), ManualServer::Flows},           {QStringLiteral("vmessSecurity"), ManualServer::VmessSecurity},
        {QStringLiteral("ssMethods"), ManualServer::SsMethods},   {QStringLiteral("networks"), ManualServer::Networks},
        {QStringLiteral("headerTypes"), ManualServer::HeaderTypes}, {QStringLiteral("kcpHeaderTypes"), ManualServer::KcpHeaderTypes},
        {QStringLiteral("xhttpModes"), ManualServer::XhttpModes}, {QStringLiteral("securities"), ManualServer::Securities},
        {QStringLiteral("fingerprints"), ManualServer::Fingerprints}, {QStringLiteral("alpns"), ManualServer::Alpns},
    };
}

void AppController::addManualServer(const QVariantMap &fields)
{
    const ManualServer server = ManualServer::fromMap(fields);
    ManualServer::Problem problem = ManualServer::Problem::None;
    const QString config = server.toConfig(&problem);
    if (problem != ManualServer::Problem::None) return emit manualServerAdded(ManualServer::problemText(problem));
    // Xray checks it first, as the server editor does.
    const QString adapted = XrayConfigBuilder::adaptJson(config, LocalInbound::socks(1, QStringLiteral("check"), QStringLiteral("check")));
    m_core->check(adapted, [this, config](const QString &error) {
        if (!error.isEmpty()) return emit manualServerAdded(CoreErrors::humanize(error));
        m_repository->import(config, [this](int added, const QString &importError) {
            if (!importError.isEmpty() || added == 0) return emit manualServerAdded(importError);
            AppLog::i(QStringLiteral("a server was added by hand"), AppLog::Tag::Subscription);
            showMessage(Lang::t(QStringLiteral("Сервер добавлен"), QStringLiteral("Server added")));
            emit manualServerAdded({});
        });
    });
}

QString AppController::qrImage(const QString &text) const { return QrWriter::dataUrl(text, 8); }

QString AppController::editableJson(const QString &profileId) const
{
    const Profile *p = m_repository->data().profile(profileId);
    return p ? XrayConfigBuilder::editableJson(*p) : QString();
}

bool AppController::pingAsIcon(const QString &profileId) const
{
    const QString choice = m_settings->get(QStringLiteral("ping_result_user")).toString();
    if (choice != QLatin1String("PROVIDER")) return choice == QLatin1String("ICON");
    const Profile *p = m_repository->data().profile(profileId);
    const Subscription *s = p && !p->subscriptionId.isEmpty() ? m_repository->subscription(p->subscriptionId) : nullptr;
    return s && s->pingResult == QLatin1String("ICON");
}

bool AppController::pingByAvailability(const QString &profileId) const
{
    const QString choice = m_settings->get(QStringLiteral("ping_color_user")).toString();
    if (choice != QLatin1String("PROVIDER")) return choice == QLatin1String("AVAILABILITY");
    const Profile *p = m_repository->data().profile(profileId);
    const Subscription *s = p && !p->subscriptionId.isEmpty() ? m_repository->subscription(p->subscriptionId) : nullptr;
    return s && s->pingColor == QLatin1String("AVAILABILITY");
}

QString AppController::profileName(const QString &profileId) const
{
    const Profile *p = m_repository->data().profile(profileId);
    return p ? p->name : QString();
}

QVariantList AppController::serverEntries(const QString &groupId) const
{
    return m_servers->serverEntries(groupId);
}

QVariantList AppController::serverGroups() const
{
    return m_servers->serverGroups();
}

void AppController::saveProfileJson(const QString &profileId, const QString &name, const QString &json)
{
    const QString adapted = XrayConfigBuilder::adaptJson(json, LocalInbound::socks(1, QStringLiteral("check"), QStringLiteral("check")));
    m_core->check(adapted, [this, profileId, name, json](const QString &error) {
        if (!error.isEmpty()) return emit profileSaved(profileId, error);
        const QString saveError = m_repository->saveProfile(profileId, name, json);
        if (saveError.isEmpty()) {
            AppLog::i(QStringLiteral("server configuration edited"));
            if (selectedId() == profileId) m_connection->reconnectIfActive();
        }
        emit profileSaved(profileId, saveError);
    });
}

// ---- Connection and service ----

void AppController::watchPresetNetworks()
{
    if (!QNetworkInformation::loadDefaultBackend()) return;
    auto *network = QNetworkInformation::instance();
    if (!network) return;
    using Medium = QNetworkInformation::TransportMedium;
    auto *timer = new QTimer(this);
    auto *watcher = new QFutureWatcher<QString>(this);
    auto last = std::make_shared<QElapsedTimer>();
    auto identity = std::make_shared<QString>();
    const auto apply = [this, network, last, identity](const QString &ssid) {
        const auto medium = network->transportMedium();
        if (medium == Medium::Unknown && ssid.isEmpty()) return;
        const auto key = !ssid.isEmpty() || medium == Medium::WiFi ? QStringLiteral("preset_wifi")
            : medium == Medium::Cellular ? QStringLiteral("preset_mobile") : QStringLiteral("preset_other");
        const auto current = key + QLatin1Char('/') + ssid;
        if (*identity == current || (last->isValid() && last->elapsed() < 10000)) return;
        *identity = current;
        auto action = m_settings->text(key);
        if (!ssid.isEmpty()) {
            const auto rules = QJsonDocument::fromJson(m_settings->text(QStringLiteral("preset_ssids")).toUtf8()).array();
            for (const auto &rule : rules) {
                if (rule.toObject().value(QStringLiteral("ssid")).toString() != ssid) continue;
                action = rule.toObject().value(QStringLiteral("action")).toString();
                break;
            }
        }
        if (action.isEmpty()) return;
        last->start();
        if (action == QLatin1String("connect")) {
            if (!m_connection->isUp()) m_connection->connectSelected();
        } else if (action == QLatin1String("disconnect")) {
            if (m_connection->isUp()) m_connection->disconnectNow();
        } else {
            const auto list = QJsonDocument::fromJson(m_settings->text(QStringLiteral("connection_presets")).toUtf8()).array();
            for (const auto &v : list) {
                if (QStringLiteral("profile/") + v.toObject().value(QStringLiteral("name")).toString() != action) continue;
                if (!applyPreset(v.toObject().toVariantMap()))
                    showMessage(Lang::t(QStringLiteral("Профиль недоступен"), QStringLiteral("Profile unavailable")));
                break;
            }
        }
    };
    connect(watcher, &QFutureWatcher<QString>::finished, this, [network, watcher, apply] {
        const auto medium = network->transportMedium();
        if (medium == Medium::WiFi || medium == Medium::Unknown) apply(watcher->result());
    });
    const auto check = [this, network, watcher, apply] {
        const auto medium = network->transportMedium();
        if ((medium == Medium::WiFi || medium == Medium::Unknown)
            && m_settings->text(QStringLiteral("preset_ssids")) != QLatin1String("[]")) {
            if (!watcher->isRunning()) watcher->setFuture(QtConcurrent::run(presetWifiName));
        } else apply({});
    };
    const auto schedule = [this, timer, check] {
        const bool active = !m_settings->text(QStringLiteral("preset_wifi")).isEmpty()
            || !m_settings->text(QStringLiteral("preset_mobile")).isEmpty()
            || !m_settings->text(QStringLiteral("preset_other")).isEmpty()
            || m_settings->text(QStringLiteral("preset_ssids")) != QLatin1String("[]");
        if (active) {
            timer->start(10000);
            QTimer::singleShot(1000, this, check);
        } else timer->stop();
    };
    connect(timer, &QTimer::timeout, this, check);
    connect(network, &QNetworkInformation::transportMediumChanged, this, [this, timer, check] {
        if (timer->isActive()) QTimer::singleShot(1000, this, check);
    });
    connect(m_settings.get(), &Settings::changed, this, [schedule](const QString &key) {
        if (key.startsWith(QLatin1String("preset_"))) schedule();
    });
    schedule();
}

QVariantMap AppController::capturePreset(const QString &name) const
{
    const auto *selected = m_repository->selectedProfile();
    if (!selected || name.trimmed().isEmpty() || name.size() > 64) return {};
    const auto *owner = m_routing->store().owner(ConnectionOptions::ownerOf(*selected));
    return {{QStringLiteral("version"), 1}, {QStringLiteral("name"), name.trimmed()},
            {QStringLiteral("server"), selected->id},
            {QStringLiteral("routing"), owner ? owner->selected : QString()},
            {QStringLiteral("enabled"), owner && owner->enabled && !owner->providerDisabled},
            {QStringLiteral("options"), m_settings->connectionSnapshot()}};
}

bool AppController::applyPreset(const QVariantMap &preset, bool validateOnly)
{
    const auto *server = m_repository->data().profile(preset.value(QStringLiteral("server")).toString());
    const auto name = preset.value(QStringLiteral("name")).toString().trimmed();
    if (preset.size() != 6 || !server || name.isEmpty() || name.size() > 64 || preset.value(QStringLiteral("version")).toInt() != 1
        || preset.value(QStringLiteral("routing")).typeId() != QMetaType::QString
        || preset.value(QStringLiteral("enabled")).typeId() != QMetaType::Bool) return false;
    const auto id = server->id;
    const auto ownerId = ConnectionOptions::ownerOf(*server);
    const auto *owner = m_routing->store().owner(ownerId);
    const auto route = preset.value(QStringLiteral("routing")).toString();
    const bool enabled = preset.value(QStringLiteral("enabled")).toBool();
    if ((enabled || !route.isEmpty()) && (!owner || !owner->find(route) || owner->find(route)->notAvailable)) return false;
    const auto values = preset.value(QStringLiteral("options")).toMap();
    if (!m_settings->restoreConnectionSnapshot(values, true)) return false;
    if (validateOnly) return true;
    if (!route.isEmpty()) m_routing->select(ownerId, route);
    if (!m_routing->isJsonOwner(ownerId) && m_routing->store().owner(ownerId)) m_routing->setEnabled(ownerId, enabled);
    m_repository->select(id);
    m_settings->restoreConnectionSnapshot(values);
    m_connection->reconnectIfActive();
    return true;
}

void AppController::setTunnelMode(bool tun, bool systemProxy)
{
    TunnelMode mode{tun ? (systemProxy ? TunnelMode::Mixed : TunnelMode::Tun) : (systemProxy ? TunnelMode::SystemProxy : TunnelMode::ProxyOnly)};
    if (mode == m_options->tunnelMode()) return;
    m_settings->set(QStringLiteral("desktop_tunnel_mode"), mode.name());
    m_connection->reconnectIfActive();
}

void AppController::installService(bool connectAfter)
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would install the service"));
    if (m_service->busy()) return;
    const bool wasUp = m_connection->isUp();
    if (wasUp) m_connection->disconnectNow();
    auto connection = std::make_shared<QMetaObject::Connection>();
    *connection = connect(m_service.get(), &ServiceManager::finished, this, [this, connection, connectAfter, wasUp](bool ok) {
        QObject::disconnect(*connection);
        if (!ok) {
            const QString reason = m_service->lastError();
            return showMessage(reason.isEmpty() ? Lang::t(QStringLiteral("Служба не установлена"), QStringLiteral("The service wasn't installed")) : reason);
        }
        // The service needs a moment to open its pipe.
        auto attempts = std::make_shared<int>(0);
        auto poll = std::make_shared<std::function<void()>>();
        *poll = [this, attempts, poll, connectAfter, wasUp] {
            m_core->pingService(1000, [this, attempts, poll, connectAfter, wasUp](bool reachable) {
                if (!reachable && ++*attempts < 25) return QTimer::singleShot(200, this, [poll] { (*poll)(); });
                *poll = nullptr;
                m_service->refresh();
                if (!reachable) return showMessage(Lang::t(QStringLiteral("Служба установлена, но не отвечает"), QStringLiteral("The service is installed but doesn't answer")));
                m_core->useService(true);
                m_core->setup(AppPaths::coreDir(), [](const QString &) {});
                AppLog::i(QStringLiteral("service installed and reachable"), AppLog::Tag::Service);
                showMessage(Lang::t(QStringLiteral("Служба LimCore установлена"), QStringLiteral("The LimCore service is installed")));
                if (connectAfter || wasUp) m_connection->connectSelected();
            });
        };
        (*poll)();
    });
    m_service->install();
}

void AppController::uninstallService()
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would remove the service"));
    if (m_service->busy()) return;
    if (m_connection->isUp()) m_connection->disconnectNow();
    auto connection = std::make_shared<QMetaObject::Connection>();
    *connection = connect(m_service.get(), &ServiceManager::finished, this, [this, connection](bool ok) {
        QObject::disconnect(*connection);
        if (!ok) return;
        m_core->useService(false);
        m_core->setup(AppPaths::coreDir(), [](const QString &) {});
        if (m_options->tunnelMode().usesTun() && !isAdmin()) setTunnelMode(false, true);
    });
    m_service->uninstall();
}

void AppController::autoConnect()
{
    const AutoConnectType appWide = autoConnectTypeFromName(m_settings->text(QStringLiteral("connect_to")));
    const auto plan = autoConnectPlan(m_repository->data(), m_settings->flag(QStringLiteral("connect_on_open")), appWide);
    if (!plan) return;
    if (!plan->subscriptionId.isEmpty())
        AppLog::i(QStringLiteral("connect on open: subscription preference"), AppLog::Tag::Core);
    switch (plan->type) {
    case AutoConnectType::LastUsed:
        // The last server if it's among the choices, else the first of them.
        if (!plan->ids.contains(m_repository->data().selectedProfileId)) select(plan->ids.first());
        return m_connection->connectSelected();
    case AutoConnectType::Random:
        select(plan->ids[QRandomGenerator::global()->bounded(int(plan->ids.size()))]);
        return m_connection->connectSelected();
    case AutoConnectType::LowestDelay:
        // Every server is measured first.
        return connectFastest(plan->ids, true);
    }
}

QVariantList AppController::geoDownloads() const { return m_routing->downloadList(); }

void AppController::retryGeo(const QString &profileId)
{
    if (const auto owner = m_routing->ownerAndName(profileId)) m_routing->download(owner->first, owner->second);
}

void AppController::dismissGeo(const QString &profileId) { m_routing->dismiss(profileId); }

void AppController::openRoutingProfile(const QString &profileId)
{
    if (const auto owner = m_routing->ownerAndName(profileId)) emit routingOpened(owner->first, owner->second);
}

QString AppController::plaintextReason(const QString &profileId) const
{
    const Profile *p = m_repository->data().profile(profileId);
    return p ? XrayConfigBuilder::plaintextReason(*p) : QString();
}

void AppController::connectFastestExcept(const QString &excludeId)
{
    QStringList ids;
    for (const auto &p : m_repository->data().profiles)
        if (p.id != excludeId) ids << p.id;
    if (ids.isEmpty()) return;
    connectFastest(ids);
}

void AppController::connectFastest(const QStringList &ids, bool onOpen)
{
    m_fastestIds.clear();
    if (ids.isEmpty()) return;
    // Reuse a manual or automatic startup sweep, but keep "try fastest"
    // after a connection failure an explicit fresh test.
    auto requested = ids;
    if (onOpen) requested.removeIf([this](const QString &id) { return m_pings.contains(id); });
    pingProfiles(requested);
    m_fastestIds = ids;
    finishFastest();
}

void AppController::cancelStartupChoice()
{
    m_startupChoiceAllowed = false;
    m_fastestIds.clear();
}

void AppController::finishFastest()
{
    if (m_fastestIds.isEmpty()) return;
    if (m_connection->state() != ConnectionManager::State::Disconnected) return cancelStartupChoice();
    QString best;
    qint64 bestMs = -1;
    for (const auto &id : std::as_const(m_fastestIds)) {
        const auto sample = m_pings.constFind(id);
        if (sample == m_pings.cend()) return cancelStartupChoice();
        const qint64 ms = sample->toLongLong();
        if (ms == -2) return;
        if (ms >= 0 && (bestMs < 0 || ms < bestMs)) {
            bestMs = ms;
            best = id;
        }
    }
    // A blocked test endpoint must not prevent a connection. Stay within the
    // requested group (and never pick a server that was explicitly excluded).
    if (best.isEmpty()) best = m_fastestIds.first();
    m_fastestIds.clear();
    if (!m_repository->data().profile(best)) return;
    select(best);
    AppLog::i(bestMs >= 0 ? QStringLiteral("lowest delay %1 ms").arg(bestMs) : QStringLiteral("no delay result, using first eligible server"), AppLog::Tag::Core);
    m_connection->connectSelected();
}

// ---- One subscription's options ----

QVariantMap AppController::subscriptionInfo(const QString &id) const
{
    const Subscription *s = m_repository->subscription(id);
    if (!s) return {};
    return {
        {QStringLiteral("id"), s->id},
        {QStringLiteral("title"), s->title()},
        {QStringLiteral("customName"), s->customName},
        {QStringLiteral("url"), s->encrypted ? QString() : s->url},
        {QStringLiteral("hideSettings"), s->hideSettings},
        {QStringLiteral("encrypted"), s->encrypted},
        {QStringLiteral("allowInsecure"), s->allowInsecure},
        {QStringLiteral("hwidInCookie"), s->hwidInCookie},
        {QStringLiteral("deviceHwid"), s->deviceHwid},
        {QStringLiteral("deviceOs"), s->deviceOs},
        {QStringLiteral("deviceOsVersion"), s->deviceOsVersion},
        {QStringLiteral("deviceModel"), s->deviceModel},
        {QStringLiteral("autoUpdate"), s->autoUpdate},
        {QStringLiteral("autoUpdateHours"), s->autoUpdateHours},
        {QStringLiteral("updateOnOpen"), s->updateOnOpen},
        {QStringLiteral("pingOnOpen"), s->pingOnOpen},
        {QStringLiteral("sort"), s->sort ? serverSortName(*s->sort) : QString()},
        {QStringLiteral("timeout"), s->requestTimeoutSeconds.value_or(0)},
        {QStringLiteral("sendHwid"), s->hwidRequired || s->sendHwid.value_or(m_settings->flag(QStringLiteral("sub_send_hwid")))},
        {QStringLiteral("hwidRequired"), s->hwidRequired},
        {QStringLiteral("autoConnect"), s->autoConnect},
        {QStringLiteral("autoConnectType"), autoConnectTypeName(s->autoConnectType)},
        {QStringLiteral("notifyUpdates"), notifiesAfterUpdate(*s, m_settings->flag(QStringLiteral("sub_update_notifications")))},
        {QStringLiteral("userAgent"), s->userAgent},
        {QStringLiteral("userAgentByProvider"), s->userAgentByProvider},
        {QStringLiteral("defaultUserAgent"), ProfileRepository::userAgent()},
        // JSON subscriptions route on their own (as in Happ).
        {QStringLiteral("json"), m_routing->isJsonOwner(id)},
    };
}

void AppController::setSubscriptionOption(const QString &id, const QString &key, const QVariant &value)
{
    m_repository->updateSubscription(id, [&](Subscription &s) {
        if (key == QLatin1String("autoUpdate")) s.autoUpdate = value.toBool();
        else if (key == QLatin1String("autoUpdateHours")) s.autoUpdateHours = value.toInt();
        else if (key == QLatin1String("updateOnOpen")) s.updateOnOpen = value.toBool();
        else if (key == QLatin1String("pingOnOpen")) s.pingOnOpen = value.toBool();
        else if (key == QLatin1String("sort")) s.sort = value.toString().isEmpty() ? std::nullopt : serverSortFromName(value.toString());
        else if (key == QLatin1String("timeout")) s.requestTimeoutSeconds = value.toInt() > 0 ? std::optional<int>(value.toInt()) : std::nullopt;
        else if (key == QLatin1String("sendHwid")) { if (!s.hwidRequired) s.sendHwid = value.toBool(); }
        else if (key == QLatin1String("autoConnect")) s.autoConnect = value.toBool();
        else if (key == QLatin1String("autoConnectType")) s.autoConnectType = autoConnectTypeFromName(value.toString());
        else if (key == QLatin1String("notifyUpdates")) s.notifyUpdates = value.toBool();
        else if (key == QLatin1String("userAgent")) { if (!s.userAgentByProvider) s.userAgent = value.toString().trimmed().left(512); }
    });
}

void AppController::setSubscriptionDevice(const QString &id, const QString &hwid, const QString &os, const QString &osVersion, const QString &model)
{
    const DeviceIdentity raw{hwid, os, osVersion, model};
    if (!raw.isValid()) return;
    const auto device = DeviceIdentity{}.overriddenBy(raw);
    m_repository->updateSubscription(id, [&](Subscription &s) {
        s.deviceHwid = device.hwid;
        s.deviceOs = device.os;
        s.deviceOsVersion = device.osVersion;
        s.deviceModel = device.model;
    });
}

void AppController::editSubscription(const QString &id, const QString &title, const QString &url, bool hideSettings, bool encrypted,
                                     bool allowInsecure, bool hwidInCookie)
{
    m_repository->updateSubscription(id, [&](Subscription &s) {
        const QString name = title.trimmed();
        s.customName = name == s.name ? QString() : name.left(127);
        if (!s.encrypted && !url.trimmed().isEmpty()) s.url = url.trimmed();
        // A switch the user turned wins over the provider's hide-settings / hide-url from now on.
        if (hideSettings != s.hideSettings) s.hideSettingsByUser = hideSettings;
        if (encrypted != s.encrypted) s.encryptedByUser = encrypted;
        s.hideSettings = hideSettings;
        s.encrypted = encrypted;
        s.allowInsecure = allowInsecure;
        s.hwidInCookie = hwidInCookie;
    });
}

// ---- Routing profiles ----

namespace {

QVariantMap profileRow(const RoutingManager &routing, const RoutingOwner &owner, const RoutingEntry &e)
{
    return {
        {QStringLiteral("name"), e.profile.name},
        {QStringLiteral("selected"), owner.selected == e.profile.name},
        {QStringLiteral("downloading"), routing.downloading(e.profile.id)},
        {QStringLiteral("error"), e.geoError},
        {QStringLiteral("notAvailable"), e.notAvailable},
    };
}

QVariantList profileRows(const RoutingManager &routing, const RoutingOwner &owner)
{
    QVariantList rows;
    for (const auto &e : owner.profiles) rows << profileRow(routing, owner, e);
    return rows;
}

}  // namespace

QVariantList AppController::routingLibrary() const
{
    QVariantList groups;
    for (const QString &id : m_routing->ownersWithProfiles()) {
        const RoutingOwner *owner = m_routing->store().owner(id);
        groups << QVariantMap{
            {QStringLiteral("ownerId"), id},
            {QStringLiteral("ownerName"), m_routing->ownerName(id)},
            {QStringLiteral("json"), m_routing->isJsonOwner(id)},
            {QStringLiteral("profiles"), profileRows(*m_routing, *owner)},
        };
    }
    return groups;
}

QVariantList AppController::routingOwnerChoices() const
{
    QVariantList list;
    for (const QString &id : m_routing->ownerChoices()) list << QVariantMap{{QStringLiteral("id"), id}, {QStringLiteral("name"), m_routing->ownerName(id)}};
    return list;
}

QVariantMap AppController::routingOwner(const QString &ownerId) const
{
    const RoutingOwner *owner = m_routing->store().owner(ownerId);
    const RoutingOwner empty{ownerId};
    const RoutingOwner &o = owner ? *owner : empty;
    const bool json = m_routing->isJsonOwner(ownerId);
    return {
        {QStringLiteral("id"), ownerId},
        {QStringLiteral("name"), m_routing->ownerName(ownerId)},
        {QStringLiteral("json"), json},
        {QStringLiteral("serverList"), ownerId == RoutingStore::ServerList},
        // A JSON subscription's switch is locked: on, unless its provider turned routing off.
        {QStringLiteral("enabled"), json ? !o.providerDisabled && !o.profiles.isEmpty() : o.enabled && !o.providerDisabled},
        {QStringLiteral("selected"), o.selected},
        {QStringLiteral("ignoreProfile"), o.ignoreProfile},
        {QStringLiteral("providerDisabled"), o.providerDisabled},
        {QStringLiteral("profiles"), profileRows(*m_routing, o)},
    };
}

QVariantMap AppController::routingProfileInfo(const QString &ownerId, const QString &name) const
{
    const RoutingEntry *e = m_routing->entry(ownerId, name);
    if (!e) return {};
    const RoutingProfile &p = e->profile;
    QStringList hosts;
    for (auto it = p.dnsHosts.cbegin(); it != p.dnsHosts.cend(); ++it) hosts << it.key() + QStringLiteral(" → ") + it.value();
    return {
        {QStringLiteral("exists"), true},
        {QStringLiteral("ownerId"), ownerId},
        {QStringLiteral("ownerName"), m_routing->ownerName(ownerId)},
        {QStringLiteral("name"), p.name},
        {QStringLiteral("restricted"), m_routing->isJsonOwner(ownerId)},
        {QStringLiteral("globalProxy"), p.globalProxy},
        {QStringLiteral("routeOrder"), p.routeOrder},
        {QStringLiteral("domainStrategy"), p.domainStrategy},
        {QStringLiteral("fakeDns"), p.fakeDns},
        {QStringLiteral("remoteDnsType"), p.remoteDnsType},
        {QStringLiteral("remoteDnsDomain"), p.remoteDnsDomain},
        {QStringLiteral("remoteDnsIp"), p.remoteDnsIp},
        {QStringLiteral("domesticDnsType"), p.domesticDnsType},
        {QStringLiteral("domesticDnsDomain"), p.domesticDnsDomain},
        {QStringLiteral("domesticDnsIp"), p.domesticDnsIp},
        {QStringLiteral("dnsHosts"), hosts.join(QStringLiteral(", "))},
        {QStringLiteral("geoipUrl"), p.geoipUrl},
        {QStringLiteral("geositeUrl"), p.geositeUrl},
        {QStringLiteral("geoipTime"), double(e->geoip.time)},
        {QStringLiteral("geoipSize"), double(e->geoip.size)},
        {QStringLiteral("geositeTime"), double(e->geosite.time)},
        {QStringLiteral("geositeSize"), double(e->geosite.size)},
        {QStringLiteral("downloading"), m_routing->downloading(p.id)},
        {QStringLiteral("progress"), m_routing->progress(p.id)},
        {QStringLiteral("error"), e->geoError},
        {QStringLiteral("notAvailable"), e->notAvailable},
        {QStringLiteral("hasDefaults"), e->snapshot.has_value()},
    };
}

QString AppController::setRoutingField(const QString &ownerId, const QString &name, const QString &key, const QVariant &value)
{
    return m_routing->setField(ownerId, name, key, value);
}

QString AppController::routingRules(const QString &ownerId, const QString &name, const QString &outbound) const
{
    return m_routing->rulesText(ownerId, name, outbound);
}

void AppController::saveRoutingRules(const QString &ownerId, const QString &name, const QString &outbound, const QString &text)
{
    m_routing->setRulesText(ownerId, name, outbound, text);
}

bool AppController::hasRoutingDefaults(const QString &ownerId, const QString &name) const
{
    const RoutingEntry *e = m_routing->entry(ownerId, name);
    return e && e->snapshot;
}

QString AppController::routingDefaultRules(const QString &ownerId, const QString &name, const QString &outbound) const
{
    return m_routing->defaultRulesText(ownerId, name, outbound).value_or(QString());
}

QString AppController::addLocalNetworks(const QString &text) const
{
    return RoutingProfile::addLocalNetworks(text);
}

uint AppController::requestRoutingTags(const QString &ownerId, const QString &name, const QString &kind)
{
    const uint request = ++m_tagRequest;
    const RoutingEntry *e = m_routing->entry(ownerId, name);
    if (!e) {
        QTimer::singleShot(0, this, [this, request] {
            emit routingTagsReady(request, {}, Lang::t(QStringLiteral("Профиль не найден"), QStringLiteral("The profile is gone")));
        });
        return request;
    }
    const auto id = e->profile.id;
    const QString dir = m_routing->geoDir(id);
    const QString file = dir + (kind == QLatin1String("geoip") ? QStringLiteral("/geoip.dat") : QStringLiteral("/geosite.dat"));
    using Result = QPair<QStringList, QString>;
    auto *watcher = new QFutureWatcher<Result>(this);
    connect(watcher, &QFutureWatcher<Result>::finished, this, [this, request, watcher, file, dir, id] {
        watcher->deleteLater();
        const auto [tags, error] = watcher->result();
        if (!m_routing->store().byId(id) || m_routing->geoDir(id) != dir) {
            emit routingTagsReady(request, {}, Lang::t(QStringLiteral("Профиль изменился. Откройте список заново."),
                                                       QStringLiteral("The profile changed. Open the list again.")));
            return;
        }
        const auto message = error.isEmpty() ? QString() :
            Lang::t(QStringLiteral("Не удалось прочитать %1: %2"), QStringLiteral("Couldn't read %1: %2"))
                .arg(QFileInfo(file).fileName(), error);
        emit routingTagsReady(request, tags, message);
    });
    watcher->setFuture(QtConcurrent::run([file]() -> Result {
        QString error;
        auto tags = GeoData::readFile(file, &error).value_or(QStringList{});
        tags.removeDuplicates();
        std::sort(tags.begin(), tags.end(), [](const QString &a, const QString &b) { return a.compare(b, Qt::CaseInsensitive) < 0; });
        return {tags, error};
    }));
    return request;
}

void AppController::toggleRoutingTag(const QString &ownerId, const QString &name, const QString &outbound, const QString &tag)
{
    m_routing->toggleTag(ownerId, name, outbound, tag);
}

QString AppController::createRoutingProfile(const QString &ownerId, const QString &name)
{
    const QString error = m_routing->create(ownerId, name);
    if (!error.isEmpty()) return error;
    showMessage(Lang::t(QStringLiteral("Профиль успешно добавлен"), QStringLiteral("Profile added")));
    emit routingOpened(ownerId, name.trimmed());
    return {};
}

void AppController::deleteRoutingProfile(const QString &ownerId, const QString &name) { m_routing->remove(ownerId, name); }

void AppController::refreshRoutingGeo(const QString &ownerId, const QString &name) { m_routing->download(ownerId, name); }

namespace {
QString appliesOnRestart() { return Lang::t(QStringLiteral("Выбранные настройки будут применены после перезапуска TUNNEL соединения"), QStringLiteral("The chosen settings apply once the TUNNEL connection restarts")); }
}  // namespace

void AppController::selectRoutingProfile(const QString &ownerId, const QString &name)
{
    const RoutingOwner *owner = m_routing->store().owner(ownerId);
    if (owner && owner->selected == name) return;
    m_routing->select(ownerId, name);
    if (m_connection->isUp()) showMessage(appliesOnRestart());
}

bool AppController::setRoutingEnabled(const QString &ownerId, bool enabled)
{
    if (m_routing->isJsonOwner(ownerId)) {
        showMessage(Lang::t(QStringLiteral("Для JSON-подписок маршрутизацию нельзя включать/выключать вручную"), QStringLiteral("Routing can't be switched by hand for JSON subscriptions")), 2000);
        return false;
    }
    if (!m_routing->setEnabled(ownerId, enabled)) {
        showMessage(Lang::t(QStringLiteral("У вас нет профилей маршрутизации. Пожалуйста, добавьте один, используя меню в правом верхнем углу."),
                            QStringLiteral("You have no routing profiles. Please add one with the menu in the top right corner.")));
        return false;
    }
    if (m_connection->isUp()) showMessage(appliesOnRestart());
    return true;
}

void AppController::setRoutingIgnore(const QString &ownerId, bool ignore) { m_routing->setIgnore(ownerId, ignore); }

QString AppController::exportRoutingProfile(const QString &ownerId, const QString &name, bool asLink) const
{
    const RoutingEntry *e = m_routing->entry(ownerId, name);
    if (!e) return {};
    return asLink ? RoutingProfile::exportLink(e->profile) : RoutingProfile::exportJson(e->profile);
}

void AppController::exportSelectedRouting(const QString &ownerId)
{
    const RoutingOwner *owner = m_routing->store().owner(ownerId);
    const RoutingEntry *e = owner ? owner->selectedEntry() : nullptr;
    if (!e) return showMessage(Lang::t(QStringLiteral("Экспорт невозможен, профиль не выбран"), QStringLiteral("Nothing to export: no profile is selected")));
    copyText(RoutingProfile::exportLink(e->profile));
    showMessage(Lang::t(QStringLiteral("Скопировано в буфер обмена"), QStringLiteral("Copied to the clipboard")));
}

void AppController::importRouting(const QString &text, const QString &ownerId)
{
    const RoutingImport payload = RoutingImport::parse(text);
    if (payload.action == RoutingImport::Action::Off) {
        // From a link the user opened: the owner of the connection's server.
        QString owner = ownerId;
        if (owner.isEmpty()) {
            const Profile *selected = m_repository->selectedProfile();
            owner = selected ? ConnectionOptions::ownerOf(*selected) : RoutingStore::ServerList;
        }
        m_routing->routingOff(owner, RoutingManager::Source::User);
        showMessage(Lang::t(QStringLiteral("Маршрутизация выключена: %1"), QStringLiteral("Routing is off: %1")).arg(m_routing->ownerName(owner)));
        return;
    }
    if (!payload.profile) return showMessage(payload.error);
    m_pendingImport = payload;
    m_pendingCopy.clear();
    if (ownerId.isEmpty()) return emit routingAsked(QStringLiteral("owner"), {{QStringLiteral("purpose"), QStringLiteral("import")}});
    finishRoutingImport(ownerId, false);
}

void AppController::importRoutingQr(const QUrl &file)
{
    const QStringList codes = QrReader::readFile(file.isLocalFile() ? file.toLocalFile() : file.toString());
    if (codes.isEmpty()) return showMessage(Lang::t(QStringLiteral("Не удалось распознать QR-код на изображении"), QStringLiteral("Couldn't read a QR code in the image")));
    importRouting(codes.first());
}

void AppController::chooseRoutingOwner(const QString &ownerId)
{
    if (m_pendingImport) finishRoutingImport(ownerId, false);
}

void AppController::finishRoutingImport(const QString &ownerId, bool replace)
{
    if (!m_pendingImport) return;
    const RoutingManager::Outcome out = m_routing->import(*m_pendingImport, ownerId, RoutingManager::Source::User, replace);
    if (out.needsConfirm) {
        m_pendingOwner = ownerId;
        return emit routingAsked(QStringLiteral("replace"), {});
    }
    const int skipped = m_pendingImport->skippedRules;
    m_pendingImport.reset();
    routingOutcome(out, skipped);
}

void AppController::routingOutcome(const RoutingManager::Outcome &out, int skippedRules)
{
    if (!out.error.isEmpty()) return showMessage(out.error);
    QString text = out.added ? Lang::t(QStringLiteral("Профиль успешно добавлен"), QStringLiteral("Profile added"))
                             : Lang::t(QStringLiteral("Профиль успешно обновлён"), QStringLiteral("Profile updated"));
    // v2RayTun's rules that only name ports, networks or protocols have no place in a profile.
    if (skippedRules > 0) text += Lang::t(QStringLiteral(" (пропущено правил: %1)"), QStringLiteral(" (rules skipped: %1)")).arg(skippedRules);
    showMessage(text);
    emit routingOpened(out.ownerId, out.name);
}

void AppController::confirmRoutingReplace(bool replace)
{
    if (!replace) {
        m_pendingImport.reset();
        m_pendingCopy.clear();
        return;
    }
    if (m_pendingImport) return finishRoutingImport(m_pendingOwner, true);
    if (!m_pendingCopy.isEmpty()) {
        const QVariantMap copy = m_pendingCopy;
        m_pendingCopy.clear();
        routingOutcome(m_routing->copy(copy.value(QStringLiteral("fromOwner")).toString(), copy.value(QStringLiteral("fromName")).toString(),
                                       copy.value(QStringLiteral("toOwner")).toString(), true),
                       0);
    }
}

QVariantList AppController::routingCopySources(const QString &ownerId) const
{
    QVariantList list;
    for (const QString &id : m_routing->ownersWithProfiles()) {
        if (id == ownerId) continue;
        // Damaged profiles and ones whose files haven't arrived can't be copied.
        for (const auto &e : m_routing->store().owner(id)->profiles)
            if (!e.geoError && !e.notAvailable)
                list << QVariantMap{{QStringLiteral("ownerId"), id}, {QStringLiteral("name"), e.profile.name},
                                    {QStringLiteral("label"), m_routing->ownerName(id) + QStringLiteral(" / ") + e.profile.name}};
    }
    return list;
}

void AppController::copyRouting(const QString &fromOwner, const QString &fromName, const QString &toOwner)
{
    const RoutingManager::Outcome out = m_routing->copy(fromOwner, fromName, toOwner, false);
    if (out.needsConfirm) {
        m_pendingImport.reset();
        m_pendingCopy = {{QStringLiteral("fromOwner"), fromOwner}, {QStringLiteral("fromName"), fromName}, {QStringLiteral("toOwner"), toOwner}};
        return emit routingAsked(QStringLiteral("replace"), {});
    }
    routingOutcome(out, 0);
}

void AppController::updateFailedGeo()
{
    m_routing->download(m_failedGeo.value(QStringLiteral("ownerId")).toString(), m_failedGeo.value(QStringLiteral("name")).toString());
}

void AppController::connectWithoutRouting()
{
    m_options->setWithoutRouting(true);
    m_connection->connectSelected();
}

bool AppController::validCidr(const QString &text) const { return validRoute(text); }

QStringList AppController::localAddresses() const
{
    QStringList result;
    for (const QNetworkInterface &i : QNetworkInterface::allInterfaces()) {
        const auto flags = i.flags();
        if (!flags.testFlag(QNetworkInterface::IsUp) || flags.testFlag(QNetworkInterface::IsLoopBack)) continue;
        // Our own and other VPNs' tunnels aren't the LAN.
        if (i.type() == QNetworkInterface::Virtual || i.humanReadableName() == DesktopConfig::TunName) continue;
        for (const QNetworkAddressEntry &e : i.addressEntries())
            if (e.ip().protocol() == QAbstractSocket::IPv4Protocol) result << e.ip().toString();
    }
    return result;
}

// ---- Reset and device ----

void AppController::resetUserData()
{
    m_connection->disconnectNow();
    m_repository->clearProfiles();
    QStringList owners;
    for (const auto &o : m_routing->store().owners) owners << o.id;
    for (const QString &id : owners) m_routing->removeOwner(id);
    m_settings->reset();
    cancelStartupChoice();
    cancelPings();
    m_pingSnapshot.clear();
    m_pingNotifyTimer.stop();
    m_pingSortTimer.stop();
    m_pendingByGroup.clear();
    m_pings.clear();
    ++m_pingRevision;
    emit pingsChanged();
}

void AppController::reconnectNow()
{
    setPendingReconnect(false);
    m_connection->reconnectIfActive();
}

QVariantList AppController::runningProcesses() const
{
    if (!m_testMode) return readRunningProcesses();
    // Headless checks must not depend on programs open in the user's session.
#ifdef Q_OS_WIN
    const auto path = QStringLiteral("C:/Test/Sample.exe");
#else
    const auto path = QStringLiteral("/opt/test/Sample");
#endif
    return {QVariantMap{{QStringLiteral("name"), QFileInfo(path).fileName()},
                        {QStringLiteral("path"), path}, {QStringLiteral("app"), true}}};
}

void AppController::requestRunningProcesses()
{
    if (m_readingProcesses) return;
    if (m_testMode) return emit runningProcessesReady(runningProcesses());
    m_readingProcesses = true;
    auto *watcher = new QFutureWatcher<QVariantList>(this);
    connect(watcher, &QFutureWatcher<QVariantList>::finished, this, [this, watcher] {
        watcher->deleteLater();
        m_readingProcesses = false;
        emit runningProcessesReady(watcher->result());
    });
    // The worker has no dependency on the controller or the lifetime of the page.
    watcher->setFuture(QtConcurrent::run(&AppController::readRunningProcesses));
}

void AppController::requestTunTemplate()
{
    // SelfTest deliberately runs without a service. Its editor still goes through
    // tunCustomProblem and the settings store, just like a real generated template.
    if (m_testMode) return emit tunTemplateReady(QStringLiteral(R"({"inbounds":[{"type":"tun","tag":"tun-in"}]})"), {});
    DesktopConfig::TunProvider tun;
    tun.provider = QStringLiteral("singbox");
    tun.stack = m_settings->text(QStringLiteral("desktop_tun_stack")).toLower();
    const int mtu = m_settings->number(QStringLiteral("vpn_mtu"));
    tun.mtu = mtu > 0 ? mtu : XrayConfigBuilder::TunMtu;
    tun.excludedRoutes = m_settings->text(QStringLiteral("excluded_routes"));
    m_core->tunTemplate(DesktopConfig::withTunProvider(QStringLiteral("{}"), tun, false), [this](const QString &config, const QString &error) {
        emit tunTemplateReady(config, CoreClient::isUnknownMethod(error)
                                          ? Lang::t(QStringLiteral("Обновите службу LimCore: она не знает пользовательскую конфигурацию TUN"),
                                                    QStringLiteral("Update the LimCore service: it doesn't know custom TUN configurations"))
                                          : error);
    });
}

QString AppController::tunCustomProblem(const QString &text) const
{
    QJsonParseError error{};
    const QJsonDocument doc = QJsonDocument::fromJson(text.toUtf8(), &error);
    if (error.error != QJsonParseError::NoError || !doc.isObject())
        return Lang::t(QStringLiteral("Это не JSON-объект: %1"), QStringLiteral("Not a JSON object: %1")).arg(error.errorString());
    const QJsonArray inbounds = doc.object().value(QStringLiteral("inbounds")).toArray();
    if (inbounds.size() != 1 || inbounds.first().toObject().value(QStringLiteral("type")).toString() != QLatin1String("tun"))
        return Lang::t(QStringLiteral("Нужен ровно один вход (inbounds) — типа tun"), QStringLiteral("Exactly one inbound, of type tun"));
    if (doc.object().contains(QStringLiteral("experimental")))
        return Lang::t(QStringLiteral("Раздел experimental не поддерживается"), QStringLiteral("The experimental section isn't supported"));
    return {};
}

void AppController::setPendingReconnect(bool pending)
{
    if (pending == m_pendingReconnect) return;
    m_pendingReconnect = pending;
    emit pendingReconnectChanged();
}

void AppController::resetSettings()
{
    m_settings->reset(true);
    m_connection->reconnectIfActive();
}

void AppController::resetTunnel()
{
    if (m_testMode) return;
    m_connection->resetTunnel([this](bool ok) {
        showMessage(ok ? Lang::t(QStringLiteral("Туннель сброшен"), QStringLiteral("Tunnel reset"))
                       : Lang::t(QStringLiteral("Не удалось сбросить туннель"), QStringLiteral("Couldn’t reset the tunnel")));
    });
}

void AppController::resetTraffic() { m_traffic->reset(); }

void AppController::resetService()
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would reset the service"));
    if (m_service->busy()) return;
    m_connection->disconnectNow();
    auto connection = std::make_shared<QMetaObject::Connection>();
    *connection = connect(m_service.get(), &ServiceManager::resetFinished, this, [this, connection](ServiceManager::ResetOutcome outcome) {
        QObject::disconnect(*connection);
        using O = ServiceManager::ResetOutcome;
        switch (outcome) {
        case O::Done: return showMessage(Lang::t(QStringLiteral("Служба сброшена"), QStringLiteral("The service is reset")));
        case O::Forced:
            return showMessage(Lang::t(QStringLiteral("Служба сброшена (не отвечала, пришлось остановить принудительно)"),
                                       QStringLiteral("The service is reset (it didn't answer and had to be stopped by force)")), 6000);
        case O::Refused:
            return showMessage(Lang::t(QStringLiteral("Разрешение не получено, служба не перезапущена"), QStringLiteral("No permission given; the service wasn't restarted")), 6000);
        case O::Failed: {
            const QString why = m_service->lastError();
            return showMessage(Lang::t(QStringLiteral("Не удалось сбросить службу"), QStringLiteral("Couldn't reset the service")) + (why.isEmpty() ? QString() : QStringLiteral(": ") + why), 6000);
        }
        }
    });
    m_service->reset();
}

void AppController::setDevice(const QString &hwid, const QString &os, const QString &osVersion, const QString &model)
{
    const DeviceIdentity raw{hwid, os, osVersion, model};
    if (!raw.isValid()) return;
    const auto device = DeviceIdentity{}.overriddenBy(raw);
    m_settings->set(QStringLiteral("device_hwid"), device.hwid);
    m_settings->set(QStringLiteral("device_os"), device.os);
    m_settings->set(QStringLiteral("device_os_version"), device.osVersion);
    m_settings->set(QStringLiteral("device_model"), device.model);
}

QString AppController::randomHwid() const { return DeviceIdentity::randomHwid(); }
int AppController::invalidDevicePosition(const QString &value) const { return DeviceIdentity::invalidPosition(value); }
QString AppController::normalizedDeviceValue(const QString &value) const { return DeviceIdentity::normalizeValue(value); }

// ---- Desktop helpers ----

QString AppController::clipboardText() const
{
    if (m_testMode) return m_testClipboard;
    const QClipboard *clipboard = QGuiApplication::clipboard();
    const QString text = clipboard->text();
    if (!text.trimmed().isEmpty()) return text;
    // A screenshot of a QR code (Win+Shift+S) instead of text.
    const QMimeData *mime = clipboard->mimeData();
    if (mime && mime->hasImage()) return QrReader::read(clipboard->image()).join(QLatin1Char('\n'));
    return text;
}

QString AppController::importFile(const QUrl &file)
{
    const QString path = file.isLocalFile() ? file.toLocalFile() : file.toString();
    const auto text = ImportFiles::text(path);
    if (!text) return qrFromFile(file);
    if (text->trimmed().isEmpty()) showMessage(Lang::t(QStringLiteral("Файл пуст или слишком большой"), QStringLiteral("The file is empty or too large")));
    return *text;
}

QString AppController::qrFromFile(const QUrl &file)
{
    const QStringList codes = QrReader::readFile(file.isLocalFile() ? file.toLocalFile() : file.toString());
    if (codes.isEmpty()) showMessage(Lang::t(QStringLiteral("QR-код на картинке не найден"), QStringLiteral("No QR code found in the picture")));
    return codes.join(QLatin1Char('\n'));
}

void AppController::copyText(const QString &text)
{
    if (m_testMode) m_testClipboard = text;
    else QGuiApplication::clipboard()->setText(text);
}

void AppController::checkUpdates()
{
    if (!m_testMode) m_updater->check();
}

void AppController::openUrl(const QString &url)
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would open ") + url);
    QDesktopServices::openUrl(QUrl(url));
}

void AppController::openDefaultApps()
{
#ifdef Q_OS_WIN
    // Windows 11 can open this app's page directly. Older versions show the default apps list.
    const QString key = QStringLiteral("Software\\RegisteredApplications");
    const QString name = QStringLiteral("LimCore");
    QString url = QStringLiteral("ms-settings:defaultapps");
    if (WindowsSystem::readString(true, key, name)) url += QStringLiteral("?registeredAppMachine=LimCore");
    else if (WindowsSystem::readString(false, key, name)) url += QStringLiteral("?registeredAppUser=LimCore");
    openUrl(url);
#endif
}

QString AppController::readLog(const QString &which) const
{
    const QString logs = m_core->logsDir();
    if (which == QLatin1String("app")) return AppLog::instance().text();
    if (which == QLatin1String("core")) return tail(logs + QStringLiteral("/xray-error.log"), 256 * 1024);
    if (which == QLatin1String("access")) return tail(logs + QStringLiteral("/xray-access.log"), 256 * 1024);
    if (which == QLatin1String("service")) return tail(AppPaths::serviceLogsDir() + QStringLiteral("/service.log"), 256 * 1024);
    if (which == QLatin1String("console")) return tail(AppPaths::logsDir() + QStringLiteral("/core-console.log"), 256 * 1024);
    return {};
}

void AppController::clearLogs()
{
    AppLog::instance().clear();
    for (const char *name : {"xray-error.log", "xray-access.log"}) QFile(m_core->logsDir() + QLatin1Char('/') + QLatin1String(name)).resize(0);
}

QString AppController::reportSummary(bool includeNames) const
{
    const auto &s = *m_settings;
    const StoredData &data = m_repository->data();
    QStringList lines;
    lines << QStringLiteral("LimCore %1, Xray %2, Qt %3").arg(version(), m_core->xrayVersion(), QString::fromLatin1(qVersion()));
#ifdef Q_OS_WIN
    lines << QStringLiteral("Windows %1, %2").arg(WindowsSystem::osVersion(), QSysInfo::currentCpuArchitecture());
#else
    lines << QStringLiteral("%1, %2, %3%4").arg(WindowsSystem::prettyOsName(), WindowsSystem::osVersion(), QSysInfo::currentCpuArchitecture(),
                                               WindowsSystem::steamDeck() ? QStringLiteral(", Steam Deck") : QString())
                 + (WindowsSystem::gameMode() ? QStringLiteral(", Game Mode") : QString());
#endif
    lines << QStringLiteral("Administrator: %1, installed build: %2").arg(isAdmin()).arg(isPackaged());
    lines << QStringLiteral("Service: %1, core via service: %2").arg(int(m_service->state())).arg(m_core->viaService());
    lines << QStringLiteral("Connection: %1 %2 %3").arg(int(m_connection->state())).arg(m_connection->modeName(), m_connection->error());
    lines << QStringLiteral("Mode: %1, IP: %2, MTU: %3, DNS: %4")
                 .arg(s.text(QStringLiteral("desktop_tunnel_mode")), s.text(QStringLiteral("ip_mode")))
                 .arg(s.number(QStringLiteral("vpn_mtu")))
                 .arg(s.text(QStringLiteral("vpn_dns")));
    lines << QStringLiteral("Sniffing: %1, local DNS: %2, fragmentation: %3, mux: %4")
                 .arg(s.flag(QStringLiteral("sniffing")))
                 .arg(s.flag(QStringLiteral("local_dns")))
                 .arg(s.flag(QStringLiteral("fragment_enabled")))
                 .arg(s.flag(QStringLiteral("mux")));
    lines << QStringLiteral("Local SOCKS: %1 :%2 %3, HTTP: %4 :%5 %6")
                 .arg(s.flag(QStringLiteral("local_proxy")))
                 .arg(s.number(QStringLiteral("local_socks_port")))
                 .arg(s.text(QStringLiteral("socks_auth")))
                 .arg(s.flag(QStringLiteral("local_http")))
                 .arg(s.number(QStringLiteral("local_http_port")))
                 .arg(s.text(QStringLiteral("http_auth")));
    const QString routing = activeRoutingName();
    lines << QStringLiteral("Routing profile: %1, excluded routes: %2")
                 .arg(routing.isEmpty() ? QStringLiteral("none") : includeNames ? routing : QStringLiteral("active"))
                 .arg(s.text(QStringLiteral("excluded_routes")).split(QLatin1Char('\n'), Qt::SkipEmptyParts).size());
    lines << QStringLiteral("Ping: %1 %2, timeout %3 s").arg(s.text(QStringLiteral("ping_type")), s.text(QStringLiteral("ping_mode"))).arg(s.number(QStringLiteral("ping_timeout")));
    lines << QStringLiteral("Subscriptions: %1, servers: %2").arg(data.subscriptions.size()).arg(data.profiles.size());
    if (!includeNames) {
        int pending = 0;
        for (const auto n : m_pendingByGroup) pending += n;
        lines << QStringLiteral("subscriptions=%1 servers=%2 pingPending=%3").arg(data.subscriptions.size()).arg(data.profiles.size()).arg(pending);
        lines << QStringLiteral("Per-app mode=%1 driver=%2 selectedApps=%3")
                     .arg(s.text(QStringLiteral("per_app_mode"))).arg(s.flag(QStringLiteral("per_app_driver")))
                     .arg(s.list(QStringLiteral("per_app_packages")).size());
        return lines.join(QLatin1Char('\n'));
    }
    QHash<QString, int> counts;
    for (const auto &profile : data.profiles) ++counts[profile.subscriptionId];
    for (const auto &sub : data.subscriptions) {
        const int count = counts.value(sub.id);
        const QString updated = sub.updatedAt > 0 ? QDateTime::fromMSecsSinceEpoch(sub.updatedAt).toString(QStringLiteral("dd.MM.yyyy HH:mm")) : QStringLiteral("never");
        lines << QStringLiteral("  - %1: %2 servers, updated %3").arg(sub.title()).arg(count).arg(updated);
    }
    return lines.join(QLatin1Char('\n')) + QLatin1Char('\n');
}

QSet<QString> AppController::deviceIds() const
{
    QSet<QString> result;
    const auto add = [&](const QString &value) { if (value.size() >= 6) result.insert(value); };
    add(m_realDevice.hwid);
    add(m_settings->text(QStringLiteral("device_hwid")));
    for (const auto &sub : m_repository->data().subscriptions) add(sub.deviceHwid);
    return result;
}

static QString removeDeviceIds(QString text, const QSet<QString> &ids)
{
    for (const auto &hwid : ids) text.replace(hwid, QStringLiteral("<hwid>"), Qt::CaseInsensitive);
    return text;
}

QString AppController::withoutHwid(QString text) const
{
    return removeDeviceIds(std::move(text), deviceIds());
}

QString AppController::telemetryMode() const
{
    return m_options->tunnelMode().name();
}

void AppController::pingTelemetry()
{
    m_telemetry->pingIfDue(telemetryMode());
}

void AppController::sendCrashReport(bool always)
{
    if (always) m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("ALWAYS"));
    // The previous run's app.log ends where it crashed; this run's lines are at the very end.
    m_telemetry->reportCrash(m_pendingCrash, withoutHwid(tail(AppPaths::logsDir() + QStringLiteral("/app.log"), 48 * 1024)), QStringLiteral("native"), true);
    declineCrashReport();
}

void AppController::declineCrashReport()
{
    m_pendingCrash.clear();
    emit crashPendingChanged();
}

void AppController::offerCpuReport(const QString &report)
{
    if (m_testMode) return;
    const QString reports = m_settings->text(QStringLiteral("telemetry_errors"));
    if (reports == QLatin1String("NEVER")) return;
    // Both may come before the user answers: one dialog sends them together.
    m_pendingCpuReport = m_pendingCpuReport.isEmpty() ? report : m_pendingCpuReport + QLatin1Char('\n') + report;
    if (reports == QLatin1String("ALWAYS")) sendCpuReport(false);
    else emit cpuReportPendingChanged();
}

void AppController::watchFrames(QWindow *window)
{
    if (auto *quick = qobject_cast<QQuickWindow *>(window); quick && !m_testMode) {
        // frameSwapped runs on the render thread. Only touch the shared atomic counters here.
        connect(quick, &QQuickWindow::frameSwapped, this,
                [frames = m_cpuWatch.frames] { frames->swapped(); }, Qt::DirectConnection);
    }
}

QString AppController::appCpuReport(double cores) const
{
    // The first line names the program and nothing else: the error reports are grouped by it.
    QStringList lines{QStringLiteral("high CPU in LimCore"),
                      QStringLiteral("LimCore used %1 cores (of %2) for a minute").arg(cores, 0, 'f', 2).arg(QThread::idealThreadCount())};
    if (cores > 0) lines << m_cpuWatch.details();
    static const char *apis[] = {"unknown", "software", "openvg", "opengl", "direct3d11", "vulkan", "metal", "null", "direct3d12"};
    // What the window really draws with: QQuickWindow::graphicsApi() names the default one even when the CPU draws.
    int api = int(QQuickWindow::graphicsApi());
    for (QWindow *window : QGuiApplication::topLevelWindows())
        if (auto *quick = qobject_cast<QQuickWindow *>(window); quick && quick->isVisible() && quick->rendererInterface())
            api = int(quick->rendererInterface()->graphicsApi());
    lines << QStringLiteral("LimCore %1, Qt %2, %3, graphics %4, platform %5, UI scale %6")
                 .arg(QCoreApplication::applicationVersion(), QString::fromLatin1(qVersion()), QSysInfo::prettyProductName(),
                      QString::fromLatin1(api >= 0 && api < int(std::size(apis)) ? apis[api] : "other"), QGuiApplication::platformName(),
                      m_settings->text(QStringLiteral("desktop_ui_scale")));
#ifdef Q_OS_WIN
    lines << QStringLiteral("graphics adapter: %1%2").arg(WindowsSystem::graphicsAdapter(),
                                                          WindowsSystem::softwareGraphics() ? QStringLiteral(" (CPU)") : QString());
#endif
    static const char *visibility[] = {"hidden", "auto", "windowed", "minimized", "maximized", "fullscreen"};
    QStringList windows;
    for (QWindow *window : QGuiApplication::topLevelWindows()) {
        if (!window->isVisible()) continue;
        const int v = int(window->visibility());
        windows << QStringLiteral("%1 %2x%3 %4%5")
                       .arg(QString::fromLatin1(window->metaObject()->className()))
                       .arg(window->width()).arg(window->height())
                       .arg(QString::fromLatin1(v >= 0 && v < int(std::size(visibility)) ? visibility[v] : "?"),
                            window->isActive() ? QStringLiteral(" active") : QString());
    }
    lines << QStringLiteral("visible windows: %1").arg(windows.isEmpty() ? QStringLiteral("none (tray only)") : windows.join(QStringLiteral(", ")));
    const auto screens = QGuiApplication::screens();
    QStringList screenList;
    for (QScreen *screen : screens)
        screenList << QStringLiteral("%1x%2@%3 x%4").arg(screen->size().width()).arg(screen->size().height())
                          .arg(qRound(screen->refreshRate())).arg(screen->devicePixelRatio());
    lines << QStringLiteral("screens: %1").arg(screenList.join(QStringLiteral(", ")));
    static const char *states[] = {"disconnected", "connecting", "connected", "disconnecting"};
    lines << QStringLiteral("connection %1, mode %2, servers %3, running %4 min")
                 .arg(QString::fromLatin1(states[int(m_connection->state()) & 3]), telemetryMode())
                 .arg(m_servers->rowCount())
                 .arg((QDateTime::currentMSecsSinceEpoch() - m_startedMs) / 60'000);
    return lines.join(QLatin1Char('\n')) + QLatin1Char('\n');
}

void AppController::sendCpuReport(bool always)
{
    if (always) m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("ALWAYS"));
    if (m_pendingCpuReport.isEmpty()) return;
    // A report carries about 3 KB of log (Telemetry EventLog): the app's own lines when it was the
    // busy one, else the service's last lines, then the core's.
    const QString log = m_pendingCpuReport.startsWith(QLatin1String("high CPU in LimCore\n"))
                            ? QStringLiteral("== app\n") + readLog(QStringLiteral("app")).right(3'000)
                            : QStringLiteral("== service\n") + readLog(QStringLiteral("service")).right(1'000)
                                  + QStringLiteral("\n== core\n") + readLog(QStringLiteral("core")).right(2'000);
    m_telemetry->reportCrash(m_pendingCpuReport, withoutHwid(log), QStringLiteral("high-cpu"), true);
    declineCpuReport();
}

void AppController::declineCpuReport()
{
    m_pendingCpuReport.clear();
    emit cpuReportPendingChanged();
}

bool AppController::sendLogs(const QString &note, const QString &extra)
{
    if (m_logTask) return false;
    if (m_testMode) {
        emit logsSent(QStringLiteral("TEST-CODE"), {});
        return true;
    }
    if (!m_telemetry->enabled()) {
        emit logsSent({}, QStringLiteral("telemetry is not configured in this build"));
        return true;
    }
    auto task = std::make_shared<Telemetry::ReportTask>();
    m_logTask = task;
    task->progress = [this](int sent, int total) { emit logsProgress(sent, total); };
    auto done = [this, task](const QString &code, const QString &error) {
        if (m_logTask != task) return;
        m_logTask.reset();
        if (!code.isEmpty()) AppLog::i(QStringLiteral("diagnostic report delivered"));
        else AppLog::e(QStringLiteral("diagnostic report failed: ") + error);
        emit logsSent(code, error);
    };
    // Only the UI state is captured here. The worker takes its own bounded
    // snapshot of each file, even when the core is appending to a busy log.
    QMap<QString, QString> logs;
    logs.insert(QStringLiteral("summary"), reportSummary(false));
    logs.insert(QStringLiteral("runtime.log"), appCpuReport(0).section(QLatin1Char('\n'), 2));
    logs.insert(QStringLiteral("crash.log"), m_pendingCrash);
    logs.insert(QStringLiteral("cpu.log"), m_pendingCpuReport);
    if (!extra.isEmpty()) logs.insert(QStringLiteral("plugin.log"), extra);
    const auto appDir = AppPaths::logsDir();
    const auto coreDir = m_core->logsDir();
    const QMap<QString, QString> files{
        {QStringLiteral("app.log"), appDir + QStringLiteral("/app.log")},
        {QStringLiteral("xray-error.log"), coreDir + QStringLiteral("/xray-error.log")},
        {QStringLiteral("service.log"), AppPaths::serviceLogsDir() + QStringLiteral("/service.log")},
        {QStringLiteral("core-console.log"), appDir + QStringLiteral("/core-console.log")},
        {QStringLiteral("xray-access.log"), coreDir + QStringLiteral("/xray-access.log")},
    };
    logs.insert(QStringLiteral("app.log"), readLog(QStringLiteral("app")));
    m_telemetry->sendDiagnostic(logs, note, done, task, files, deviceIds());
    return true;
}

void AppController::cancelSendLogs()
{
    auto task = std::move(m_logTask);
    if (!task) return;
    task->cancel();
    emit logsSent({}, QStringLiteral("cancelled"));
}

void AppController::reportPluginError(const QString &message, const QString &stack, const QString &log)
{
    if (m_testMode) return;
    m_telemetry->reportCrash(message.left(500) + QLatin1Char('\n') + stack, withoutHwid(log), QStringLiteral("decky-plugin"), false);
}

void AppController::createReport()
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would create a report"));
    // Export full files, without the viewer's tail limits or level filters.
    QString dir = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation);
    if (dir.isEmpty() || !QFileInfo(dir).isDir()) dir = AppPaths::dataDir();
    const QString path = dir + QStringLiteral("/LimCore-report-") + QDateTime::currentDateTime().toString(QStringLiteral("yyyyMMdd-HHmmss")) + QStringLiteral(".zip");
    QString error;
    if (!writeLogArchive(path, reportSummary(), {{QStringLiteral("app"), AppPaths::logsDir()},
                                               {QStringLiteral("service"), AppPaths::serviceLogsDir()}}, &error))
        return showMessage(Lang::t(QStringLiteral("Отчёт не сохранён: %1"), QStringLiteral("The report wasn't saved: %1")).arg(error));
    AppLog::i(QStringLiteral("report saved: ") + QDir::toNativeSeparators(path));
    showMessage(Lang::t(QStringLiteral("Отчёт сохранён: %1"), QStringLiteral("Report saved: %1")).arg(QFileInfo(path).fileName()));
#ifdef Q_OS_WIN
    QProcess::startDetached(QStringLiteral("explorer.exe"), {QStringLiteral("/select,"), QDir::toNativeSeparators(path)});
#else
    revealFile(path);
#endif
}

#ifdef Q_OS_WIN
namespace {

BOOL CALLBACK collectWindowOwner(HWND window, LPARAM list)
{
    // Visible top-level windows with a title: what a person sees as an app.
    if (!IsWindowVisible(window) || GetWindow(window, GW_OWNER) || GetWindowTextLengthW(window) == 0) return TRUE;
    DWORD pid = 0;
    GetWindowThreadProcessId(window, &pid);
    reinterpret_cast<QSet<DWORD> *>(list)->insert(pid);
    return TRUE;
}

}  // namespace

QVariantList AppController::readRunningProcesses()
{
    QSet<DWORD> withWindows;
    EnumWindows(collectWindowOwner, reinterpret_cast<LPARAM>(&withWindows));
    QMap<QString, QVariantMap> byPath;
    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snapshot == INVALID_HANDLE_VALUE) return {};
    PROCESSENTRY32W entry{};
    entry.dwSize = sizeof(entry);
    for (BOOL ok = Process32FirstW(snapshot, &entry); ok; ok = Process32NextW(snapshot, &entry)) {
        const QString name = QString::fromWCharArray(entry.szExeFile);
        if (!name.endsWith(QLatin1String(".exe"), Qt::CaseInsensitive)) continue;
        QString path;
        if (HANDLE process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, entry.th32ProcessID)) {
            wchar_t buffer[MAX_PATH * 2];
            DWORD size = DWORD(std::size(buffer));
            if (QueryFullProcessImageNameW(process, 0, buffer, &size)) path = QDir::fromNativeSeparators(QString::fromWCharArray(buffer, int(size)));
            CloseHandle(process);
        }
        const QString key = path.isEmpty() ? name.toLower() : path.toLower();
        QVariantMap &item = byPath[key];
        const bool app = withWindows.contains(entry.th32ProcessID) || item.value(QStringLiteral("app")).toBool();
        item = {{QStringLiteral("name"), name}, {QStringLiteral("path"), path}, {QStringLiteral("app"), app}};
    }
    CloseHandle(snapshot);
    QVariantList list;
    for (const auto &item : std::as_const(byPath)) list << item;
    std::sort(list.begin(), list.end(), [](const QVariant &a, const QVariant &b) {
        return a.toMap().value(QStringLiteral("name")).toString().compare(b.toMap().value(QStringLiteral("name")).toString(), Qt::CaseInsensitive) < 0;
    });
    return list;
}

void AppController::setDarkTitleBar(QWindow *window, bool dark)
{
    if (!window) return;
    const BOOL value = dark;
    DwmSetWindowAttribute(reinterpret_cast<HWND>(window->winId()), 20 /* DWMWA_USE_IMMERSIVE_DARK_MODE */, &value, sizeof(value));
}

void AppController::grabWindow(QWindow *window, const QString &path)
{
    if (auto *quick = qobject_cast<QQuickWindow *>(window)) quick->grabWindow().save(path);
}

bool AppController::systemDark() const
{
    return WindowsSystem::readInt(false, QStringLiteral("Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize"), QStringLiteral("AppsUseLightTheme"))
               .value_or(1) == 0;
}

QString AppController::systemAccent() const
{
    // DWM keeps it as 0xAABBGGRR.
    const auto value = WindowsSystem::readInt(false, QStringLiteral("Software\\Microsoft\\Windows\\DWM"), QStringLiteral("AccentColor"));
    if (!value) return {};
    const quint32 abgr = static_cast<quint32>(*value);
    return QColor(abgr & 0xff, (abgr >> 8) & 0xff, (abgr >> 16) & 0xff).name(QColor::HexRgb).toUpper();
}

bool AppController::gameMode() const { return false; }
bool AppController::steamDeck() const { return false; }
void AppController::showKeyboard() {}

#endif  // Q_OS_WIN (Linux: ../linux/src/AppControllerLinux.cpp)

QString AppController::fileName(const QUrl &url) const { return QFileInfo(url.toLocalFile()).fileName(); }

QString AppController::filePath(const QUrl &url) const { return QDir::fromNativeSeparators(url.toLocalFile()); }

}  // namespace limcore
