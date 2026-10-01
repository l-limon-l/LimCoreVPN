#include "system/SystemProxy.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"
#include "system/WindowsSystem.h"

#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QRegularExpression>
#include <QSaveFile>

#include <windows.h>
#include <wininet.h>

namespace limcore::SystemProxy {

namespace {

const QString Key = QStringLiteral("Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings");

/** Networks that never go through the proxy when "bypass local addresses" is on. */
const QStringList Local{
    QStringLiteral("localhost"), QStringLiteral("127.*"), QStringLiteral("10.*"), QStringLiteral("172.16.*"), QStringLiteral("172.17.*"),
    QStringLiteral("172.18.*"), QStringLiteral("172.19.*"), QStringLiteral("172.20.*"), QStringLiteral("172.21.*"), QStringLiteral("172.22.*"),
    QStringLiteral("172.23.*"), QStringLiteral("172.24.*"), QStringLiteral("172.25.*"), QStringLiteral("172.26.*"), QStringLiteral("172.27.*"),
    QStringLiteral("172.28.*"), QStringLiteral("172.29.*"), QStringLiteral("172.30.*"), QStringLiteral("172.31.*"), QStringLiteral("192.168.*"),
    QStringLiteral("<local>"),
};

QString backupFile() { return AppPaths::dataDir() + QStringLiteral("/proxy-backup.json"); }

std::optional<QString> readString(const QString &name) { return WindowsSystem::readString(false, Key, name); }

void writeOrDelete(const QString &name, const QJsonValue &value)
{
    if (value.isString()) WindowsSystem::writeString(Key, name, value.toString());
    else if (readString(name)) WindowsSystem::deleteValue(Key, name);
}

/** Tells running programs (browsers) to re-read the proxy settings. */
void notifyChanged()
{
    InternetSetOptionW(nullptr, INTERNET_OPTION_SETTINGS_CHANGED, nullptr, 0);
    InternetSetOptionW(nullptr, INTERNET_OPTION_REFRESH, nullptr, 0);
}

QJsonValue optional(const std::optional<QString> &value) { return value ? QJsonValue(*value) : QJsonValue(QJsonValue::Null); }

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

void enable(int httpPort, bool bypassLocal, const QString &exceptions)
{
    if (!QFile::exists(backupFile())) {
        const QJsonObject backup{
            {QStringLiteral("enabled"), WindowsSystem::readInt(false, Key, QStringLiteral("ProxyEnable")).value_or(0)},
            {QStringLiteral("server"), optional(readString(QStringLiteral("ProxyServer")))},
            {QStringLiteral("override"), optional(readString(QStringLiteral("ProxyOverride")))},
            {QStringLiteral("autoConfigUrl"), optional(readString(QStringLiteral("AutoConfigURL")))},
        };
        QSaveFile f(backupFile());
        if (f.open(QIODevice::WriteOnly)) {
            f.write(QJsonDocument(backup).toJson(QJsonDocument::Compact));
            f.commit();
        }
    }
    const QString bypass = bypassList(bypassLocal, exceptions);
    WindowsSystem::writeString(Key, QStringLiteral("ProxyServer"), QStringLiteral("127.0.0.1:%1").arg(httpPort));
    WindowsSystem::writeString(Key, QStringLiteral("ProxyOverride"), bypass);
    WindowsSystem::writeInt(Key, QStringLiteral("ProxyEnable"), 1);
    // A PAC script would take precedence over the manual proxy.
    if (readString(QStringLiteral("AutoConfigURL"))) WindowsSystem::deleteValue(Key, QStringLiteral("AutoConfigURL"));
    notifyChanged();
    AppLog::i(QStringLiteral("system proxy set to 127.0.0.1:%1, bypass: %2 entries").arg(httpPort).arg(bypass.isEmpty() ? 0 : bypass.count(QLatin1Char(';')) + 1),
              AppLog::Tag::Proxy);
}

void restore()
{
    QFile file(backupFile());
    if (!file.exists()) return;
    QJsonObject backup;
    if (file.open(QIODevice::ReadOnly)) backup = QJsonDocument::fromJson(file.readAll()).object();
    file.close();
    if (backup.isEmpty()) {
        AppLog::e(QStringLiteral("restoring system proxy: unreadable backup, turning the proxy off"), AppLog::Tag::Proxy);
        WindowsSystem::writeInt(Key, QStringLiteral("ProxyEnable"), 0);
    } else {
        WindowsSystem::writeInt(Key, QStringLiteral("ProxyEnable"), backup.value(QStringLiteral("enabled")).toInt());
        writeOrDelete(QStringLiteral("ProxyServer"), backup.value(QStringLiteral("server")));
        writeOrDelete(QStringLiteral("ProxyOverride"), backup.value(QStringLiteral("override")));
        writeOrDelete(QStringLiteral("AutoConfigURL"), backup.value(QStringLiteral("autoConfigUrl")));
        AppLog::i(QStringLiteral("system proxy restored (enabled=%1, server=%2)")
                      .arg(backup.value(QStringLiteral("enabled")).toInt())
                      .arg(backup.value(QStringLiteral("server")).toString(QStringLiteral("-"))),
                  AppLog::Tag::Proxy);
    }
    notifyChanged();
    file.remove();
}

bool hasStaleBackup() { return QFile::exists(backupFile()); }

}  // namespace limcore::SystemProxy
