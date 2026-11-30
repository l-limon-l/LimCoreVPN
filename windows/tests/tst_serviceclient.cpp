// The app's side of the service protocol of docs/happ-spec/happ-desktop.md A3 (hello, heartbeat,
// events, restart after an update) against a fake service on a local socket.
#include "core/ConnectionManager.h"
#include "core/CoreClient.h"

#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLocalServer>
#include <QLocalSocket>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>
#include <QUuid>
#include <functional>

using namespace limcore;

namespace {

/** One request per connection, as the real service: answers hello, heartbeat and version. */
class FakeService : public QObject {
public:
    QString name = QStringLiteral("limcore-test-") + QUuid::createUuid().toString(QUuid::Id128).left(12);
    bool knowsHello = true;
    bool elevated = true;
    bool restarting = false;
    int hellos = 0;
    int heartbeats = 0;
    QJsonObject lastHello;
    QJsonObject lastHeartbeat;
    quint64 seq = 7;
    QJsonArray events;

    FakeService()
    {
        connect(&m_server, &QLocalServer::newConnection, this, [this] {
            while (QLocalSocket *socket = m_server.nextPendingConnection()) {
                connect(socket, &QLocalSocket::readyRead, socket, [this, socket] {
                    if (!socket->canReadLine()) return;
                    const QJsonObject req = QJsonDocument::fromJson(socket->readLine()).object();
                    socket->write(QJsonDocument(answer(req)).toJson(QJsonDocument::Compact) + '\n');
                    socket->flush();
                    socket->disconnectFromServer();
                });
                connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);
            }
        });
    }
    bool start()
    {
        QLocalServer::removeServer(name);
        return m_server.listen(name);
    }
    void stop() { m_server.close(); }
    /** An event the next heartbeat hands out. */
    void push(const QString &kind, const QString &detail)
    {
        ++seq;
        events << QJsonObject{{QStringLiteral("seq"), qint64(seq)}, {QStringLiteral("kind"), kind}, {QStringLiteral("detail"), detail}};
    }

private:
    QJsonObject answer(const QJsonObject &req)
    {
        const QString method = req.value(QStringLiteral("method")).toString();
        QJsonObject resp{{QStringLiteral("id"), req.value(QStringLiteral("id"))}};
        if (method == QLatin1String("hello")) {
            if (!knowsHello) {
                resp.insert(QStringLiteral("error"), QStringLiteral("unknown method \"hello\""));
                return resp;
            }
            ++hellos;
            lastHello = req;
            resp.insert(QStringLiteral("result"), QJsonObject{{QStringLiteral("build"), QStringLiteral("service-build")},
                                                              {QStringLiteral("elevated"), elevated},
                                                              {QStringLiteral("restarting"), restarting},
                                                              {QStringLiteral("seq"), qint64(seq)}});
        } else if (method == QLatin1String("heartbeat")) {
            if (!knowsHello) {
                resp.insert(QStringLiteral("error"), QStringLiteral("unknown method \"heartbeat\""));
                return resp;
            }
            ++heartbeats;
            lastHeartbeat = req;
            const quint64 since = quint64(req.value(QStringLiteral("seq")).toInteger());
            QJsonArray fresh;
            for (const auto &e : events)
                if (quint64(e.toObject().value(QStringLiteral("seq")).toInteger()) > since) fresh << e;
            resp.insert(QStringLiteral("result"), QJsonObject{{QStringLiteral("seq"), qint64(seq)}, {QStringLiteral("events"), fresh}});
        } else {
            resp.insert(QStringLiteral("result"), QJsonObject{{QStringLiteral("xray"), QStringLiteral("test")}});
        }
        return resp;
    }
    QLocalServer m_server;
};

void fast(CoreClient &client, const FakeService &service)
{
    client.setPipeName(service.name);
    client.heartbeatMs = 100;
    client.restartPollMs = 100;
    client.build = QStringLiteral("app-build");
}

}  // namespace

class ServiceClient : public QObject {
    Q_OBJECT

private slots:
    void initTestCase()
    {
        static QTemporaryDir appData;
        qputenv("APPDATA", QFile::encodeName(appData.path()));
        qputenv("XDG_DATA_HOME", QFile::encodeName(appData.path()));
    }

    void helloThenHeartbeatsCarryTheEventsOnce()
    {
        FakeService service;
        QVERIFY(service.start());
        // An event from before the app said hello is not its business.
        service.push(QStringLiteral("tunnelStopped"), QStringLiteral("old"));
        CoreClient client;
        fast(client, service);
        QSignalSpy events(&client, &CoreClient::serviceEvent);
        client.useService(true);
        QTRY_COMPARE(service.hellos, 1);
        QCOMPARE(service.lastHello.value(QStringLiteral("build")).toString(), QStringLiteral("app-build"));
        const QString clientId = service.lastHello.value(QStringLiteral("client")).toString();
        QVERIFY(!clientId.isEmpty());
        QTRY_VERIFY(service.heartbeats >= 3);
        QCOMPARE(service.lastHeartbeat.value(QStringLiteral("client")).toString(), clientId);
        QCOMPARE(events.count(), 0);
        service.push(QStringLiteral("tunnelDied"), QStringLiteral("sing-box exited"));
        QTRY_COMPARE(events.count(), 1);
        QCOMPARE(events.first().at(0).toString(), QStringLiteral("tunnelDied"));
        QCOMPARE(events.first().at(1).toString(), QStringLiteral("sing-box exited"));
        const int beats = service.heartbeats;
        QTRY_VERIFY(service.heartbeats >= beats + 3);
        QCOMPARE(events.count(), 1);
        QVERIFY(client.serviceElevated());
    }

    void aServiceThatGoesAwayIsReportedOnce()
    {
        FakeService service;
        QVERIFY(service.start());
        CoreClient client;
        fast(client, service);
        QSignalSpy lost(&client, &CoreClient::serviceLost);
        client.useService(true);
        QTRY_VERIFY(service.heartbeats >= 2);
        service.stop();
        QTRY_COMPARE_WITH_TIMEOUT(lost.count(), 1, 15000);
        QVERIFY(!lost.first().at(0).toBool());  // gone, not hung
        QTest::qWait(1500);
        QCOMPARE(lost.count(), 1);
    }

    void anOlderServiceGetsNoHeartbeats()
    {
        FakeService service;
        service.knowsHello = false;
        QVERIFY(service.start());
        CoreClient client;
        fast(client, service);
        QSignalSpy lost(&client, &CoreClient::serviceLost);
        client.useService(true);
        QTest::qWait(800);
        QCOMPARE(service.heartbeats, 0);
        QCOMPARE(lost.count(), 0);
    }

    void aServiceWithoutRightsIsKnown()
    {
        FakeService service;
        service.elevated = false;
        QVERIFY(service.start());
        CoreClient client;
        fast(client, service);
        client.useService(true);
        QTRY_VERIFY(!client.serviceElevated());
    }

    void restartIntoTheUpdatedCore()
    {
        FakeService service;
        service.restarting = true;
        QVERIFY(service.start());
        CoreClient client;
        fast(client, service);
        QSignalSpy restarted(&client, &CoreClient::serviceRestarted);
        client.useService(true);
        QTRY_COMPARE(service.hellos, 1);
        // The old service goes, the new one comes a moment later.
        service.stop();
        QTest::qWait(600);
        service.restarting = false;
        QVERIFY(service.start());
        QTRY_COMPARE_WITH_TIMEOUT(restarted.count(), 1, 10000);
        QVERIFY(restarted.first().at(0).toBool());
        // Hello again to the new service, heartbeats go on.
        QTRY_COMPARE(service.hellos, 2);
        QTRY_VERIFY(service.heartbeats >= 2);
    }

    void aServiceThatDoesntComeBackIsReported()
    {
        FakeService service;
        service.restarting = true;
        QVERIFY(service.start());
        CoreClient client;
        fast(client, service);
        client.restartPolls = 8;
        QSignalSpy restarted(&client, &CoreClient::serviceRestarted);
        client.useService(true);
        QTRY_COMPARE(service.hellos, 1);
        service.stop();
        QTRY_COMPARE_WITH_TIMEOUT(restarted.count(), 1, 15000);
        QVERIFY(!restarted.first().at(0).toBool());
    }

    void serviceErrorsGetTheirOwnTexts()
    {
        const QString hung = ConnectionManager::serviceErrorText(CoreClient::ServiceTimeoutError);
        const QString gone = ConnectionManager::serviceErrorText(CoreClient::ServiceUnavailableError + QStringLiteral("The pipe is busy (231)"));
        QCOMPARE(hung, ConnectionManager::serviceHungText());
        QVERIFY(gone.contains(QStringLiteral("231")));
        QVERIFY(gone != hung);
        QCOMPARE(ConnectionManager::serviceErrorText(QStringLiteral("xray: bad config")), QStringLiteral("xray: bad config"));
        QSet<QString> texts{hung, gone, ConnectionManager::serviceStoppedText({}), ConnectionManager::serviceStoppedText(QStringLiteral("system shutdown")),
                            ConnectionManager::serviceNoRightsText(), ConnectionManager::serviceRestartFailedText()};
        QCOMPARE(texts.size(), 6);
    }
};

QTEST_GUILESS_MAIN(ServiceClient)
#include "tst_serviceclient.moc"
