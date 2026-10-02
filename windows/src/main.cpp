#include "app/AppController.h"
#include "app/Tray.h"
#include "core/AppPaths.h"
#include "system/SingleInstance.h"
#include "system/WindowsSystem.h"

#include <QApplication>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickWindow>
#include <QSGRendererInterface>

using namespace limcore;

namespace {

/** Settings that apply before the interface exists: its scale and graphics backend. */
void applyStartupSettings()
{
    QFile f(AppPaths::dataDir() + QStringLiteral("/settings.json"));
    if (!f.open(QIODevice::ReadOnly)) return;
    const QJsonObject s = QJsonDocument::fromJson(f.readAll()).object();
    const int scale = s.value(QStringLiteral("desktop_ui_scale")).toInt(100);
    if (scale != 100 && scale >= 50 && scale <= 300) qputenv("QT_SCALE_FACTOR", QByteArray::number(scale / 100.0));
    const QString api = s.value(QStringLiteral("desktop_render_api")).toString();
    if (api == QLatin1String("DIRECT3D")) QQuickWindow::setGraphicsApi(QSGRendererInterface::Direct3D11);
    else if (api == QLatin1String("OPENGL")) QQuickWindow::setGraphicsApi(QSGRendererInterface::OpenGL);
    else if (api == QLatin1String("SOFTWARE")) QQuickWindow::setGraphicsApi(QSGRendererInterface::Software);
}

}  // namespace

int main(int argc, char *argv[])
{
    QStringList args;
    for (int i = 1; i < argc; ++i) args << QString::fromLocal8Bit(argv[i]);
    // A second launch hands its link (or "show the window") to the running app.
    QStringList forwarded = args;
    forwarded.removeAll(WindowsSystem::AutostartArg);
    if (SingleInstance::forwardToRunning(forwarded)) return 0;

    applyStartupSettings();
    QApplication app(argc, argv);
    QApplication::setApplicationName(QStringLiteral("LimCore"));
    QApplication::setOrganizationName(QStringLiteral("LimCore"));
    QApplication::setApplicationVersion(QStringLiteral(LIMCORE_VERSION));
    QApplication::setWindowIcon(QIcon(QStringLiteral(":/qt/qml/LimCore/resources/limcore.png")));
    // The window hides to the tray; the app quits from the tray menu.
    QApplication::setQuitOnLastWindowClosed(false);

    const bool autostarted = args.contains(WindowsSystem::AutostartArg);
    AppController controller(autostarted);
    Tray tray;
    SingleInstance instance;
    instance.listen();

    auto handleArgs = [&controller](const QStringList &list) {
        bool handled = false;
        for (const QString &a : list)
            if (a.contains(QLatin1String("://"))) handled = controller.handleDeepLink(a) || handled;
        if (!handled) controller.requestShow();
    };
    QObject::connect(&instance, &SingleInstance::received, &controller, handleArgs);
    QObject::connect(&tray, &Tray::openRequested, &controller, &AppController::requestShow);
    QObject::connect(&controller, &AppController::quitRequested, &app, &QApplication::quit);
    QObject::connect(&app, &QApplication::aboutToQuit, &controller, &AppController::shutdown);
    WindowsSystem::registerUrlScheme();

    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty(QStringLiteral("App"), &controller);
    engine.rootContext()->setContextProperty(QStringLiteral("Tray"), &tray);
    // LIMCORE_GRAB=<folder>: the window walks through its screens and saves a picture of each
    // (checking the interface without a person at the screen).
    engine.rootContext()->setContextProperty(QStringLiteral("grabDir"), qEnvironmentVariable("LIMCORE_GRAB"));
    engine.rootContext()->setContextProperty(QStringLiteral("startHidden"),
                                             autostarted && controller.settings()->flag(QStringLiteral("desktop_start_minimized")));
    QObject::connect(&engine, &QQmlApplicationEngine::objectCreationFailed, &app, [] { QCoreApplication::exit(1); }, Qt::QueuedConnection);
    engine.loadFromModule("LimCore", "Main");
    if (engine.rootObjects().isEmpty()) return 1;

    controller.start();
    // A link the app was started with (limcore://…).
    for (const QString &a : args)
        if (a.contains(QLatin1String("://"))) controller.handleDeepLink(a);
    return app.exec();
}
