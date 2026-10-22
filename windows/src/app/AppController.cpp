#include "app/AppController.h"

#include "core/AppPaths.h"
#include "core/CrashGuard.h"
#include "core/LogArchive.h"
#include "core/Lang.h"
#include "core/QrReader.h"
#include "data/DeepLink.h"
#include "parser/ShareLinkParser.h"
#include "parser/ShareUrl.h"
#include "system/SystemProxy.h"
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

QString hostOf(const QString &url) { return url.section(QLatin1String("://"), 1).section(QLatin1Char('/'), 0, 0); }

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
    m_realDevice = {ProfileRepository::hwidOf(WindowsSystem::machineId()), WindowsSystem::osName(), WindowsSystem::osVersion(), WindowsSystem::model()};
    m_repository = std::make_unique<ProfileRepository>(data + QStringLiteral("/profiles.json"), m_realDevice);
    m_options = std::make_unique<ConnectionOptions>(*m_settings, *m_repository);
    m_core = std::make_unique<CoreClient>();
    m_service = std::make_unique<ServiceManager>(m_core.get());
    m_connection = std::make_unique<ConnectionManager>(*m_settings, *m_repository, *m_options, *m_traffic, *m_core);
    m_pinger = std::make_unique<Pinger>(*m_settings, *m_options, *m_core);
    m_updater = std::make_unique<Updater>();
    m_promo = std::make_unique<Promo>(data + QStringLiteral("/promo"));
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
    m_options->onRoutingProfileChanged = [this](const RoutingProfile &p) {
        AppLog::i(QStringLiteral("routing profile %1 updated").arg(p.name), AppLog::Tag::Subscription);
        if (p.hasGeoFiles()) QMetaObject::invokeMethod(this, [this, id = p.id] { downloadGeo(id); }, Qt::QueuedConnection);
    };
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
    m_servers->ping = [this](const QString &id) { return m_pings.contains(id) ? m_pings.value(id).toLongLong() : qint64(-1); };

    connect(m_repository.get(), &ProfileRepository::dataChanged, this, [this] {
        emit selectionChanged();
        emit hasDataChanged();
    });
    connect(m_repository.get(), &ProfileRepository::refreshingChanged, this, &AppController::refreshingChanged);
    connect(m_repository.get(), &ProfileRepository::serverClock, this, &AppController::onServerClock);
    connect(m_service.get(), &ServiceManager::busyChanged, this, &AppController::serviceBusyChanged);
    connect(m_traffic.get(), &TrafficStats::changed, this, &AppController::trafficSummaryChanged);
    // Like Happ, a DPI bypass (zapret, GoodbyeDPI) is pointed out on opening the app and on
    // connecting, and can be stopped: its resent packets miss the VPN's binding and loop through
    // the tunnel (on a Steam Deck zapret took the whole network down). The core finds it, see
    // interceptors.go.
    connect(m_connection.get(), &ConnectionManager::statusChanged, this, [this] {
        const bool connected = m_connection->state() == ConnectionManager::State::Connected;
        if (connected && !m_wasConnected && !m_testMode) checkInterceptors();
        m_wasConnected = connected;
    });
    // Updates are not optional: a new version found (on start, every hour or by hand) is
    // downloaded and installed right away. A connection that was up comes back after it.
    connect(m_updater.get(), &Updater::changed, this, [this] {
        if (m_updater->state() == QLatin1String("available") && !m_testMode && !m_headless && m_updater->installsByItself()) m_updater->install();
    });
    connect(m_updater.get(), &Updater::quitRequested, this, [this] {
        m_settings->set(QStringLiteral("resume_after_update"), m_connection->isUp());
        quit();
    });
    connect(m_settings.get(), &Settings::changed, this,
            [this, previousPerAppMode = m_settings->text(QStringLiteral("per_app_mode"))](const QString &key) mutable {
        if (key == QLatin1String("routing")) emit routingChanged();
        if (key == QLatin1String("language")) Lang::setRussian(Lang::russianFor(m_settings->text(key)));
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
        // Routing profiles reconnect on their own, only when the active one changes.
        static const QSet<QString> restartKeys{
            QStringLiteral("dns_through_vpn"),
            QStringLiteral("desktop_tunnel_mode"), QStringLiteral("desktop_bypass_local"), QStringLiteral("desktop_proxy_exceptions"),
            QStringLiteral("desktop_tun_dns"), QStringLiteral("desktop_tun_provider"), QStringLiteral("desktop_tun_stack"), QStringLiteral("local_dns"), QStringLiteral("local_dns_port"), QStringLiteral("dns_from_json"),
            QStringLiteral("sniffing"), QStringLiteral("torrent_bypass"), QStringLiteral("resolve_server"), QStringLiteral("resolve_dns_domain"), QStringLiteral("resolve_dns_ip"),
            QStringLiteral("core_log_level"), QStringLiteral("per_app_mode"), QStringLiteral("per_app_packages"), QStringLiteral("per_app_driver"), QStringLiteral("ip_mode"),
            QStringLiteral("vpn_mtu"), QStringLiteral("vpn_dns"), QStringLiteral("excluded_routes"), QStringLiteral("local_proxy"),
            QStringLiteral("local_socks_port"), QStringLiteral("socks_auth"), QStringLiteral("local_proxy_user"), QStringLiteral("local_proxy_password"),
            QStringLiteral("local_http"), QStringLiteral("local_http_port"), QStringLiteral("http_auth"), QStringLiteral("http_user"),
            QStringLiteral("http_password"), QStringLiteral("allow_lan"),
        };
        if (restartKeys.contains(key) || key.startsWith(QLatin1String("fragment_")) || key.startsWith(QLatin1String("noise_"))
            || key.startsWith(QLatin1String("mux")) || key.startsWith(QLatin1String("byedpi")))
            m_connection->reconnectIfActive();
    });

    // Telemetry: a failed connection is counted (anonymous classes) and, if allowed, reported with the logs' tail.
    connect(m_connection.get(), &ConnectionManager::connectFailed, this, [this](const QString &error, const QString &mode) {
        if (m_testMode) return;
        m_telemetry->countError(error);
        const QString log = readLog(QStringLiteral("app")).right(16 * 1024) + QStringLiteral("\n== core\n") + readLog(QStringLiteral("core")).right(32 * 1024);
        m_telemetry->reportError(QStringLiteral("[%1] %2").arg(mode, error), withoutHwid(log), Telemetry::classify(error));
    });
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
    m_pingSortTimer.setSingleShot(true);
    m_pingSortTimer.setInterval(400);
    connect(&m_pingSortTimer, &QTimer::timeout, m_servers.get(), &ServerListModel::rebuild);
}

AppController::~AppController() = default;

bool AppController::isAdmin() const { return WindowsSystem::isAdmin(); }
bool AppController::isPackaged() const { return WindowsSystem::isPackaged(); }

void AppController::start()
{
    AppLog::i(QStringLiteral("LimCore %1, %2, Qt %3").arg(version(), isAdmin() ? QStringLiteral("administrator") : QStringLiteral("user"), QString::fromLatin1(qVersion())),
              AppLog::Tag::Init);
    AppLog::i(QStringLiteral("HWID: ") + m_realDevice.hwid, AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Device_OS: ") + m_realDevice.os, AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Ver_OS: ") + m_realDevice.osVersion, AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Device_model: ") + m_realDevice.model, AppLog::Tag::Init);
    AppLog::i(QStringLiteral("X_Device_Locale: ") + QLocale::territoryToCode(QLocale::system().territory()), AppLog::Tag::Init);
    AppLog::i(QStringLiteral("data folder: ") + QDir::toNativeSeparators(AppPaths::dataDir()), AppLog::Tag::Init);
    AppLog::i(QStringLiteral("loaded %1 subscriptions, %2 servers").arg(m_repository->data().subscriptions.size()).arg(m_repository->data().profiles.size()),
              AppLog::Tag::Subscription);
    // Left over from a crash while connected: give the user their proxy settings back.
    if (SystemProxy::hasStaleBackup()) SystemProxy::restore();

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
                    updateOnStart();
                    if (!m_testMode) checkInterceptors();
                    if (m_settings->flag(QStringLiteral("ping_on_open"))) pingAll();
                    const bool resume = m_settings->flag(QStringLiteral("resume_after_update"));
                    m_settings->set(QStringLiteral("resume_after_update"), false);
                    const bool reconnect = resume || (m_autostarted && m_settings->flag(QStringLiteral("autostart")) && m_settings->flag(QStringLiteral("was_connected")));
                    if (reconnect) m_connection->connectSelected();
                    else if (m_settings->flag(QStringLiteral("connect_on_open")) && !m_headless) autoConnect();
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
    // Not headless (the Decky plugin's): an update would quit it and take the VPN down mid-game.
    if (m_settings->flag(QStringLiteral("update_check")) && !m_headless) m_updater->check();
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
    // No core: a connection attempt fails at once instead of touching the network.
    if (on) m_core->setExecutable(QStringLiteral("self-test-no-core.exe"), QString());
}

void AppController::checkInterceptors()
{
    m_core->call(QStringLiteral("interceptors"), {}, 5000, [this](const QJsonObject &result, const QString &error) {
        if (!error.isEmpty()) return;
        QStringList names, programs;
        for (const auto &v : result.value(QStringLiteral("names")).toArray()) names << v.toString();
        for (const auto &v : result.value(QStringLiteral("labels")).toArray()) programs << v.toString();
        setInterceptor(names.join(QStringLiteral(", ")), programs);
        if (names.isEmpty()) return;
        AppLog::i(programs.join(QStringLiteral(", ")) + QStringLiteral(" is running and may break the VPN"), AppLog::Tag::Init);
        emit interceptorFound();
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

QVariantList AppController::routingProfiles() const
{
    QVariantList list;
    for (const RoutingProfile &p : m_settings->routing().profiles) list << QVariantMap{{QStringLiteral("id"), p.id}, {QStringLiteral("name"), p.name}};
    return list;
}

QString AppController::activeRoutingId() const { return m_settings->routing().activeId; }

QString AppController::activeRoutingName() const
{
    const RoutingState state = m_settings->routing();
    const RoutingProfile *active = state.active();
    return active ? active->name : QString();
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
    const QString trimmed = text.trimmed();
    if (trimmed.isEmpty()) return;
    if (handleDeepLink(trimmed)) return;
    QSet<QString> before;
    for (const auto &s : m_repository->data().subscriptions) before.insert(s.id);
    m_repository->import(trimmed, [this, before](int added, const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("import: ") + error);
            return showMessage(error);
        }
        showMessage(Lang::t(QStringLiteral("Добавлено серверов: %1"), QStringLiteral("Servers added: %1")).arg(added));
        for (const auto &s : m_repository->data().subscriptions)
            if (!before.contains(s.id)) pingGroup(s.id);
    });
}

bool AppController::handleDeepLink(const QString &text)
{
    const auto link = DeepLink::parse(text);
    if (!link) return false;
    switch (link->kind) {
    case DeepLink::Kind::Add:
        m_repository->import(link->payload, [this](int added, const QString &error) {
            showMessage(error.isEmpty() ? Lang::t(QStringLiteral("Добавлено серверов: %1"), QStringLiteral("Servers added: %1")).arg(added) : error);
        });
        break;
    case DeepLink::Kind::Connect: m_connection->connectSelected(); break;
    case DeepLink::Kind::Disconnect:
    case DeepLink::Kind::Close: m_connection->disconnectNow(); break;
    case DeepLink::Kind::Toggle: m_connection->toggle(); break;
    case DeepLink::Kind::AddRouting: {
        const auto profile = m_options->addRoutingProfile(link->payload, link->activate);
        showMessage(profile ? Lang::t(QStringLiteral("Профиль маршрутизации «%1» добавлен"), QStringLiteral("Routing profile “%1” added")).arg(profile->name) : Lang::t(QStringLiteral("Не удалось прочитать профиль маршрутизации"), QStringLiteral("Couldn't read the routing profile")));
        if (profile) m_connection->reconnectIfActive();
        break;
    }
    case DeepLink::Kind::RoutingOff: {
        RoutingState state = m_settings->routing();
        state.activeId.clear();
        m_settings->setRouting(state);
        m_connection->reconnectIfActive();
        break;
    }
    case DeepLink::Kind::Open:
    case DeepLink::Kind::Scan: emit showRequested(); break;
    case DeepLink::Kind::Encrypted: showMessage(Lang::t(QStringLiteral("Зашифрованные ссылки Happ может открыть только сам Happ"), QStringLiteral("Encrypted Happ links can only be opened by Happ itself"))); break;
    }
    return true;
}

void AppController::addSubscription(const QString &url, const QString &name, bool hideSettings, bool allowInsecure)
{
    Subscription options;
    options.url = url.trimmed();
    options.customName = name.trimmed();
    options.hideSettings = hideSettings;
    options.allowInsecure = allowInsecure;
    AppLog::i(QStringLiteral("adding subscription ") + hostOf(options.url), AppLog::Tag::Subscription);
    const QSet<QString> before = [this] {
        QSet<QString> ids;
        for (const auto &s : m_repository->data().subscriptions) ids.insert(s.id);
        return ids;
    }();
    m_repository->addSubscription(options.url, options, [this, before](const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("subscription not added: ") + error, AppLog::Tag::Subscription);
            return showMessage(error);
        }
        for (const auto &s : m_repository->data().subscriptions) {
            if (before.contains(s.id)) continue;
            int count = 0;
            for (const auto &p : m_repository->data().profiles) count += p.subscriptionId == s.id;
            AppLog::i(QStringLiteral("subscription %1: %2 servers").arg(s.title()).arg(count), AppLog::Tag::Subscription);
            showMessage(Lang::t(QStringLiteral("Добавлено серверов: %1"), QStringLiteral("Servers added: %1")).arg(count));
            pingGroup(s.id);
        }
    });
}

void AppController::refresh(const QString &subscriptionId) { refreshQuietly(subscriptionId, false); }

void AppController::refreshQuietly(const QString &subscriptionId, bool background)
{
    const Subscription *before = m_repository->subscription(subscriptionId);
    if (!before || m_repository->refreshing().contains(subscriptionId)) return;
    const QString title = before->title();
    AppLog::i(QStringLiteral("updating ") + title, AppLog::Tag::Subscription);
    m_repository->refresh(subscriptionId, [this, subscriptionId, title, background](const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("%1 not updated: %2").arg(title, error), AppLog::Tag::Subscription);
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
        AppLog::i(QStringLiteral("%1: %2 servers%3").arg(s->title()).arg(count).arg(traffic), AppLog::Tag::Subscription);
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
    // Not headless (the Decky plugin's): an update would quit it and take the VPN down mid-game.
    if (m_settings->flag(QStringLiteral("update_check")) && !m_headless) m_updater->check();
    if (!m_settings->flag(QStringLiteral("sub_auto_update"))) return;
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    for (const auto &s : m_repository->data().subscriptions) {
        if (!s.autoUpdate) continue;
        int hours = s.autoUpdateHours;
        if (hours <= 0) hours = m_settings->number(QStringLiteral("sub_interval_hours"));
        if (hours <= 0) hours = s.updateIntervalHours;
        if (hours <= 0) hours = 24;
        if (now - s.updatedAt >= qint64(hours) * 3'600'000) refreshQuietly(s.id, true);
    }
}

void AppController::deleteSubscription(const QString &id) { m_repository->deleteSubscription(id); }
void AppController::deleteProfile(const QString &id) { m_repository->deleteProfile(id); }

void AppController::togglePin(const QString &subscriptionId)
{
    m_repository->updateSubscription(subscriptionId, [](Subscription &s) { s.pinned = !s.pinned; });
}

QString AppController::subscriptionUrl(const QString &subscriptionId) const
{
    const Subscription *s = m_repository->subscription(subscriptionId);
    return s && !s->encrypted ? s->url : QString();
}

void AppController::select(const QString &profileId)
{
    if (profileId == selectedId()) return;
    m_repository->select(profileId);
    m_connection->reconnectIfActive();
}

void AppController::connectTo(const QString &profileId)
{
    select(profileId);
    if (!m_connection->isUp()) m_connection->connectSelected();
}

// ---- Pings ----

void AppController::pingProfiles(const QStringList &ids)
{
    QList<Profile> fresh;
    for (const QString &id : ids) {
        if (m_pings.value(id, 0).toLongLong() == -2) continue;
        if (const Profile *p = m_repository->data().profile(id)) fresh << *p;
    }
    if (fresh.isEmpty()) return;
    for (const Profile &p : fresh) m_pings.insert(p.id, -2);
    ++m_pingRevision;
    emit pingsChanged();
    for (const Profile &p : fresh) {
        m_pinger->delay(p, [this, id = p.id](qint64 ms) {
            m_pings.insert(id, ms);
            ++m_pingRevision;
            emit pingsChanged();
            m_pingSortTimer.start();
        });
    }
}

void AppController::pingGroup(const QString &groupId)
{
    QStringList ids;
    for (const auto &p : m_repository->data().profiles)
        if ((p.subscriptionId.isEmpty() ? ServerListModel::ManualGroup : p.subscriptionId) == groupId) ids << p.id;
    pingProfiles(ids);
}

void AppController::pingAll()
{
    QStringList ids;
    for (const auto &p : m_repository->data().profiles) ids << p.id;
    pingProfiles(ids);
}

bool AppController::groupPinging(const QString &groupId) const
{
    for (const auto &p : m_repository->data().profiles)
        if ((p.subscriptionId.isEmpty() ? ServerListModel::ManualGroup : p.subscriptionId) == groupId && m_pings.value(p.id, 0).toLongLong() == -2) return true;
    return false;
}

// ---- Servers ----

QString AppController::shareText(const QString &profileId) const
{
    const Profile *p = m_repository->data().profile(profileId);
    if (!p) return {};
    if (p->outbound) return ShareLinkEncoder::encode(p->name, *p->outbound);
    return editableJson(profileId);
}

QString AppController::editableJson(const QString &profileId) const
{
    const Profile *p = m_repository->data().profile(profileId);
    return p ? XrayConfigBuilder::editableJson(*p) : QString();
}

QString AppController::profileName(const QString &profileId) const
{
    const Profile *p = m_repository->data().profile(profileId);
    return p ? p->name : QString();
}

QVariantList AppController::serverEntries(const QString &groupId) const
{
    QVariantList list;
    for (const auto &p : m_repository->data().profiles) {
        if (!groupId.isEmpty() && (p.subscriptionId.isEmpty() ? ServerListModel::ManualGroup : p.subscriptionId) != groupId) continue;
        const auto [flag, name] = ServerListModel::splitFlag(p.name);
        list << QVariantMap{{QStringLiteral("id"), p.id}, {QStringLiteral("name"), name}, {QStringLiteral("flag"), flag}};
    }
    return list;
}

QVariantList AppController::serverGroups() const
{
    const StoredData &data = m_repository->data();
    QVariantList groups;
    auto countOf = [&](const QString &id) {
        int n = 0;
        for (const auto &p : data.profiles) n += (p.subscriptionId.isEmpty() ? ServerListModel::ManualGroup : p.subscriptionId) == id;
        return n;
    };
    QList<const Subscription *> subscriptions;
    for (const auto &s : data.subscriptions) subscriptions << &s;
    std::stable_sort(subscriptions.begin(), subscriptions.end(), [](const Subscription *a, const Subscription *b) { return a->pinned && !b->pinned; });
    for (const Subscription *s : subscriptions)
        groups << QVariantMap{{QStringLiteral("id"), s->id}, {QStringLiteral("title"), s->title()}, {QStringLiteral("count"), countOf(s->id)}};
    if (const int manual = countOf(ServerListModel::ManualGroup))
        groups << QVariantMap{{QStringLiteral("id"), ServerListModel::ManualGroup},
                              {QStringLiteral("title"), Lang::t(QStringLiteral("Мои серверы"), QStringLiteral("My servers"))},
                              {QStringLiteral("count"), manual}};
    return groups;
}

void AppController::saveProfileJson(const QString &profileId, const QString &name, const QString &json)
{
    const QString adapted = XrayConfigBuilder::adaptJson(json, LocalInbound::socks(1, QStringLiteral("check"), QStringLiteral("check")));
    m_core->check(adapted, [this, profileId, name, json](const QString &error) {
        if (!error.isEmpty()) return emit profileSaved(profileId, error);
        const QString saveError = m_repository->saveProfile(profileId, name, json);
        if (saveError.isEmpty()) {
            AppLog::i(QStringLiteral("server %1 edited").arg(name));
            if (selectedId() == profileId) m_connection->reconnectIfActive();
        }
        emit profileSaved(profileId, saveError);
    });
}

// ---- Connection and service ----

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
    const QString mode = m_settings->text(QStringLiteral("connect_to"));
    const auto &profiles = m_repository->data().profiles;
    if (profiles.isEmpty() || mode == QLatin1String("LAST_USED")) return m_connection->connectSelected();
    if (mode == QLatin1String("RANDOM")) {
        select(profiles[QRandomGenerator::global()->bounded(int(profiles.size()))].id);
        return m_connection->connectSelected();
    }
    // Lowest delay: every server is measured first.
    QStringList ids;
    for (const auto &p : profiles) ids << p.id;
    pingProfiles(ids);
    auto connection = std::make_shared<QMetaObject::Connection>();
    *connection = connect(this, &AppController::pingsChanged, this, [this, ids, connection] {
        QString best;
        qint64 bestMs = -1;
        for (const QString &id : ids) {
            const qint64 ms = m_pings.value(id, -2).toLongLong();
            if (ms == -2) return;  // still measuring
            if (ms >= 0 && (bestMs < 0 || ms < bestMs)) {
                bestMs = ms;
                best = id;
            }
        }
        QObject::disconnect(*connection);
        if (!best.isEmpty()) select(best);
        AppLog::i(QStringLiteral("connect on open: lowest delay %1 ms").arg(bestMs), AppLog::Tag::Core);
        m_connection->connectSelected();
    });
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
        {QStringLiteral("autoUpdate"), s->autoUpdate},
        {QStringLiteral("autoUpdateHours"), s->autoUpdateHours},
        {QStringLiteral("updateOnOpen"), s->updateOnOpen},
        {QStringLiteral("pingOnOpen"), s->pingOnOpen},
        {QStringLiteral("sort"), s->sort ? serverSortName(*s->sort) : QString()},
        {QStringLiteral("timeout"), s->requestTimeoutSeconds.value_or(0)},
        {QStringLiteral("sendHwid"), s->hwidRequired || s->sendHwid.value_or(m_settings->flag(QStringLiteral("sub_send_hwid")))},
        {QStringLiteral("hwidRequired"), s->hwidRequired},
        {QStringLiteral("routingEnabled"), s->routingEnabled},
        {QStringLiteral("routingProfileId"), s->routingProfileId},
        // JSON subscriptions route on their own: their routing can't be switched (as in Happ).
        {QStringLiteral("json"), [&] {
             bool any = false;
             for (const auto &p : m_repository->data().profiles)
                 if (p.subscriptionId == id) {
                     if (!p.isJson()) return false;
                     any = true;
                 }
             return any;
         }()},
    };
}

void AppController::setSubscriptionOption(const QString &id, const QString &key, const QVariant &value)
{
    bool routing = false;
    m_repository->updateSubscription(id, [&](Subscription &s) {
        if (key == QLatin1String("autoUpdate")) s.autoUpdate = value.toBool();
        else if (key == QLatin1String("autoUpdateHours")) s.autoUpdateHours = value.toInt();
        else if (key == QLatin1String("updateOnOpen")) s.updateOnOpen = value.toBool();
        else if (key == QLatin1String("pingOnOpen")) s.pingOnOpen = value.toBool();
        else if (key == QLatin1String("sort")) s.sort = value.toString().isEmpty() ? std::nullopt : serverSortFromName(value.toString());
        else if (key == QLatin1String("timeout")) s.requestTimeoutSeconds = value.toInt() > 0 ? std::optional<int>(value.toInt()) : std::nullopt;
        else if (key == QLatin1String("sendHwid")) { if (!s.hwidRequired) s.sendHwid = value.toBool(); }
        else if (key == QLatin1String("routingEnabled")) { s.routingEnabled = value.toBool(); routing = true; }
        else if (key == QLatin1String("routingProfileId")) { s.routingProfileId = value.toString(); routing = true; }
    });
    // The connection uses the subscription's routing: a running one picks the change up.
    if (routing && m_repository->selectedProfile() && m_repository->selectedProfile()->subscriptionId == id) m_connection->reconnectIfActive();
}

void AppController::editSubscription(const QString &id, const QString &title, const QString &url, bool hideSettings, bool encrypted,
                                     bool allowInsecure, bool hwidInCookie)
{
    m_repository->updateSubscription(id, [&](Subscription &s) {
        const QString name = title.trimmed();
        s.customName = name == s.name ? QString() : name.left(127);
        if (!s.encrypted && !url.trimmed().isEmpty()) s.url = url.trimmed();
        s.hideSettings = hideSettings;
        s.encrypted = s.encrypted || encrypted;
        s.allowInsecure = allowInsecure;
        s.hwidInCookie = hwidInCookie;
    });
}

// ---- Routing profiles ----

QVariantMap AppController::routingProfile(const QString &id) const
{
    RoutingProfile p;
    // routing() is a copy: find() points into it, so it has to outlive the pointer.
    const RoutingState state = m_settings->routing();
    if (const RoutingProfile *found = id.isEmpty() ? nullptr : state.find(id)) p = *found;
    QStringList hosts;
    for (auto it = p.dnsHosts.cbegin(); it != p.dnsHosts.cend(); ++it) hosts << it.key() + QLatin1Char(' ') + it.value();
    auto lines = [](const QStringList &l) { return l.join(QLatin1Char('\n')); };
    return {
        {QStringLiteral("id"), p.id},
        {QStringLiteral("name"), p.name},
        {QStringLiteral("globalProxy"), p.globalProxy},
        {QStringLiteral("domainStrategy"), p.domainStrategy},
        {QStringLiteral("remoteDnsType"), p.remoteDnsType},
        {QStringLiteral("remoteDnsDomain"), p.remoteDnsDomain},
        {QStringLiteral("remoteDnsIp"), p.remoteDnsIp},
        {QStringLiteral("domesticDnsType"), p.domesticDnsType},
        {QStringLiteral("domesticDnsDomain"), p.domesticDnsDomain},
        {QStringLiteral("domesticDnsIp"), p.domesticDnsIp},
        {QStringLiteral("dnsHosts"), hosts.join(QLatin1Char('\n'))},
        {QStringLiteral("geoipUrl"), p.geoipUrl},
        {QStringLiteral("geositeUrl"), p.geositeUrl},
        {QStringLiteral("fakeDns"), p.fakeDns},
        {QStringLiteral("directDomains"), lines(p.directDomains)},
        {QStringLiteral("directIps"), lines(p.directIps)},
        {QStringLiteral("proxyDomains"), lines(p.proxyDomains)},
        {QStringLiteral("proxyIps"), lines(p.proxyIps)},
        {QStringLiteral("blockDomains"), lines(p.blockDomains)},
        {QStringLiteral("blockIps"), lines(p.blockIps)},
    };
}

QString AppController::saveRoutingProfile(const QVariantMap &f)
{
    RoutingState state = m_settings->routing();
    const QString id = f.value(QStringLiteral("id")).toString();
    RoutingProfile p;
    if (const RoutingProfile *found = id.isEmpty() ? nullptr : state.find(id)) p = *found;
    else p.id = QUuid::createUuid().toString(QUuid::WithoutBraces);
    const QString name = f.value(QStringLiteral("name")).toString().trimmed();
    p.name = name.isEmpty() ? QStringLiteral("Profile") : name;
    for (const auto &other : state.profiles)
        if (other.id != p.id && other.name == p.name) return Lang::t(QStringLiteral("Профиль с таким названием уже есть"), QStringLiteral("A profile with this name already exists"));
    auto list = [&](const char *key) {
        QStringList result;
        for (const QString &line : f.value(QLatin1String(key)).toString().split(QLatin1Char('\n')))
            if (!line.trimmed().isEmpty()) result << line.trimmed();
        return result;
    };
    auto text = [&](const char *key) { return f.value(QLatin1String(key)).toString().trimmed(); };
    p.globalProxy = f.value(QStringLiteral("globalProxy")).toBool();
    p.domainStrategy = text("domainStrategy");
    p.remoteDnsType = text("remoteDnsType");
    p.remoteDnsDomain = text("remoteDnsDomain");
    p.remoteDnsIp = text("remoteDnsIp");
    p.domesticDnsType = text("domesticDnsType");
    p.domesticDnsDomain = text("domesticDnsDomain");
    p.domesticDnsIp = text("domesticDnsIp");
    p.geoipUrl = text("geoipUrl");
    p.geositeUrl = text("geositeUrl");
    p.fakeDns = f.value(QStringLiteral("fakeDns")).toBool();
    p.dnsHosts.clear();
    for (const QString &line : list("dnsHosts")) {
        const QStringList parts = line.split(QRegularExpression(QStringLiteral("\\s+")));
        if (parts.size() >= 2) p.dnsHosts.insert(parts[0], parts[1]);
    }
    p.directDomains = list("directDomains");
    p.directIps = list("directIps");
    p.proxyDomains = list("proxyDomains");
    p.proxyIps = list("proxyIps");
    p.blockDomains = list("blockDomains");
    p.blockIps = list("blockIps");
    bool replaced = false;
    for (auto &other : state.profiles)
        if (other.id == p.id) {
            other = p;
            replaced = true;
        }
    if (!replaced) state.profiles << p;
    const RoutingProfile *old = nullptr;
    for (const auto &other : m_settings->routing().profiles)
        if (other.id == p.id) old = &other;
    const bool geoChangedUrls = !old || old->geoipUrl != p.geoipUrl || old->geositeUrl != p.geositeUrl;
    m_settings->setRouting(state);
    if (p.hasGeoFiles() && geoChangedUrls) downloadGeo(p.id);
    else if (state.activeId == p.id) m_connection->reconnectIfActive();
    return {};
}

QString AppController::exportRouting(const QString &id, bool asLink) const
{
    const RoutingState state = m_settings->routing();
    const RoutingProfile *p = state.find(id);
    if (!p) return {};
    return asLink ? RoutingProfile::exportLink(*p) : RoutingProfile::exportJson(*p);
}

QStringList AppController::domainStrategies() const { return RoutingProfile::DomainStrategies; }

QString AppController::geoState(const QString &profileId) const
{
    const RoutingState state = m_settings->routing();
    const RoutingProfile *p = state.find(profileId);
    if (!p || !p->hasGeoFiles()) return QStringLiteral("none");
    if (m_geoDownloads.contains(profileId)) return QStringLiteral("downloading");
    const QString dir = AppPaths::geoDir(profileId, m_core->viaService());
    return QFile::exists(dir + QStringLiteral("/geoip.dat")) && QFile::exists(dir + QStringLiteral("/geosite.dat")) ? QStringLiteral("ready")
                                                                                                                  : QStringLiteral("missing");
}

void AppController::downloadGeo(const QString &profileId)
{
    const RoutingState state = m_settings->routing();
    const RoutingProfile *found = state.find(profileId);
    if (!found || !found->hasGeoFiles() || m_geoDownloads.contains(profileId)) return;
    const RoutingProfile p = *found;
    m_geoDownloads.insert(profileId);
    emit geoChanged();
    showMessage(Lang::t(QStringLiteral("Загрузка geo-файлов…"), QStringLiteral("Downloading geo files…")));
    m_core->geo(p.id, p.geoipUrl, p.geositeUrl, ConnectionOptions::geoUserAgent(m_settings->text(QStringLiteral("geo_user_agent"))),
                AppPaths::geoDir(p.id, m_core->viaService()), AppPaths::coreDir(), [this, p](const QString &, const QString &error) {
                    m_geoDownloads.remove(p.id);
                    emit geoChanged();
                    if (!error.isEmpty()) {
                        AppLog::e(QStringLiteral("geo files of %1: %2").arg(p.name, error), AppLog::Tag::Core);
                        return showMessage(Lang::t(QStringLiteral("Geo-файлы не загружены: "), QStringLiteral("Geo files not downloaded: ")) + error);
                    }
                    AppLog::i(QStringLiteral("geo files of %1 downloaded").arg(p.name), AppLog::Tag::Core);
                    showMessage(Lang::t(QStringLiteral("Geo-файлы загружены"), QStringLiteral("Geo files downloaded")));
                    // A connection with this profile picks them up.
                    if (m_settings->routing().activeId == p.id) m_connection->reconnectIfActive();
                });
}

bool AppController::validCidr(const QString &text) const { return Cidr::parse(text).has_value(); }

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

// ---- Routing ----

void AppController::setActiveRouting(const QString &id)
{
    RoutingState state = m_settings->routing();
    state.activeId = id;
    m_settings->setRouting(state);
    m_connection->reconnectIfActive();
}

void AppController::deleteRouting(const QString &id)
{
    RoutingState state = m_settings->routing();
    state.profiles.removeIf([&](const RoutingProfile &p) { return p.id == id; });
    if (state.activeId == id) state.activeId.clear();
    m_settings->setRouting(state);
    m_connection->reconnectIfActive();
}

void AppController::importRouting(const QString &text)
{
    const QString trimmed = text.trimmed();
    QString payload = trimmed;
    if (trimmed.contains(QLatin1String("routing/onadd/"))) payload = after(trimmed, QStringLiteral("routing/onadd/"));
    else if (trimmed.contains(QLatin1String("routing/add/"))) payload = after(trimmed, QStringLiteral("routing/add/"));
    const auto profile = m_options->addRoutingProfile(payload, true);
    showMessage(profile ? Lang::t(QStringLiteral("Профиль «%1» добавлен"), QStringLiteral("Profile “%1” added")).arg(profile->name) : Lang::t(QStringLiteral("В буфере обмена нет профиля маршрутизации"), QStringLiteral("There's no routing profile in the clipboard")));
    if (profile) m_connection->reconnectIfActive();
}

// ---- Reset and device ----

void AppController::resetUserData()
{
    m_connection->disconnectNow();
    const auto subscriptions = m_repository->data().subscriptions;
    for (const auto &s : subscriptions) m_repository->deleteSubscription(s.id);
    const auto profiles = m_repository->data().profiles;
    for (const auto &p : profiles) m_repository->deleteProfile(p.id);
    m_settings->reset();
    m_pings.clear();
    ++m_pingRevision;
    emit pingsChanged();
}

void AppController::resetSettings()
{
    m_settings->reset(true);
    m_connection->reconnectIfActive();
}

void AppController::resetTunnel()
{
    m_connection->disconnectNow();
    m_core->stop([this](const QString &) {
        SystemProxy::restore();
        showMessage(Lang::t(QStringLiteral("Туннель сброшен"), QStringLiteral("The tunnel is reset")));
    });
}

void AppController::resetTraffic() { m_traffic->reset(); }

void AppController::setDevice(const QString &hwid, const QString &os, const QString &osVersion, const QString &model)
{
    m_settings->set(QStringLiteral("device_hwid"), hwid.trimmed());
    m_settings->set(QStringLiteral("device_os"), os.trimmed());
    m_settings->set(QStringLiteral("device_os_version"), osVersion.trimmed());
    m_settings->set(QStringLiteral("device_model"), model.trimmed());
}

QString AppController::randomHwid() const { return DeviceIdentity::randomHwid(); }
bool AppController::validDeviceValue(const QString &value) const { return DeviceIdentity::isValidValue(value); }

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

void AppController::openUrl(const QString &url)
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would open ") + url);
    QDesktopServices::openUrl(QUrl(url));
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

QString AppController::reportSummary() const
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
    lines << QStringLiteral("Routing profile: %1, excluded routes: %2")
                 .arg(activeRoutingName().isEmpty() ? QStringLiteral("none") : activeRoutingName())
                 .arg(s.text(QStringLiteral("excluded_routes")).split(QLatin1Char('\n'), Qt::SkipEmptyParts).size());
    lines << QStringLiteral("Ping: %1 %2, timeout %3 s").arg(s.text(QStringLiteral("ping_type")), s.text(QStringLiteral("ping_mode"))).arg(s.number(QStringLiteral("ping_timeout")));
    lines << QStringLiteral("Subscriptions: %1, servers: %2").arg(data.subscriptions.size()).arg(data.profiles.size());
    for (const auto &sub : data.subscriptions) {
        int count = 0;
        for (const auto &p : data.profiles) count += p.subscriptionId == sub.id;
        const QString updated = sub.updatedAt > 0 ? QDateTime::fromMSecsSinceEpoch(sub.updatedAt).toString(QStringLiteral("dd.MM.yyyy HH:mm")) : QStringLiteral("never");
        lines << QStringLiteral("  - %1: %2 servers, updated %3").arg(sub.title()).arg(count).arg(updated);
    }
    return lines.join(QLatin1Char('\n')) + QLatin1Char('\n');
}

QString AppController::withoutHwid(QString text) const
{
    for (const QString &hwid : {m_realDevice.hwid, m_settings->text(QStringLiteral("device_hwid"))})
        if (hwid.size() >= 6) text.replace(hwid, QStringLiteral("<hwid>"), Qt::CaseInsensitive);
    return text;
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

void AppController::sendLogs(const QString &note, const QString &extra)
{
    if (m_testMode) return emit logsSent(QStringLiteral("TEST-CODE"), {});
    // Subscription titles stay out (they can name a person); the rest of the summary is settings.
    QStringList summary;
    for (const QString &line : reportSummary().split(QLatin1Char('\n')))
        if (!line.startsWith(QLatin1String("  - "))) summary << line;
    QString logs = summary.join(QLatin1Char('\n'));
    for (const auto &[name, which] : {std::pair{"app", "app"}, {"core", "core"}, {"service", "service"}, {"console", "console"}, {"connections", "access"}})
        logs += QStringLiteral("\n== %1\n").arg(QLatin1String(name)) + readLog(QLatin1String(which));
    if (!extra.isEmpty()) logs += QLatin1Char('\n') + extra;
    m_telemetry->sendLogs(withoutHwid(logs), note, [this](const QString &code, const QString &error) {
        if (!code.isEmpty()) AppLog::i(QStringLiteral("logs sent to the developer, code ") + code);
        else AppLog::e(QStringLiteral("logs not sent: ") + error);
        emit logsSent(code, error);
    });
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

QVariantList AppController::runningProcesses() const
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
