#include "system/ProxySession.h"
#include "system/SystemProxy.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"

#include <QFile>
#include <QJsonDocument>
#include <QMutex>
#include <QRegularExpression>
#include <QSaveFile>

namespace limcore::SystemProxy {

namespace {

QMutex changes;

/** Networks that never go through the proxy when "bypass local addresses" is on. */
const QStringList Local{
    QStringLiteral("localhost"), QStringLiteral("127.*"), QStringLiteral("10.*"), QStringLiteral("172.16.*"), QStringLiteral("172.17.*"),
    QStringLiteral("172.18.*"), QStringLiteral("172.19.*"), QStringLiteral("172.20.*"), QStringLiteral("172.21.*"), QStringLiteral("172.22.*"),
    QStringLiteral("172.23.*"), QStringLiteral("172.24.*"), QStringLiteral("172.25.*"), QStringLiteral("172.26.*"), QStringLiteral("172.27.*"),
    QStringLiteral("172.28.*"), QStringLiteral("172.29.*"), QStringLiteral("172.30.*"), QStringLiteral("172.31.*"), QStringLiteral("192.168.*"),
    QStringLiteral("<local>"),
};

QString backupFile() { return AppPaths::dataDir() + QStringLiteral("/proxy-backup.json"); }

bool failed(const QString &reason)
{
    AppLog::e(QStringLiteral("system proxy: ") + reason, AppLog::Tag::Proxy);
    return false;
}

}  // namespace

QString bypassList(bool bypassLocal, const QString &exceptions)
{
    QStringList bypass = bypassLocal ? Local : QStringList();
    for (const QString &e : exceptions.split(QRegularExpression(QStringLiteral("[;\\n,]")))) {
        const QString item = e.trimmed();
        if (!item.isEmpty() && !bypass.contains(item)) bypass << item;
    }
    return bypass.join(QLatin1Char(';'));
}

bool Session::enable(int port, const QString &bypass)
{
    if (port < 1 || port > 65535) return failed(QStringLiteral("invalid HTTP port"));
    // A previous process may have crashed, or have been unable to finish a
    // restore. Never replace that snapshot with another one of our proxy.
    if (!restore()) return false;
    const auto before = m_backend.capture();
    if (before.isEmpty()) return failed(QStringLiteral("could not read desktop proxy settings"));
    const auto data = QJsonDocument(before).toJson(QJsonDocument::Compact);
    QSaveFile file(m_path);
    if (!file.open(QIODevice::WriteOnly) || file.write(data) != data.size() || !file.commit())
        return failed(QStringLiteral("cannot save backup, leaving desktop settings unchanged"));
    if (!m_backend.apply(before, port, bypass)) {
        const bool restored = restore();
        return failed(restored ? QStringLiteral("could not set proxy, rolled back") : QStringLiteral("rollback pending"));
    }
    AppLog::i(QStringLiteral("system proxy set to 127.0.0.1:%1").arg(port), AppLog::Tag::Proxy);
    return true;
}

bool Session::restore()
{
    QFile file(m_path);
    if (!file.exists()) return true;
    if (!file.open(QIODevice::ReadOnly)) return failed(QStringLiteral("cannot open backup"));
    const auto saved = QJsonDocument::fromJson(file.readAll());
    if (file.error() != QFileDevice::NoError || !saved.isObject())
        return failed(QStringLiteral("invalid backup, leaving desktop settings unchanged"));
    file.close();
    if (!m_backend.replay(saved.object()))
        return failed(QStringLiteral("unable to restore settings, keeping backup"));
    if (!file.remove()) return failed(QStringLiteral("cannot clear restored backup"));
    AppLog::i(QStringLiteral("system proxy restored"), AppLog::Tag::Proxy);
    return true;
}

bool enable(int httpPort, bool bypassLocal, const QString &exceptions)
{
    QMutexLocker lock(&changes);
    return Session(platformBackend(), backupFile()).enable(httpPort, bypassList(bypassLocal, exceptions));
}

bool restore()
{
    QMutexLocker lock(&changes);
    return Session(platformBackend(), backupFile()).restore();
}

bool hasStaleBackup() { return QFile::exists(backupFile()); }

}  // namespace limcore::SystemProxy
