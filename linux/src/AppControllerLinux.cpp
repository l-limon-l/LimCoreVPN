// AppController's Linux parts (the Windows ones are at the end of src/app/AppController.cpp).
#include "app/AppController.h"

#include "SteamShortcut.h"
#include "core/AppPaths.h"
#include "core/Lang.h"
#include "system/WindowsSystem.h"

#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QMap>
#include <QProcess>
#include <QQuickWindow>
#include <QThread>
#include <QUrl>

#include <algorithm>
#include <unistd.h>

namespace limcore {

namespace {

QByteArray readProc(const QString &pid, const char *name)
{
    QFile f(QStringLiteral("/proc/%1/%2").arg(pid, QLatin1String(name)));
    return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
}

}  // namespace

QVariantList AppController::runningProcesses() const
{
    // The user's own programs (others' can't be read): Xray's `process` rules match the
    // executable's name or full path. Those with a display are what a person sees as an app.
    const qint64 self = QCoreApplication::applicationPid();
    QMap<QString, QVariantMap> byPath;
    for (const QString &pid : QDir(QStringLiteral("/proc")).entryList(QDir::Dirs)) {
        bool numeric = false;
        if (pid.toLongLong(&numeric) == self || !numeric) continue;
        const QString path = QFileInfo(QStringLiteral("/proc/%1/exe").arg(pid)).symLinkTarget();
        if (path.isEmpty() || path.startsWith(QLatin1String("/tmp/.mount_"))) continue;
        const QString name = QFileInfo(path).fileName().remove(QStringLiteral(" (deleted)"));
        const QByteArray environ = readProc(pid, "environ");
        const bool app = environ.contains("DISPLAY=") || environ.contains("WAYLAND_DISPLAY=");
        QVariantMap &item = byPath[path.toLower()];
        const bool known = item.value(QStringLiteral("app")).toBool();
        item = {{QStringLiteral("name"), name}, {QStringLiteral("path"), path}, {QStringLiteral("app"), app || known}};
    }
    QVariantList list;
    for (const auto &item : std::as_const(byPath)) list << item;
    std::sort(list.begin(), list.end(), [](const QVariant &a, const QVariant &b) {
        return a.toMap().value(QStringLiteral("name")).toString().compare(b.toMap().value(QStringLiteral("name")).toString(), Qt::CaseInsensitive) < 0;
    });
    return list;
}

void AppController::setDarkTitleBar(QWindow *, bool) {}

void AppController::grabWindow(QWindow *window, const QString &path)
{
    if (auto *quick = qobject_cast<QQuickWindow *>(window)) quick->grabWindow().save(path);
}

bool AppController::systemDark() const { return WindowsSystem::systemDark(); }

QString AppController::systemAccent() const { return WindowsSystem::systemAccent(); }

bool AppController::gameMode() const { return WindowsSystem::gameMode(); }

bool AppController::steamDeck() const { return WindowsSystem::steamDeck(); }

void AppController::showKeyboard() { WindowsSystem::showSteamKeyboard(); }

bool AppController::inSteam() const
{
    if (WindowsSystem::gameMode()) return true;
    return SteamShortcut::added(WindowsSystem::installedAppImage());
}

void AppController::addToSteam()
{
    if (m_testMode) return showMessage(QStringLiteral("self-test: would add LimCore to Steam"));
    if (!WindowsSystem::isPackaged())
        return showMessage(Lang::t(QStringLiteral("Сначала установите LimCore"), QStringLiteral("Install LimCore first")));
    if (!SteamShortcut::available()) return showMessage(Lang::t(QStringLiteral("Steam не найден"), QStringLiteral("Steam not found")));
    showMessage(Lang::t(QStringLiteral("Добавляем LimCore в Steam…"), QStringLiteral("Adding LimCore to Steam…")));
    // Steam may have to close first, which takes a few seconds.
    QThread *thread = QThread::create([this] {
        const QString error = SteamShortcut::add(WindowsSystem::installedAppImage());
        QMetaObject::invokeMethod(this, [this, error] {
            showMessage(error.isEmpty() ? Lang::t(QStringLiteral("LimCore добавлен в библиотеку Steam"), QStringLiteral("LimCore is in your Steam library"))
                                        : error);
        }, Qt::QueuedConnection);
    });
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

void AppController::revealFile(const QString &path) const
{
    QProcess::startDetached(QStringLiteral("xdg-open"), {QFileInfo(path).absolutePath()});
}

}  // namespace limcore
