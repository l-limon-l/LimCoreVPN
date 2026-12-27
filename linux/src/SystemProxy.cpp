// The system proxy on Linux: the desktop's own proxy settings, which browsers and most apps
// follow there. KDE Plasma (a Steam Deck's desktop) keeps them in kioslaverc, GNOME and its
// relatives in gsettings; both are set when both are there. As on Windows the previous values
// go to proxy-backup.json first, so they come back after a crash too.
#include "system/ProxySession.h"

#include <QJsonArray>
#include <QJsonObject>
#include <QProcess>
#include <QRegularExpression>
#include <QStandardPaths>

namespace limcore::SystemProxy {

namespace {

const QStringList KdeKeys{QStringLiteral("ProxyType"), QStringLiteral("httpProxy"), QStringLiteral("httpsProxy"), QStringLiteral("ftpProxy"),
                          QStringLiteral("socksProxy"), QStringLiteral("NoProxyFor"), QStringLiteral("Proxy Config Script")};

QString run(const QString &program, const QStringList &args, bool *ok = nullptr)
{
    QProcess p;
    p.start(program, args);
    const bool finished = p.waitForFinished(3000);
    if (!finished && p.state() != QProcess::NotRunning) {
        p.kill();
        p.waitForFinished(1000);
    }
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

QJsonValue kdeRead(const QString &tool, const QString &key)
{
    // An explicitly empty value must not inherit the desktop default on restore.
    const auto missing = QStringLiteral("__LimCore_MissingProxySetting__");
    bool ok = false;
    const auto value = run(tool, {QStringLiteral("--file"), QStringLiteral("kioslaverc"), QStringLiteral("--group"),
                           QStringLiteral("Proxy Settings"), QStringLiteral("--key"), key, QStringLiteral("--default"), missing}, &ok);
    if (!ok) return QJsonValue::Undefined;
    return value == missing ? QJsonValue(QJsonValue::Null) : QJsonValue(value);
}

bool kdeWrite(const QString &tool, const QString &key, const QJsonValue &value)
{
    bool ok = false;
    run(tool, {QStringLiteral("--file"), QStringLiteral("kioslaverc"), QStringLiteral("--group"),
               QStringLiteral("Proxy Settings"), QStringLiteral("--key"), key,
               value.isNull() ? QStringLiteral("--delete") : value.toString()}, &ok);
    return ok;
}

void kdeNotify()
{
    // Running KDE programs re-read the proxy settings on this signal.
    QProcess::startDetached(QStringLiteral("dbus-send"), {QStringLiteral("--type=signal"), QStringLiteral("/KIO/Scheduler"),
                                                          QStringLiteral("org.kde.KIO.Scheduler.reparseSlaveConfiguration"), QStringLiteral("string:")});
}

QString gnomeGet(const QString &gs, const QString &schema, const QString &key)
{
    bool ok = false;
    const auto result = run(gs, {QStringLiteral("get"), schema, key}, &ok);
    return ok ? result : QString();
}

bool gnomeSet(const QString &gs, const QString &schema, const QString &key, const QString &value)
{
    bool ok = false;
    run(gs, {QStringLiteral("set"), schema, key, value}, &ok);
    return ok;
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

class LinuxProxy final : public Backend {
public:
    QJsonObject capture() override
    {
        QJsonObject data;
        const auto read = kread();
        if (!read.isEmpty() && !kwrite().isEmpty()) {
            QJsonObject values;
            for (const auto &key : KdeKeys) {
                const auto value = kdeRead(read, key);
                if (value.isUndefined()) return {};
                values.insert(key, value);
            }
            data.insert(QStringLiteral("kde"), values);
        }
        if (const auto gs = gsettings(); !gs.isEmpty()) {
            QJsonArray values;
            for (const auto &[schema, key] : GnomeKeys) {
                const auto value = gnomeGet(gs, schema, key);
                if (value.isEmpty()) return {};
                values.append(QJsonArray{schema, key, value});
            }
            data.insert(QStringLiteral("gnome"), values);
        }
        return data;
    }

    bool apply(const QJsonObject &before, int httpPort, const QString &bypass) override
    {
        const auto hosts = hostsOf(bypass);
        const auto port = QString::number(httpPort);
        if (before.contains(QStringLiteral("kde"))) {
            const auto kde = kwrite();
            if (kde.isEmpty()) return false;
            for (const char *key : {"httpProxy", "httpsProxy", "ftpProxy"})
                if (!kdeWrite(kde, QLatin1String(key), QStringLiteral("http://127.0.0.1 ") + port)) return false;
            if (!kdeWrite(kde, QStringLiteral("socksProxy"), QJsonValue::Null)
                || !kdeWrite(kde, QStringLiteral("NoProxyFor"), hosts.join(QLatin1Char(',')))
                || !kdeWrite(kde, QStringLiteral("ProxyType"), QStringLiteral("1"))) return false;
            kdeNotify();
        }
        if (before.contains(QStringLiteral("gnome"))) {
            const auto gs = gsettings();
            if (gs.isEmpty()) return false;
            for (const char *schema : {"org.gnome.system.proxy.http", "org.gnome.system.proxy.https"}) {
                if (!gnomeSet(gs, QLatin1String(schema), QStringLiteral("host"), QStringLiteral("'127.0.0.1'"))
                    || !gnomeSet(gs, QLatin1String(schema), QStringLiteral("port"), port)) return false;
            }
            const auto proxy = QStringLiteral("org.gnome.system.proxy");
            if (!gnomeSet(gs, proxy, QStringLiteral("ignore-hosts"), gvariantList(hosts))
                || !gnomeSet(gs, proxy, QStringLiteral("mode"), QStringLiteral("'manual'"))) return false;
            // Some settings backends can exit normally without committing a write.
            if (gnomeGet(gs, proxy, QStringLiteral("mode")) != QLatin1String("'manual'")
                || gnomeGet(gs, QStringLiteral("org.gnome.system.proxy.http"), QStringLiteral("port")) != port) return false;
        }
        return true;
    }

    bool replay(const QJsonObject &before) override
    {
        // Old versions wrote {} on systems with neither desktop available.
        if (before.isEmpty()) return true;
        const auto kde = before.value(QStringLiteral("kde")).toObject();
        const auto gnome = before.value(QStringLiteral("gnome")).toArray();
        if (kde.isEmpty() && gnome.isEmpty()) return false;
        bool ok = true;

        // Restore the two desktops independently. Missing tools must leave a
        // retryable snapshot. Switch the mode only after restoring the servers.
        if (before.contains(QStringLiteral("kde"))) {
            const auto write = kwrite();
            bool valid = !write.isEmpty();
            for (const auto &key : KdeKeys)
                valid &= kde.value(key).isString() || kde.value(key).isNull();
            if (valid) {
                for (auto it = KdeKeys.crbegin(); it != KdeKeys.crend(); ++it)
                    ok &= kdeWrite(write, *it, kde.value(*it));
                kdeNotify();
            } else ok = false;
        }
        if (before.contains(QStringLiteral("gnome"))) {
            const auto gs = gsettings();
            if (gs.isEmpty() || gnome.size() != GnomeKeys.size()) return false;
            for (qsizetype i = 0; i < gnome.size(); ++i) {
                const auto item = gnome.at(i).toArray();
                if (item.size() != 3 || item.at(0).toString() != GnomeKeys.at(i).first
                    || item.at(1).toString() != GnomeKeys.at(i).second || item.at(2).toString().isEmpty()) return false;
            }
            for (qsizetype i = gnome.size(); i-- > 0; ) {
                const auto item = gnome.at(i).toArray();
                const auto &[schema, key] = GnomeKeys.at(i);
                const auto value = item.at(2).toString();
                ok &= gnomeSet(gs, schema, key, value) && gnomeGet(gs, schema, key) == value;
            }
        }
        return ok;
    }
};

}  // namespace

Backend &platformBackend()
{
    static LinuxProxy instance;
    return instance;
}

}  // namespace limcore::SystemProxy
