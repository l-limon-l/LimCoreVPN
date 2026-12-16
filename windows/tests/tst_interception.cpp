// B5: telling an interceptor from the TCP table (docs/happ-spec/happ-desktop.md).
#include "system/Interception.h"

#include <QTest>

using namespace limcore::Interception;

class InterceptionTest : public QObject {
    Q_OBJECT

private slots:
    void aLoopbackPortNoneOfOursListensOnIsTheInterceptor()
    {
        const QSet<qint64> ours{100, 200};
        const QSet<quint16> ourPorts{10808, 41000};
        // Our own loopback traffic (sing-box to the core's SOCKS inbound) is fine.
        QCOMPARE(interceptedPort({{200, true, 41000}, {100, false, 443}}, ours, ourPorts), quint16(0));
        // Someone else's connection to a loopback port is none of our business.
        QCOMPARE(interceptedPort({{300, true, 8080}}, ours, ourPorts), quint16(0));
        // The core's connection to the server turned into one to a local filter port.
        QCOMPARE(interceptedPort({{100, false, 443}, {100, true, 9090}}, ours, ourPorts), quint16(9090));
    }

    void detectFindsNothingWithoutOurProcesses()
    {
        QVERIFY(!detect({QStringLiteral("no-such-process-limcore.exe")}).has_value());
    }

    void ignoresAcceptedLocalProxyConnections()
    {
        const QSet<qint64> ours{100};
        const QSet<quint16> listeners{10809};
        const TcpConnection accepted{100, true, 58043, 10809};
        const TcpConnection outgoing{100, true, 9090, 58044};
        QCOMPARE(interceptedPort({accepted}, ours, listeners), quint16(0));
        QCOMPARE(interceptedPort({accepted, outgoing}, ours, listeners), quint16(9090));
    }
};

QTEST_GUILESS_MAIN(InterceptionTest)
#include "tst_interception.moc"
