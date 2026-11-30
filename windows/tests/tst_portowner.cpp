// The port owner lookup and the parts of the "port taken" window (docs/happ-spec/happ-desktop.md A6).
#include "core/ConnectionManager.h"
#include "system/PortOwner.h"

#include <QCoreApplication>
#include <QFile>
#include <QFileInfo>
#include <QTcpServer>
#include <QTemporaryDir>
#include <QTest>

using namespace limcore;

class PortOwnerTest : public QObject {
    Q_OBJECT

private slots:
    void initTestCase()
    {
        static QTemporaryDir appData;
        qputenv("APPDATA", QFile::encodeName(appData.path()));
        qputenv("XDG_DATA_HOME", QFile::encodeName(appData.path()));
    }

    void findsTheProcessListeningOnAPort()
    {
        QTcpServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost, 0));
        const quint16 port = server.serverPort();
        QVERIFY(PortOwner::busy(port));
        const auto owner = PortOwner::find(port);
        QVERIFY(owner.has_value());
        QCOMPARE(owner->pid, QCoreApplication::applicationPid());
        QCOMPARE(QFileInfo(owner->name).completeBaseName(), QStringLiteral("tst_portowner"));
        QVERIFY(!PortOwner::isOurCore(*owner));
        server.close();
        QVERIFY(!PortOwner::busy(port));
        QVERIFY(!PortOwner::find(port).has_value());
    }

    void ourLeftoverCoreIsRecognized()
    {
        QVERIFY(PortOwner::isOurCore({1, QStringLiteral("limcore-core.exe"), {}}));
        QVERIFY(PortOwner::isOurCore({1, QStringLiteral("limcore-core"), {}}));
        QVERIFY(!PortOwner::isOurCore({1, QStringLiteral("nginx.exe"), {}}));
    }

    void endingAProcessThatIsGoneSaysSo()
    {
        const QString error = PortOwner::kill(0x7ffffff0);
        QVERIFY(!error.isEmpty());
        QVERIFY2(error != PortOwner::errorText(123456), qPrintable(error));
    }

    void everyKnownReasonHasItsOwnText()
    {
#ifdef Q_OS_WIN
        const QList<int> codes{2, 5, 32, 193, 225, 1260};
#else
        const QList<int> codes{3, 1, 26, 8};
#endif
        QSet<QString> texts;
        for (int code : codes) texts.insert(PortOwner::errorText(code));
        QCOMPARE(texts.size(), codes.size());
        QVERIFY(PortOwner::errorText(4242).contains(QStringLiteral("4242")));
    }

    void fixedPortsLeaveOutTheWatchdogsInbound()
    {
        const QString config = QStringLiteral(R"({"inbounds":[
            {"tag":"tun-in","protocol":"tun"},
            {"tag":"local-socks","protocol":"socks","port":10808},
            {"tag":"local-http","protocol":"http","port":10809},
            {"tag":"limcore-watch","protocol":"socks","port":41000}]})");
        QCOMPARE(ConnectionManager::fixedInboundPorts(config), (QList<quint16>{10808, 10809}));
    }
};

QTEST_GUILESS_MAIN(PortOwnerTest)
#include "tst_portowner.moc"
