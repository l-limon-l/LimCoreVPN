// No process in this suite touches the current user's proxy. Windows uses a
// memory store, optional Linux integration runs in isolated config directories.
#include "system/ProxySession.h"
#include "system/SystemProxy.h"
#ifdef Q_OS_WIN
#include "system/WinInetProxy.h"
#endif

#include <QFile>
#include <QJsonDocument>
#include <QTemporaryDir>
#include <QTest>

using namespace limcore::SystemProxy;

namespace {

struct SimulatedDesktop : Backend {
    int port = 8000, changes = 0;
    bool readable = true, writable = true, canRestore = true;

    QJsonObject capture() override
    {
        if (!readable) return {};
        return {{QStringLiteral("port"), port}};
    }
    bool apply(const QJsonObject &, int value, const QString &) override
    {
        ++changes;
        port = value;
        return writable;
    }
    bool replay(const QJsonObject &before) override
    {
        if (!canRestore || !before.value(QStringLiteral("port")).isDouble()) return false;
        port = before.value(QStringLiteral("port")).toInt();
        return true;
    }
};

#ifdef Q_OS_WIN
struct MemoryRegistry : WinInetStore {
    QJsonObject values;
    QString refused, unreadable;
    int notifications = 0;
    QJsonValue read(const QString &name) override
    {
        if (unreadable == name) return QJsonValue::Undefined;
        if (!values.contains(name)) return QJsonValue::Null;
        return values.value(name);
    }
    bool write(const QString &name, const QJsonValue &value) override
    {
        if (refused == name) {
            refused.clear();
            return false;
        }
        if (value.isNull()) values.remove(name);
        else values.insert(name, value);
        return true;
    }
    void notify() override { ++notifications; }
};
#endif

}  // namespace

class SystemProxyTest : public QObject {
    Q_OBJECT

    QTemporaryDir m_temp;
    QString path() const { return m_temp.filePath(QStringLiteral("proxy-backup.json")); }

private slots:
    void init() { QVERIFY(m_temp.isValid()); }

    void noWritesBeforeSnapshotCommits()
    {
        SimulatedDesktop env;
        const auto missing = m_temp.filePath(QStringLiteral("missing/snapshot"));
        QVERIFY(!Session(env, missing).enable(10809, {}));
        env.readable = false;
        QVERIFY(!Session(env, path()).enable(10809, {}));
        env.readable = true;
        QVERIFY(!Session(env, path()).enable(0, {}));
        QCOMPARE(env.changes, 0);
        QCOMPARE(env.port, 8000);
    }

    void interruptedRestoreIsRetriedOnStartup()
    {
        SimulatedDesktop env;
        QVERIFY(Session(env, path()).enable(10809, {}));
        QCOMPARE(env.port, 10809);
        env.canRestore = false;
        QVERIFY(!Session(env, path()).restore());
        QVERIFY(QFile::exists(path()));
        QVERIFY(!Session(env, path()).enable(10810, {}));
        QCOMPARE(env.changes, 1);
        env.canRestore = true;
        QVERIFY(Session(env, path()).restore());
        QVERIFY(!QFile::exists(path()));
        QCOMPARE(env.port, 8000);
        QVERIFY(Session(env, path()).restore());
    }

    void reapplyNeverOverwritesOriginalSettings()
    {
        SimulatedDesktop env;
        QVERIFY(Session(env, path()).enable(10809, {}));
        QVERIFY(Session(env, path()).enable(10810, {}));
        QCOMPARE(env.port, 10810);
        QVERIFY(Session(env, path()).restore());
        QCOMPARE(env.port, 8000);
    }

    void applyFailureRollsBackPartialChanges()
    {
        SimulatedDesktop env;
        env.writable = false;
        QVERIFY(!Session(env, path()).enable(10809, {}));
        QCOMPARE(env.port, 8000);
        QVERIFY(!QFile::exists(path()));
        env.canRestore = false;
        QVERIFY(!Session(env, path()).enable(10809, {}));
        QVERIFY(QFile::exists(path()));
        env.canRestore = true;
        QVERIFY(Session(env, path()).restore());
        QCOMPARE(env.port, 8000);
    }

    void invalidBackupIsLeftIntact()
    {
        SimulatedDesktop env;
        QFile file(path());
        const QByteArray contents = "{\"port\":8";
        QVERIFY(file.open(QIODevice::WriteOnly));
        QCOMPARE(file.write(contents), contents.size());
        file.close();
        QVERIFY(!Session(env, path()).restore());
        QVERIFY(!Session(env, path()).enable(10809, {}));
        QCOMPARE(env.changes, 0);
        QVERIFY(file.open(QIODevice::ReadOnly));
        QCOMPARE(file.readAll(), contents);
        QVERIFY(file.remove());
    }

#ifdef Q_OS_WIN
    void winInetPacMissingAndEmptyValues()
    {
        MemoryRegistry store;
        WinInetProxy win(store);
        const auto pac = QStringLiteral("AutoConfigURL");
        const auto server = QStringLiteral("ProxyServer");
        const auto enable = QStringLiteral("ProxyEnable");
        store.values = {{pac, QStringLiteral("https://example.test/config.pac")}, {server, QStringLiteral("")}};
        const auto original = store.values;
        Session proxy(win, path());
        QVERIFY(proxy.enable(10809, QStringLiteral("localhost")));
        QCOMPARE(store.values.value(enable).toInt(), 1);
        QCOMPARE(store.values.value(server).toString(), QStringLiteral("127.0.0.1:10809"));
        QVERIFY(!store.values.contains(pac));
        QVERIFY(proxy.restore());
        QCOMPARE(store.values, original);
        QCOMPARE(store.notifications, 2);
        // Earlier backups used 0 for absent ProxyEnable.
        auto before = win.capture();
        before.insert(QStringLiteral("enabled"), 0);
        QVERIFY(win.replay(before));
        QCOMPARE(store.values.value(enable).toInt(-1), 0);
        before.remove(QStringLiteral("server"));
        QVERIFY(!win.replay(before));
        QCOMPARE(store.notifications, 3);
    }

    void winInetWriteFailureRollsBack()
    {
        MemoryRegistry store;
        WinInetProxy win(store);
        Session proxy(win, path());
        const auto enable = QStringLiteral("ProxyEnable");
        store.values = {{enable, 1}, {QStringLiteral("ProxyServer"), QStringLiteral("127.0.0.1:3000")}};
        const auto original = store.values;
        store.unreadable = QStringLiteral("ProxyOverride");
        QVERIFY(!proxy.enable(10809, {}));
        QCOMPARE(store.notifications, 0);
        store.unreadable.clear();
        store.refused = enable;
        QVERIFY(!proxy.enable(10809, {}));
        QCOMPARE(store.values, original);
        QVERIFY(!QFile::exists(path()));
        QVERIFY(proxy.enable(10809, {}));
        store.refused = QStringLiteral("ProxyServer");
        QVERIFY(!proxy.restore());
        QVERIFY(QFile::exists(path()));
        QVERIFY(proxy.restore());
        QCOMPARE(store.values, original);
    }
#else
    void linuxDesktopRoundTrip()
    {
        // This is explicitly opt-in. The backend must use temporary config
        // roots, a private tool directory and a file-backed GNOME store.
        const auto tools = qgetenv("LIMCORE_TEST_PROXY_TOOLS");
        if (tools.isEmpty()) QSKIP("optional isolated KDE/GNOME tools not configured");
        QVERIFY(QDir::isAbsolutePath(QString::fromUtf8(tools)));
        const auto dir = m_temp.path().toUtf8();
        qputenv("HOME", dir);
        qputenv("XDG_CONFIG_HOME", dir);
        qputenv("XDG_CONFIG_DIRS", dir);
        qputenv("GSETTINGS_BACKEND", "keyfile");
        qputenv("PATH", tools);
        qputenv("DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent");
        auto &desktop = platformBackend();
        const auto original = desktop.capture();
        QVERIFY(!original.isEmpty());
        Session proxy(desktop, path());
        QVERIFY(proxy.enable(10809, bypassList(true, QStringLiteral("example.test,10.*"))));
        QVERIFY(desktop.capture() != original);
        // Simulate the desktop's configuration tools missing at log-in.
        qputenv("PATH", dir);
        QVERIFY(!proxy.restore());
        QVERIFY(QFile::exists(path()));
        qputenv("PATH", tools);
        QVERIFY(proxy.restore());
        QCOMPARE(desktop.capture(), original);
        QVERIFY(!QFile::exists(path()));
        qInfo() << "restored desktop backends:" << original.keys();
    }
#endif
};

QTEST_GUILESS_MAIN(SystemProxyTest)
#include "tst_systemproxy.moc"
