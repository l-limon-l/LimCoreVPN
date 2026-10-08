// The system proxy on Linux: the desktop's own proxy settings, which browsers and most apps
// follow there. KDE Plasma (a Steam Deck's desktop) keeps them in kioslaverc, GNOME and its
// relatives in gsettings; both are set when both are there. As on Windows the previous values
// go to proxy-backup.json first, so they come back after a crash too.
#include "system/SystemProxy.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"

#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QProcess>
#include <QRegularExpression>
#include <QSaveFile>
#include <QStandardPaths>

namespace limcore::SystemProxy {

namespace {

const QStringList Local{
    QStringLiteral("localhost"), QStringLiteral("127.*"), QStringLiteral("10.*"), QStringLiteral("172.16.*"), QStringLiteral("172.17.*"),
    QStringLiteral("172.18.*"), QStringLiteral("172.19.*"), QStringLiteral("172.20.*"), QStringLiteral("172.21.*"), QStringLiteral("172.22.*"),
    QStringLiteral("172.23.*"), QStringLiteral("172.24.*"), QStringLiteral("172.25.*"), QStringLiteral("172.26.*"), QStringLiteral("172.27.*"),
    QStringLiteral("172.28.*"), QStringLiteral("172.29.*"), QStringLiteral("172.30.*"), QStringLiteral("172.31.*"), QStringLiteral("192.168.*"),
    QStringLiteral("<local>"),
};

const QStringList KdeKeys{QStringLiteral("ProxyType"), QStringLiteral("httpProxy"), QStringLiteral("httpsProxy"), QStringLiteral("ftpProxy"),
                          QStringLiteral("socksProxy"), QStringLiteral("NoProxyFor"), QStringLiteral("Proxy Config Script")};

QString backupFile() { return AppPaths::dataDir() + QStringLiteral("/proxy-backup.json"); }

QString run(const QString &program, const QStringList &args, bool *ok = nullptr)
{
    QProcess p;
    p.start(program, args);
    const bool finished = p.waitForFinished(5000);
    if (ok) *ok = finished && p.exitStatus() == QProcess::NormalExit && p.exitCode() == 0;
    return QString::fromUtf8(p.readAllStandardOutput()).trimmed();
}

QString tool(const QStringList &names)
{
    for (const QString &name : names)
        if (const QString path = QStandardPaths::findExecutable(name); !path.isEmpty()) return path;
    return {};
}

QString kwrite() { return tool({QStringLiteral("kwriteconfig6"), QStringLiteral("kwriteconfig5")}); }
QString kread() { return tool({QStringLiteral("kreadconfig6"), QStringLiteral("kreadconfig5")}); }
QString gsettings()
{
    const QString path = tool({QStringLiteral("gsettings")});
    if (path.isEmpty()) return {};
    bool ok = false;
    run(path, {QStringLiteral("get"), QStringLiteral("org.gnome.system.proxy"), QStringLiteral("mode")}, &ok);
    return ok ? path : QString();
}

QString kdeRead(const QString &key)
{
    return run(kread(), {QStringLiteral("--file"), QStringLiteral("kioslaverc"), QStringLiteral("--group"), QStringLiteral("Proxy Settings"),
                         QStringLiteral("--key"), key});
}

void kdeWrite(const QString &key, const QString &value)
{
    QStringList args{QStringLiteral("--file"), QStringLiteral("kioslaverc"), QStringLiteral("--group"), QStringLiteral("Proxy Settings"),
                     QStringLiteral("--key"), key};
    if (value.isNull()) args << QStringLiteral("--delete");
    else args << value;
    run(kwrite(), args);
}

void kdeNotify()
{
    // Running KDE programs re-read the proxy settings on this signal.
    QProcess::startDetached(QStringLiteral("dbus-send"), {QStringLiteral("--type=signal"), QStringLiteral("/KIO/Scheduler"),
                                                          QStringLiteral("org.kde.KIO.Scheduler.reparseSlaveConfiguration"), QStringLiteral("string:")});
}

QString gnomeGet(const QString &gs, const QString &schema, const QString &key)
{
    return run(gs, {QStringLiteral("get"), schema, key});
}

void gnomeSet(const QString &gs, const QString &schema, const QString &key, const QString &value)
{
    run(gs, {QStringLiteral("set"), schema, key, value});
}

/** "localhost;127.*;<local>" as GNOME's ignore-hosts list and KDE's NoProxyFor. */
QStringList hostsOf(const QString &bypass)
{
    QStringList hosts;
    for (QString item : bypass.split(QLatin1Char(';'), Qt::SkipEmptyParts)) {
        if (item == QLatin1String("<local>")) continue;
        static const QRegularExpression octets(QStringLiteral("^(\\d+)\\.\\*$|^(\\d+)\\.(\\d+)\\.\\*$"));
        const auto m = octets.match(item);
        if (m.hasMatch()) item = m.captured(1).isEmpty() ? m.captured(2) + QLatin1Char('.') + m.captured(3) + QStringLiteral(".0.0/16")
                                                          : m.captured(1) + QStringLiteral(".0.0.0/8");
        if (!hosts.contains(item)) hosts << item;
    }
    if (bypass.contains(QLatin1String("<local>")) && !hosts.contains(QLatin1String("::1"))) hosts << QStringLiteral("::1");
    return hosts;
}

QString gvariantList(const QStringList &items)
{
    QStringList quoted;
    for (const QString &i : items) quoted << QLatin1Char('\'') + QString(i).replace(QLatin1Char('\''), QString()) + QLatin1Char('\'');
    return QLatin1Char('[') + quoted.join(QStringLiteral(", ")) + QLatin1Char(']');
}

const QList<QPair<QString, QString>> GnomeKeys{
    {QStringLiteral("org.gnome.system.proxy"), QStringLiteral("mode")},
    {QStringLiteral("org.gnome.system.proxy"), QStringLiteral("ignore-hosts")},
    {QStringLiteral("org.gnome.system.proxy.http"), QStringLiteral("host")},
    {QStringLiteral("org.gnome.system.proxy.http"), QStringLiteral("port")},
    {QStringLiteral("org.gnome.system.proxy.https"), QStringLiteral("host")},
    {QStringLiteral("org.gnome.system.proxy.https"), QStringLiteral("port")},
};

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
    const QString kde = kwrite().isEmpty() || kread().isEmpty() ? QString() : kwrite();
    const QString gs = gsettings();
    if (!QFile::exists(backupFile())) {
        QJsonObject backup;
        if (!kde.isEmpty()) {
            QJsonObject values;
            for (const QString &key : KdeKeys) values.insert(key, kdeRead(key));
            backup.insert(QStringLiteral("kde"), values);
        }
        if (!gs.isEmpty()) {
            QJsonArray values;
            for (const auto &[schema, key] : GnomeKeys) values << QJsonArray{schema, key, gnomeGet(gs, schema, key)};
            backup.insert(QStringLiteral("gnome"), values);
        }
        QSaveFile f(backupFile());
        if (f.open(QIODevice::WriteOnly)) {
            f.write(QJsonDocument(backup).toJson(QJsonDocument::Compact));
            f.commit();
        }
    }
    const QStringList hosts = hostsOf(bypassList(bypassLocal, exceptions));
    const QString port = QString::number(httpPort);
    if (!kde.isEmpty()) {
        kdeWrite(QStringLiteral("ProxyType"), QStringLiteral("1"));
        for (const char *key : {"httpProxy", "httpsProxy", "ftpProxy"}) kdeWrite(QLatin1String(key), QStringLiteral("http://127.0.0.1 ") + port);
        kdeWrite(QStringLiteral("socksProxy"), QString());
        kdeWrite(QStringLiteral("NoProxyFor"), hosts.join(QLatin1Char(',')));
        kdeNotify();
    }
    if (!gs.isEmpty()) {
        for (const char *schema : {"org.gnome.system.proxy.http", "org.gnome.system.proxy.https"}) {
            gnomeSet(gs, QLatin1String(schema), QStringLiteral("host"), QStringLiteral("'127.0.0.1'"));
            gnomeSet(gs, QLatin1String(schema), QStringLiteral("port"), port);
        }
        gnomeSet(gs, QStringLiteral("org.gnome.system.proxy"), QStringLiteral("ignore-hosts"), gvariantList(hosts));
        gnomeSet(gs, QStringLiteral("org.gnome.system.proxy"), QStringLiteral("mode"), QStringLiteral("'manual'"));
    }
    if (kde.isEmpty() && gs.isEmpty()) {
        AppLog::e(QStringLiteral("system proxy: neither KDE's nor GNOME's settings found; set 127.0.0.1:%1 in the apps").arg(httpPort), AppLog::Tag::Proxy);
        return;
    }
    AppLog::i(QStringLiteral("system proxy set to 127.0.0.1:%1 (%2), bypass: %3 entries")
                  .arg(httpPort)
                  .arg(QStringList{kde.isEmpty() ? QString() : QStringLiteral("KDE"), gs.isEmpty() ? QString() : QStringLiteral("GNOME")}
                           .filter(QRegularExpression(QStringLiteral("."))).join(QStringLiteral(", ")))
                  .arg(hosts.size()),
              AppLog::Tag::Proxy);
}

void restore()
{
    QFile file(backupFile());
    if (!file.exists()) return;
    QJsonObject backup;
    if (file.open(QIODevice::ReadOnly)) backup = QJsonDocument::fromJson(file.readAll()).object();
    file.close();
    const QJsonObject kde = backup.value(QStringLiteral("kde")).toObject();
    if (!kde.isEmpty() && !kwrite().isEmpty()) {
        for (const QString &key : KdeKeys) {
            const QString value = kde.value(key).toString();
            // Unset before: deleted again, so KDE's defaults apply.
            kdeWrite(key, value.isEmpty() ? QString() : value);
        }
        if (kde.value(QStringLiteral("ProxyType")).toString().isEmpty()) kdeWrite(QStringLiteral("ProxyType"), QStringLiteral("0"));
        kdeNotify();
    }
    const QJsonArray gnome = backup.value(QStringLiteral("gnome")).toArray();
    if (const QString gs = gsettings(); !gnome.isEmpty() && !gs.isEmpty()) {
        // The mode last, so nothing points at a half-restored proxy.
        for (qsizetype i = gnome.size() - 1; i >= 0; --i) {
            const QJsonArray item = gnome.at(i).toArray();
            const QString value = item.at(2).toString();
            if (!value.isEmpty()) gnomeSet(gs, item.at(0).toString(), item.at(1).toString(), value);
        }
    }
    if (backup.isEmpty()) AppLog::e(QStringLiteral("restoring system proxy: unreadable backup"), AppLog::Tag::Proxy);
    else AppLog::i(QStringLiteral("system proxy restored"), AppLog::Tag::Proxy);
    file.remove();
}

bool hasStaleBackup() { return QFile::exists(backupFile()); }

}  // namespace limcore::SystemProxy
