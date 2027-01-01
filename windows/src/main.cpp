#include "app/AppController.h"
#include "app/AppIconProvider.h"
#include "app/WindowChrome.h"
#include "app/SelfTest.h"
#include "app/Setup.h"
#include "app/Tray.h"
#include "core/AppPaths.h"
#include "core/CrashGuard.h"
#include "system/QpaChoice.h"
#include "system/SingleInstance.h"
#include "app/CommandLine.h"
#include "system/WindowsSystem.h"
#include "ui/TextMenuFilter.h"

#include <QApplication>
#include <QDir>
#include <QDateTime>
#include <QStandardPaths>
#include <QThread>
#include <QTimer>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickWindow>
#include <QScreen>
#include <QWheelEvent>

#include <memory>
#include <QFontDatabase>
#include <QOffscreenSurface>
#include <QOpenGLContext>
#include <QOpenGLFunctions>
#include <QSGRendererInterface>
#ifdef Q_OS_WIN
#include <windows.h>
#else
#include "ControlServer.h"
#include <QSocketNotifier>
#include <signal.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

using namespace limcore;

namespace {

QtMessageHandler g_previousHandler = nullptr;

void selfTestMessages(QtMsgType type, const QMessageLogContext &context, const QString &message)
{
    SelfTest::noteMessage(type, message);
    if (g_previousHandler) g_previousHandler(type, context, message);
}

/** The self-test and the grab work on a scratch copy of the user's data, so nothing real changes. */
void useScratchData()
{
    const QString real = AppPaths::dataDir();
    const QString scratch = QDir::tempPath() + QStringLiteral("/limcore-selftest");
    QDir(scratch).removeRecursively();
    QDir().mkpath(scratch + QStringLiteral("/LimCore"));
    qputenv("APPDATA", QFile::encodeName(QDir::toNativeSeparators(scratch)));
    if (!qEnvironmentVariableIsEmpty("LIMCORE_SELFTEST")) {
        // CI has no installed profiles. Exercise the populated UI with deterministic local
        // fixtures, independently of the developer's data, language and theme.
        StoredData data;
        Subscription sub;
        sub.id = QStringLiteral("ui-subscription");
        sub.name = QStringLiteral("Тестовая подписка");
        sub.url = QStringLiteral("http://127.0.0.1:9/ui-subscription");
        sub.autoUpdate = false;
        const bool keyboard = qEnvironmentVariableIsSet("LIMCORE_SELFTEST_KEYBOARD_ONLY");
        if (keyboard) {
            sub.name = QStringLiteral("Домашняя подписка · Северная Европа и резервные серверы");
            sub.autoUpdate = true;
            sub.updatedAt = QDateTime::currentMSecsSinceEpoch();
            sub.updateIntervalHours = 12;
        }
        data.subscriptions << sub;
        for (int i = 0; i < 3; ++i) {
            Profile profile;
            profile.id = QStringLiteral("ui-server-%1").arg(i);
            profile.name = i == 0 ? QStringLiteral("DE — Тестовый сервер") : i == 1 ? QStringLiteral("NL — Второй сервер") : QStringLiteral("Сервер добавлен вручную");
            if (keyboard && i == 0) profile.name = QStringLiteral("🇫🇮 Хельсинки · Основной канал с длинным названием сервера № 123456");
            if (keyboard && i == 1) profile.name = QStringLiteral("Амстердам 🇳🇱 12");
            if (i < 2) profile.subscriptionId = sub.id;
            Outbound outbound;
            outbound.address = QStringLiteral("127.0.0.1");
            outbound.port = 9;
            outbound.credential = QStringLiteral("11111111-1111-4111-8111-111111111111");
            profile.outbound = outbound;
            profile.address = outbound.address;
            profile.port = outbound.port;
            data.profiles << profile;
        }
        data.selectedProfileId = data.profiles.first().id;
        auto write = [&](const QString &name, const QJsonObject &object) {
            QFile file(scratch + QStringLiteral("/LimCore/") + name);
            if (file.open(QIODevice::WriteOnly)) file.write(QJsonDocument(object).toJson());
        };
        write(QStringLiteral("profiles.json"), data.toJson());
        write(QStringLiteral("settings.json"), {{QStringLiteral("language"), QStringLiteral("RUSSIAN")},
                                               {QStringLiteral("theme"), QStringLiteral("DARK")},
                                               {QStringLiteral("desktop_onboarded"), true}});
    } else {
        for (const char *name : {"profiles.json", "settings.json", "traffic.json"})
            QFile::copy(real + QLatin1Char('/') + QLatin1String(name), scratch + QStringLiteral("/LimCore/") + QLatin1String(name));
    }
}

/** Ctrl+wheel anywhere in the window, before lists scroll with it: AppController::zoomRequested. */
class ZoomWheel : public QObject {
public:
    explicit ZoomWheel(AppController *controller) : QObject(controller), m_controller(controller) {}

protected:
    bool eventFilter(QObject *watched, QEvent *event) override
    {
        if (event->type() != QEvent::Wheel) return QObject::eventFilter(watched, event);
        auto *wheel = static_cast<QWheelEvent *>(event);
        if (!(wheel->modifiers() & Qt::ControlModifier)) {
            m_accumulated = 0;
            return false;
        }
        if (wheel->phase() == Qt::ScrollBegin) m_accumulated = 0;
        // Touchpads send many small steps: one zoom step per notch's worth of them.
        m_accumulated += wheel->angleDelta().y();
        while (qAbs(m_accumulated) >= 120) {
            const int direction = m_accumulated > 0 ? 1 : -1;
            m_accumulated -= direction * 120;
            emit m_controller->zoomRequested(direction);
        }
        return true;
    }

private:
    AppController *m_controller;
    int m_accumulated = 0;
};

/** AppController::restart(): waits (up to 15 s) for the old process to quit, then takes those arguments out. */
void waitForRestartedApp(QStringList &args)
{
    const int i = args.indexOf(AppController::RestartArg);
    if (i < 0) return;
    const qint64 pid = args.value(i + 1).toLongLong();
    args.remove(i, qMin<qsizetype>(2, args.size() - i));
    if (pid <= 0) return;
#ifdef Q_OS_WIN
    if (HANDLE process = OpenProcess(SYNCHRONIZE, FALSE, DWORD(pid))) {
        WaitForSingleObject(process, 15000);
        CloseHandle(process);
    }
#else
    for (int n = 0; n < 150 && kill(pid_t(pid), 0) == 0; ++n) QThread::msleep(100);
#endif
}

/** The user chose OpenGL in the settings: it's used even where the CPU does its drawing. */
bool g_openGlChosen = false;

/** Graphics backend selection must happen before the interface exists. */
void applyStartupSettings()
{
    QFile f(AppPaths::dataDir() + QStringLiteral("/settings.json"));
    QString api;
    if (f.open(QIODevice::ReadOnly))
        api = QJsonDocument::fromJson(f.readAll()).object().value(QStringLiteral("desktop_render_api")).toString();
    if (api == QLatin1String("OPENGL")) {
        g_openGlChosen = true;
        return QQuickWindow::setGraphicsApi(QSGRendererInterface::OpenGL);
    }
    if (api == QLatin1String("SOFTWARE")) return QQuickWindow::setGraphicsApi(QSGRendererInterface::Software);
#ifdef Q_OS_WIN
    if (api == QLatin1String("DIRECT3D")) return QQuickWindow::setGraphicsApi(QSGRendererInterface::Direct3D11);
    // Without a graphics card (a virtual machine, no driver) Windows does Direct3D on the CPU: the
    // connected window alone took two cores of it. Qt's own CPU drawing needs a fiftieth of that.
    if (qEnvironmentVariableIsEmpty("QT_QUICK_BACKEND") && qEnvironmentVariableIsEmpty("QSG_RHI_BACKEND")
        && (CrashGuard::graphicsCrash(AppPaths::dataDir()) || WindowsSystem::softwareGraphics()))
        QQuickWindow::setGraphicsApi(QSGRendererInterface::Software);
#endif
}

#ifndef Q_OS_WIN
/**
 * Linux without working OpenGL (a virtual machine, a broken driver): Qt Quick would abort, so
 * the window is drawn by the CPU instead; also when Mesa does OpenGL on the CPU, which costs far
 * more than Qt's own drawing. Asked once the application exists, before any window.
 */
void fallBackToSoftware()
{
    if (QQuickWindow::graphicsApi() != QSGRendererInterface::OpenGL) return;
    QOpenGLContext context;
    QOffscreenSurface surface;
    surface.create();
    if (context.create() && context.makeCurrent(&surface)) {
        const QByteArray renderer(reinterpret_cast<const char *>(context.functions()->glGetString(GL_RENDERER)));
        context.doneCurrent();
        const bool cpu = renderer.contains("llvmpipe") || renderer.contains("softpipe") || renderer.contains("swrast");
        if (!cpu || g_openGlChosen) return;
    }
    qWarning("OpenGL isn't available or is done by the CPU: drawing without acceleration");
    QQuickWindow::setGraphicsApi(QSGRendererInterface::Software);
}
#endif

/** What both windows need from the application object. */
void describeApp()
{
    QApplication::setApplicationName(QStringLiteral("LimCore"));
    QApplication::setOrganizationName(QStringLiteral("LimCore"));
    QApplication::setApplicationVersion(QStringLiteral(LIMCORE_VERSION));
    QApplication::setWindowIcon(QIcon(QStringLiteral(":/qt/qml/LimCore/resources/limcore.png")));
#ifndef Q_OS_WIN
    // The menu entry's name (Wayland's app id, the taskbar's icon) and the app's typeface:
    // Linux has no Segoe UI, Inter is the closest.
    QGuiApplication::setDesktopFileName(QStringLiteral("limcore"));
    const int inter = QFontDatabase::addApplicationFont(QStringLiteral(":/linux/fonts/InterVariable.ttf"));
    if (const QStringList families = QFontDatabase::applicationFontFamilies(inter); !families.isEmpty()) {
        QFont font = QGuiApplication::font();
        font.setFamily(families.first());
        QGuiApplication::setFont(font);
    }
    // Colour emoji in server and subscription names. Inter has none (and a few, like ❤, only as
    // plain glyphs); a system may have no emoji font, or a plain symbol font that comes first
    // (❌ drawn as a thin ×). The bundled one is asked before the system's fallbacks.
    const int emoji = QFontDatabase::addApplicationFont(QStringLiteral(":/linux/fonts/NotoColorEmoji.ttf"));
    if (const QStringList families = QFontDatabase::applicationFontFamilies(emoji); !families.isEmpty()) {
#if QT_VERSION >= QT_VERSION_CHECK(6, 9, 0)
        QFontDatabase::setApplicationEmojiFontFamilies(families);
#endif
        // Emoji belong to no script: Qt runs them with the text around them (Latin, Cyrillic).
        for (const QChar::Script script : {QChar::Script_Common, QChar::Script_Latin, QChar::Script_Cyrillic})
            QFontDatabase::addApplicationFallbackFontFamily(script, families.first());
    }
    fallBackToSoftware();
#endif
}

/** LimCore.exe --setup: the installer's window, run by the setup stub from its temporary folder.
 *  On Linux the AppImage started from outside its installed place, or with --uninstall. */
int runSetup(int argc, char *argv[], const QStringList &args)
{
#ifdef Q_OS_WIN
    // Also protect launches by older stubs or callers that use the install folder as cwd.
    if (!QDir::setCurrent(QDir::tempPath())) return 1;
#endif
    QApplication app(argc, argv);
    describeApp();
    Setup setup(args);
    if (setup.verySilent()) return setup.runQuietly();

    // Before the engine: the window's bindings read it until the engine is gone.
    WindowChrome chrome;
    QQmlApplicationEngine engine;
    // Theme reads the palette and the language through App.
    engine.rootContext()->setContextProperty(QStringLiteral("App"), &setup);
    engine.rootContext()->setContextProperty(QStringLiteral("Setup"), &setup);
    engine.rootContext()->setContextProperty(QStringLiteral("Chrome"), &chrome);
    QObject::connect(&engine, &QQmlApplicationEngine::objectCreationFailed, &app, [] { QCoreApplication::exit(1); }, Qt::QueuedConnection);
    engine.loadFromModule("LimCore", "SetupWindow");
    if (engine.rootObjects().isEmpty()) return 1;
    if (auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().first())) {
        // Centred in the work area, as the stand-in window was, and shown see-through until its
        // first frame is drawn: then it takes the stand-in's place, which the stub closes.
        const QRect area = QGuiApplication::primaryScreen()->availableGeometry();
        window->setPosition(area.x() + (area.width() - window->width()) / 2, area.y() + (area.height() - window->height()) / 2);
        app.installNativeEventFilter(&chrome);
        chrome.attach(window, false);
        Setup::prepareWindow(window);
        window->setOpacity(0);
        window->show();
        const int at = args.indexOf(QStringLiteral("--ready"));
        const QString ready = at >= 0 ? args.value(at + 1) : QString();
        auto first = std::make_shared<QMetaObject::Connection>();
        *first = QObject::connect(window, &QQuickWindow::frameSwapped, window, [window, ready, first] {
            QObject::disconnect(*first);
            window->setOpacity(1);
            if (ready.isEmpty()) return;
#ifdef Q_OS_WIN
            if (HANDLE event = OpenEventW(EVENT_MODIFY_STATE, FALSE, reinterpret_cast<const wchar_t *>(ready.utf16()))) {
                SetEvent(event);
                CloseHandle(event);
            }
#endif
        }, Qt::QueuedConnection);
    }
    return app.exec();
}

#ifndef Q_OS_WIN
/**
 * limcore --headless: no window, no tray; the Steam Deck's Decky plugin (decky/) starts it in
 * Game Mode and drives it through the control socket. It quits with the plugin, and the VPN with
 * it: the plugin holds its stdin, which closes when the plugin's process is gone.
 */
int runHeadless(int argc, char *argv[])
{
    // A LimCore that already runs (its window in Desktop Mode, or another headless one) answers.
    if (ControlServer::ask({{QStringLiteral("method"), QStringLiteral("state")}}, nullptr, 500)) return 0;
    qputenv("QT_QPA_PLATFORM", "offscreen");
    QApplication app(argc, argv);
    QApplication::setApplicationName(QStringLiteral("LimCore"));
    QApplication::setOrganizationName(QStringLiteral("LimCore"));
    QApplication::setApplicationVersion(QStringLiteral(LIMCORE_VERSION));
    QApplication::setQuitOnLastWindowClosed(false);

    AppController controller(false);
    controller.setHeadless(true);
    ControlServer control(&controller);
    if (!control.listen()) return 1;
    QObject::connect(&controller, &AppController::quitRequested, &app, &QApplication::quit);
    QObject::connect(&app, &QApplication::aboutToQuit, &controller, &AppController::shutdown);

    std::unique_ptr<QSocketNotifier> input;
    struct stat in {};
    if (fstat(STDIN_FILENO, &in) == 0 && S_ISFIFO(in.st_mode)) {
        input = std::make_unique<QSocketNotifier>(STDIN_FILENO, QSocketNotifier::Read);
        QObject::connect(input.get(), &QSocketNotifier::activated, &app, [&app, &input] {
            char buffer[256];
            if (read(STDIN_FILENO, buffer, sizeof buffer) > 0) return;
            input->setEnabled(false);
            app.quit();
        });
    }
    controller.start();
    return app.exec();
}

/** A headless LimCore (the plugin's) gives way to the window: it quits and the window reconnects. */
void takeOverFromHeadless()
{
    QJsonObject reply;
    if (!ControlServer::ask({{QStringLiteral("method"), QStringLiteral("handover")}}, &reply, 1000) || !reply.value(QStringLiteral("ok")).toBool()) return;
    for (int i = 0; i < 80 && ControlServer::ask({{QStringLiteral("method"), QStringLiteral("state")}}, nullptr, 200); ++i) QThread::msleep(100);
}
#endif

}  // namespace

int main(int argc, char *argv[])
{
#ifdef Q_OS_LINUX
    // The platform plugin (C6, QpaChoice.h): «Плагин платформы» in the interface settings; by
    // default a Wayland desktop goes through XWayland, where windows can be placed.
    {
        QFile f(AppPaths::dataDir() + QStringLiteral("/settings.json"));
        QString setting;
        if (f.open(QIODevice::ReadOnly))
            setting = QJsonDocument::fromJson(f.readAll()).object().value(QStringLiteral("desktop_qpa")).toString();
        const QString platform = limcore::qpaPlatform(setting, !qEnvironmentVariableIsEmpty("DISPLAY"), !qEnvironmentVariableIsEmpty("WAYLAND_DISPLAY"),
                                                      qEnvironmentVariable("QT_QPA_PLATFORM"));
        if (!platform.isEmpty()) qputenv("QT_QPA_PLATFORM", platform.toLatin1());
    }
#endif
    QStringList args;
    for (int i = 1; i < argc; ++i) args << QString::fromLocal8Bit(argv[i]);
    args = limcore::CommandLine::withActionLinks(args);
    if (args.contains(Setup::Arg)) return runSetup(argc, argv, args);
    waitForRestartedApp(args);
#ifndef Q_OS_WIN
    if (args.contains(QStringLiteral("--headless"))) return runHeadless(argc, argv);
    // The AppImage is its own installer: run from a download (anywhere but its installed
    // place) it offers to install; the menu entry's "Uninstall" passes --uninstall.
    if (args.contains(QStringLiteral("--uninstall"))) return runSetup(argc, argv, args);
    if (!WindowsSystem::appImage().isEmpty() && !WindowsSystem::isPackaged() && !args.contains(QStringLiteral("--portable"))
        && qEnvironmentVariableIsEmpty("LIMCORE_SELFTEST") && qEnvironmentVariableIsEmpty("LIMCORE_GRAB"))
        return runSetup(argc, argv, args);
#endif
    // A second launch hands its link (or "show the window") to the running app.
    const QString selfTest = qEnvironmentVariable("LIMCORE_SELFTEST");
    QStringList forwarded = args;
    forwarded.removeAll(WindowsSystem::AutostartArg);
    // The self-test and the screen grab run beside an open LimCore, on a copy of its data.
    const bool checking = !selfTest.isEmpty() || !qEnvironmentVariableIsEmpty("LIMCORE_GRAB");
    if (!checking && SingleInstance::forwardToRunning(forwarded)) return 0;
    if (checking) useScratchData();
#ifndef Q_OS_WIN
    if (!checking) takeOverFromHeadless();
#endif
    if (!selfTest.isEmpty()) g_previousHandler = qInstallMessageHandler(selfTestMessages);

    applyStartupSettings();
    QApplication app(argc, argv);
    describeApp();
    // The window hides to the tray; the app quits from the tray menu.
    QApplication::setQuitOnLastWindowClosed(false);

    const bool autostarted = args.contains(WindowsSystem::AutostartArg);
    AppController controller(autostarted);
    Tray tray;
    controller.setTestMode(checking);
    SingleInstance instance;
    if (!checking) instance.listen();
#ifndef Q_OS_WIN
    // The Decky plugin talks to the window too while it's open.
    ControlServer control(&controller);
    if (!checking) control.listen();
#endif

    auto handleArgs = [&controller](const QStringList &list) {
        // The installer closes a running LimCore before it replaces it.
        if (list.contains(QStringLiteral("--quit"))) return controller.quit();
        bool handled = false;
        for (const QString &a : list)
            if (a.contains(QLatin1String("://"))) handled = controller.handleDeepLink(a) || handled;
        if (!handled) controller.requestShow();
    };
    QObject::connect(&instance, &SingleInstance::received, &controller, handleArgs);
    QObject::connect(&tray, &Tray::openRequested, &controller, &AppController::requestShow);
    QObject::connect(&controller, &AppController::notificationRequested, &tray, &Tray::notify);
    QObject::connect(&controller, &AppController::quitRequested, &app, &QApplication::quit);
    QObject::connect(&app, &QApplication::aboutToQuit, &controller, &AppController::shutdown);
    if (!checking) WindowsSystem::registerUrlScheme();

    WindowChrome chrome;
    // Before the window is made: its flags come from Chrome.systemFrame.
    chrome.setSystemFrame(controller.settings()->flag(QStringLiteral("desktop_system_frame")));
    QObject::connect(controller.settings(), &Settings::changed, &chrome, [&chrome, &controller](const QString &key) {
        if (key == QLatin1String("desktop_system_frame")) chrome.setSystemFrame(controller.settings()->flag(key));
    });
    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty(QStringLiteral("App"), &controller);
    engine.addImageProvider(QStringLiteral("appicon"), new AppIconProvider);
    engine.rootContext()->setContextProperty(QStringLiteral("Chrome"), &chrome);
    engine.rootContext()->setContextProperty(QStringLiteral("Tray"), &tray);
    // Cut / Copy / Paste / Select all on a right click in every text field (qml TextEditMenu).
    auto *textMenu = new TextMenuFilter(&app);
    app.installEventFilter(textMenu);
    engine.rootContext()->setContextProperty(QStringLiteral("TextMenu"), textMenu);
    // LIMCORE_GRAB=<folder>: the window walks through its screens and saves a picture of each
    // (checking the interface without a person at the screen).
    engine.rootContext()->setContextProperty(QStringLiteral("grabDir"), qEnvironmentVariable("LIMCORE_GRAB"));
    engine.rootContext()->setContextProperty(QStringLiteral("startHidden"),
                                             autostarted && controller.settings()->flag(QStringLiteral("desktop_start_minimized")));
    QObject::connect(&engine, &QQmlApplicationEngine::objectCreationFailed, &app, [] { QCoreApplication::exit(1); }, Qt::QueuedConnection);
    engine.loadFromModule("LimCore", "Main");
    if (engine.rootObjects().isEmpty()) return 1;
    if (auto *window = qobject_cast<QWindow *>(engine.rootObjects().first())) {
        // The filter first: attach() makes Windows recompute the frame, which it answers.
        app.installNativeEventFilter(&chrome);
        chrome.attach(window);
        controller.watchFrames(window);
        window->installEventFilter(new ZoomWheel(&controller));
    }

    if (!selfTest.isEmpty()) {
        auto *test = new SelfTest(qobject_cast<QQuickWindow *>(engine.rootObjects().first()), &controller, selfTest, &app);
        test->start();
        const int code = app.exec();
        auto mark = [&](const char *step) {
            QFile f(selfTest + QStringLiteral(".exit"));
            if (f.open(QIODevice::Append)) f.write(QByteArray(step) + '\n');
        };
        mark("exec returned");
        delete test;
        mark("test deleted");
        engine.clearComponentCache();
        QObject *root = engine.rootObjects().value(0);
        delete root;
        mark("window deleted");
        return code;
    }
    controller.start();
    // LIMCORE_QUIT_AFTER=<ms>: a normal start and a normal quit, to check shutting down.
    if (const int quitAfter = qEnvironmentVariableIntValue("LIMCORE_QUIT_AFTER"); quitAfter > 0)
        QTimer::singleShot(quitAfter, &app, &QApplication::quit);
    // A link the app was started with (limcore://…).
    for (const QString &a : args)
        if (a.contains(QLatin1String("://"))) controller.handleDeepLink(a);
    return app.exec();
}
