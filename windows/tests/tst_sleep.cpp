// Sleep and wake (docs/happ-spec/happ-desktop.md A1): noticing them (SleepWatch) and bringing the
// connection back (SleepRecovery), with the connection played by plain fakes.
#include "core/SleepRecovery.h"
#include "core/SleepWatch.h"

#include <QFile>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>
#include <memory>

using namespace limcore;

namespace {

/** The connection SleepRecovery drives: up or down, a tunnel that survived or not, reconnects that work or not. */
struct FakeConnection {
    bool up = true;
    bool alive = true;
    bool reconnectWorks = true;
    QString selected = QStringLiteral("server-1");
    int reconnects = 0;
    int keeps = 0;
    int renewals = 0;
    qint64 now = 1'000'000;

    void attach(SleepRecovery &r)
    {
        r.connectionUp = [this] { return up; };
        r.connected = [this] { return up; };
        r.selectedId = [this] { return selected; };
        r.renewService = [this] { ++renewals; };
        r.tunnelAlive = [this](std::function<void(bool)> done) { done(alive); };
        r.keep = [this] { ++keeps; };
        r.reconnect = [this] {
            ++reconnects;
            up = reconnectWorks;
        };
        r.clock = [this] { return now; };
        r.stage2DelayMs = 30;
        r.attemptCheckMs = 60;
    }
};

}  // namespace

class Sleep : public QObject {
    Q_OBJECT

private slots:
    void initTestCase()
    {
        static QTemporaryDir appData;
        qputenv("APPDATA", QFile::encodeName(appData.path()));
        qputenv("XDG_DATA_HOME", QFile::encodeName(appData.path()));
    }

    // SleepWatch

    void theSystemsNoticesGiveOneWakePerSleep()
    {
        SleepWatch watch;
        qint64 now = 0;
        watch.clock = [&now] { return now; };
        QSignalSpy sleeping(&watch, &SleepWatch::aboutToSleep);
        QSignalSpy woke(&watch, &SleepWatch::woke);
        watch.systemSleeping();
        watch.systemSleeping();
        QCOMPARE(sleeping.count(), 1);
        now = 3'600'000;
        watch.systemResumed();
        // Windows sends both resume kinds: the second is the same wake.
        now += 500;
        watch.systemResumed();
        QCOMPARE(woke.count(), 1);
        QCOMPARE(woke.first().at(0).toULongLong(), 1ull);
        QCOMPARE(woke.first().at(1).toLongLong(), 3'600'000ll);
        // A later sleep gets the next number.
        now += 60'000;
        watch.systemSleeping();
        now += 600'000;
        watch.systemResumed();
        QCOMPARE(woke.count(), 2);
        QCOMPARE(woke.last().at(0).toULongLong(), 2ull);
    }

    void aGapInTheTimerIsAWake()
    {
        SleepWatch watch;
        qint64 now = 0;
        watch.clock = [&now] { return now; };
        QSignalSpy woke(&watch, &SleepWatch::woke);
        watch.start();
        watch.stop();  // the ticks come from the test
        for (int i = 0; i < 5; ++i) {
            now += 5'000;
            watch.tick();
        }
        QCOMPARE(woke.count(), 0);
        now += 31'000;
        watch.tick();
        QCOMPARE(woke.count(), 1);
        // The system's notice right after it is no second wake...
        now += 1'000;
        watch.systemResumed();
        QCOMPARE(woke.count(), 1);
        // ...and a wake by notice leaves no gap for the next tick.
        watch.systemSleeping();
        now += 3'600'000;
        watch.systemResumed();
        QCOMPARE(woke.count(), 2);
        now += 5'000;
        watch.tick();
        QCOMPARE(woke.count(), 2);
    }

    // SleepRecovery

    void aTunnelThatSurvivedIsKept()
    {
        FakeConnection c;
        SleepRecovery r;
        c.attach(r);
        QSignalSpy finished(&r, &SleepRecovery::finished);
        r.sleeping();
        r.woke(1, c.now);
        QVERIFY(r.active());
        QTRY_COMPARE(finished.count(), 1);
        QVERIFY(finished.first().first().toBool());
        QCOMPARE(c.reconnects, 0);
        QCOMPARE(c.keeps, 1);
        QCOMPARE(c.renewals, 1);
        QVERIFY(!r.active());
    }

    void aLostTunnelIsReconnectedToTheSameServer()
    {
        FakeConnection c;
        SleepRecovery r;
        c.attach(r);
        QSignalSpy finished(&r, &SleepRecovery::finished);
        r.sleeping();
        c.alive = false;
        r.woke(1, c.now);
        QTRY_COMPARE(finished.count(), 1);
        QVERIFY(finished.first().first().toBool());
        QCOMPARE(c.reconnects, 1);
        QCOMPARE(c.keeps, 0);
    }

    void threeAttemptsThenAnOrdinaryError()
    {
        FakeConnection c;
        SleepRecovery r;
        c.attach(r);
        QSignalSpy finished(&r, &SleepRecovery::finished);
        r.sleeping();
        c.alive = false;
        c.reconnectWorks = false;
        r.woke(1, c.now);
        QVERIFY(r.active());
        // Checks after 60, 120 and 180 ms (attemptCheckMs × the attempt's number).
        QTRY_COMPARE_WITH_TIMEOUT(finished.count(), 1, 3000);
        QVERIFY(!finished.first().first().toBool());
        QCOMPARE(c.reconnects, 3);
        QVERIFY(!r.active());
        QTest::qWait(300);
        QCOMPARE(c.reconnects, 3);
    }

    void nothingToDoWithoutAConnectionBeforeSleep()
    {
        FakeConnection c;
        c.up = false;
        SleepRecovery r;
        c.attach(r);
        r.sleeping();
        r.woke(1, c.now);
        QVERIFY(!r.active());
        QTest::qWait(200);
        QCOMPARE(c.reconnects, 0);
        QCOMPARE(c.keeps, 0);
    }

    void aWakeWithoutASleepNoticeTakesTheConnectionAsItIs()
    {
        FakeConnection c;
        SleepRecovery r;
        c.attach(r);
        c.alive = false;
        r.woke(1, c.now);  // the timer's gap: no sleeping() before
        QVERIFY(r.active());
        QTRY_COMPARE(c.reconnects, 1);
    }

    void aNewerWakeTakesOver()
    {
        FakeConnection c;
        SleepRecovery r;
        c.attach(r);
        QSignalSpy finished(&r, &SleepRecovery::finished);
        r.sleeping();
        c.alive = false;
        c.reconnectWorks = false;
        r.woke(1, c.now);
        QTRY_COMPARE(c.reconnects, 1);
        // A second wake while the first one's attempts go on (the timer's gap after the notice):
        // the first stops, the second still knows a connection was up before.
        c.reconnectWorks = true;
        r.woke(2, c.now);
        QVERIFY(r.active());
        QTRY_COMPARE(finished.count(), 1);
        QVERIFY(finished.first().first().toBool());
        QTest::qWait(300);
        QCOMPARE(c.reconnects, 2);
        QCOMPARE(finished.count(), 1);
    }

    void stagesThatComeTooLateAreCancelled()
    {
        FakeConnection c;
        SleepRecovery r;
        c.attach(r);
        QSignalSpy finished(&r, &SleepRecovery::finished);
        r.sleeping();
        c.alive = false;
        // The wake was 40 s ago (the event loop got to it late): stage 1 gives up.
        r.woke(1, c.now - 40'000);
        QTRY_COMPARE(finished.count(), 1);
        QCOMPARE(c.renewals, 0);
        QCOMPARE(c.reconnects, 0);
        // Stage 1 in time, stage 2 too late (over 33 s since the wake).
        r.sleeping();
        r.woke(2, c.now - 34'000);
        QTRY_COMPARE(finished.count(), 2);
        QCOMPARE(c.renewals, 1);
        QCOMPARE(c.reconnects, 0);
    }

    void theUserDisconnectingOrChoosingAnotherServerEndsTheAttempts()
    {
        {
            FakeConnection c;
            SleepRecovery r;
            c.attach(r);
            r.sleeping();
            c.alive = false;
            c.reconnectWorks = false;
            r.woke(1, c.now);
            QTRY_COMPARE(c.reconnects, 1);
            r.cancel();
            QVERIFY(!r.active());
            QTest::qWait(400);
            QCOMPARE(c.reconnects, 1);
        }
        {
            FakeConnection c;
            SleepRecovery r;
            c.attach(r);
            QSignalSpy finished(&r, &SleepRecovery::finished);
            r.sleeping();
            c.alive = false;
            c.reconnectWorks = false;
            r.woke(1, c.now);
            QTRY_COMPARE(c.reconnects, 1);
            c.selected = QStringLiteral("server-2");
            QTRY_COMPARE(finished.count(), 1);
            QCOMPARE(c.reconnects, 1);
        }
    }
};

QTEST_GUILESS_MAIN(Sleep)
#include "tst_sleep.moc"
