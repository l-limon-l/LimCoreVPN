// Subscription errors in words, saved servers kept, duplicates dropped (docs/happ-spec/happ-desktop.md B1).
#include "data/ProfileRepository.h"

#include <QElapsedTimer>
#include <QFile>
#include <QNetworkReply>
#include <QSignalSpy>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTemporaryDir>
#include <QTest>

using namespace limcore;

namespace {

/** Answers every request with [response] (a whole HTTP response); "/r<N>" redirects to "/r<N-1>". */
class FakeHttp : public QObject {
public:
    QByteArray response;
    /** Answers for particular paths; others get [response]. */
    QMap<QByteArray, QByteArray> byPath;
    FakeHttp()
    {
        QVERIFY(m_server.listen(QHostAddress::LocalHost, 0));
        connect(&m_server, &QTcpServer::newConnection, this, [this] {
            while (QTcpSocket *socket = m_server.nextPendingConnection()) {
                connect(socket, &QTcpSocket::readyRead, socket, [this, socket] {
                    const QByteArray request = socket->readAll();
                    const QByteArray path = request.split(' ').value(1);
                    if (path.startsWith("/r") && path.mid(2).toInt() > 0)
                        socket->write("HTTP/1.1 302 Found\r\nLocation: /r" + QByteArray::number(path.mid(2).toInt() - 1) + "\r\nContent-Length: 0\r\n\r\n");
                    else
                        socket->write(byPath.value(path, response));
                    socket->disconnectFromHost();
                });
                connect(socket, &QTcpSocket::disconnected, socket, &QObject::deleteLater);
            }
        });
    }
    QString url(const QString &path = QStringLiteral("/sub")) const { return QStringLiteral("http://127.0.0.1:%1%2").arg(m_server.serverPort()).arg(path); }

private:
    QTcpServer m_server;
};

QByteArray ok(const QByteArray &body)
{
    return "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + QByteArray::number(body.size()) + "\r\n\r\n" + body;
}

const QByteArray Link = "vless://11111111-2222-3333-4444-555555555555@srv.example.com:443?type=tcp&security=tls&sni=srv.example.com#Finland";

}  // namespace

class SubErrors : public QObject {
    Q_OBJECT

private slots:
    void initTestCase()
    {
        static QTemporaryDir appData;
        qputenv("APPDATA", QFile::encodeName(appData.path()));
        qputenv("XDG_DATA_HOME", QFile::encodeName(appData.path()));
    }

    void texts()
    {
        namespace E = SubscriptionErrors;
        QVERIFY(E::badUrl(QStringLiteral("https://sub.example.com/abc")).isEmpty());
        QVERIFY(E::badUrl(QStringLiteral("ftp://sub.example.com/abc")).contains(QStringLiteral("ftp://")));
        QVERIFY(!E::badUrl(QStringLiteral("not a link")).isEmpty());
        QVERIFY(!E::badUrl(QStringLiteral("https://")).isEmpty());
        QSet<QString> names;
        for (int code : {400, 401, 403, 404, 405, 406, 408, 409, 410, 413, 414, 415, 429, 500, 501, 502, 503, 504, 599}) names.insert(E::statusName(code));
        QCOMPARE(names.size(), 19);
        QVERIFY(E::forStatus(404, {}, {}).contains(QStringLiteral("404")));
        QVERIFY(!E::forStatus(403, {}, {}).contains(QStringLiteral("403")));  // its own sentence
        QCOMPARE(E::forStatus(403, {{"x-hwid-mismatch", "true"}}, {}), E::forStatus(401, {}, "HWID does not match"));
        QVERIFY(E::forStatus(403, {{"x-hwid-limit", "true"}}, {}) != E::forStatus(403, {}, {}));
        QVERIFY(E::forNetwork(QNetworkReply::TooManyRedirectsError, {}) != E::forNetwork(QNetworkReply::InsecureRedirectError, {}));
        QCOMPARE(E::forNetwork(QNetworkReply::OperationCanceledError, {}), E::forNetwork(QNetworkReply::TimeoutError, {}));
        QVERIFY(E::forNetwork(QNetworkReply::HostNotFoundError, QStringLiteral("Host x not found")).contains(QStringLiteral("Host x not found")));
    }

    void pasteReasons()
    {
        namespace I = ImportErrors;
        QCOMPARE(I::reason(QStringLiteral("  ")), I::emptyClipboard());
        QSet<QString> reasons;
        for (const char *text : {"https://bad link", "limcore://nonsense", "happ://routing/add/@@@", "vless://broken", "vmess://broken", "ss://x",
                                 "socks://x", "trojan://x", "[1, 2", "{\"bad\": ", "hello world"})
            reasons.insert(I::reason(QString::fromLatin1(text)));
        QCOMPARE(reasons.size(), 11);
        QVERIFY(I::reason(QStringLiteral("vless://x")).contains(QStringLiteral("VLESS")));
        QVERIFY(I::reason(QStringLiteral("trojan://x\nvless://y")).contains(QStringLiteral("Trojan")));  // by the first link
    }

    void errorsFromTheServerAndSavedServersKept()
    {
        QTemporaryDir dir;
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{QStringLiteral("h"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")});
        FakeHttp http;
        http.response = ok(Link + "\n" + Link + "\n" + Link + "2\n");
        QString error = QStringLiteral("pending");
        repository.addSubscription(http.url(), Subscription{}, [&error](const QString &e) { error = e; });
        QTRY_VERIFY(error != QStringLiteral("pending"));
        QVERIFY2(error.isEmpty(), qPrintable(error));
        // The first link twice: one server; the third differs by name.
        QCOMPARE(repository.data().profiles.size(), 2);
        const QString id = repository.data().subscriptions.first().id;

        auto refreshError = [&]() {
            QString e = QStringLiteral("pending");
            repository.refresh(id, [&e](const QString &x) { e = x; });
            [&]() { QTRY_VERIFY_WITH_TIMEOUT(e != QStringLiteral("pending"), 15000); }();
            return e;
        };
        http.response = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n";
        QCOMPARE(refreshError(), SubscriptionErrors::forStatus(403, {}, {}));
        QCOMPARE(repository.data().profiles.size(), 2);
        http.response = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n";
        QVERIFY(refreshError().contains(QStringLiteral("502")));
        http.response = ok("garbage that is no server");
        QVERIFY(!refreshError().isEmpty());
        QCOMPARE(repository.data().profiles.size(), 2);
    }

    // Part D (Happ 4.8.3): a subscription that moves (new-url) is downloaded from the new address at
    // once, so the new answer's servers apply now.
    void aMovedSubscriptionComesFromItsNewAddressAtOnce()
    {
        QTemporaryDir dir;
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{QStringLiteral("h"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")});
        FakeHttp http;
        http.response = ok(Link);
        QString e = QStringLiteral("pending");
        repository.addSubscription(http.url(), Subscription{}, [&e](const QString &x) { e = x; });
        QTRY_VERIFY(e != QStringLiteral("pending"));
        const QString id = repository.data().subscriptions.first().id;
        const QByteArray moved = Link.left(Link.indexOf('#')) + "#Sweden";
        http.response = "HTTP/1.1 200 OK\r\nnew-url: " + http.url(QStringLiteral("/new")).toUtf8() + "\r\nContent-Length: " + QByteArray::number(Link.size()) + "\r\n\r\n" + Link;
        http.byPath.insert("/new", ok(moved));
        e = QStringLiteral("pending");
        repository.refresh(id, [&e](const QString &x) { e = x; });
        QTRY_VERIFY_WITH_TIMEOUT(e != QStringLiteral("pending"), 15000);
        QVERIFY2(e.isEmpty(), qPrintable(e));
        QCOMPARE(repository.subscription(id)->url, http.url(QStringLiteral("/new")));
        QCOMPARE(repository.data().profiles.size(), 1);
        QCOMPARE(repository.data().profiles.first().name, QStringLiteral("Sweden"));
        QVERIFY(repository.refreshing().isEmpty());
    }

    // Part D: servers sharing a name stay separate, and the selected one stays selected after an update.
    void sameNamesStaySeparateAndTheSelectionStays()
    {
        QTemporaryDir dir;
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{QStringLiteral("h"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")});
        FakeHttp http;
        QByteArray second = Link;
        second.replace("srv.example.com:443", "srv2.example.com:443");
        http.response = ok(Link + "\n" + second);
        QString e = QStringLiteral("pending");
        repository.addSubscription(http.url(), Subscription{}, [&e](const QString &x) { e = x; });
        QTRY_VERIFY(e != QStringLiteral("pending"));
        QCOMPARE(repository.data().profiles.size(), 2);
        const QString secondId = repository.data().profiles[1].id;
        repository.select(secondId);
        e = QStringLiteral("pending");
        repository.refresh(repository.data().subscriptions.first().id, [&e](const QString &x) { e = x; });
        QTRY_VERIFY_WITH_TIMEOUT(e != QStringLiteral("pending"), 15000);
        QCOMPARE(repository.data().profiles.size(), 2);
        QCOMPARE(repository.data().selectedProfileId, secondId);
    }

    // Part D (Happ 2.15.0, 4.4.8): thousands of servers add and update in reasonable time.
    void aSubscriptionWithThousandsOfServers()
    {
        QTemporaryDir dir;
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{QStringLiteral("h"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")});
        FakeHttp http;
        QByteArray body;
        const QByteArray base = Link.left(Link.indexOf('#'));
        for (int i = 0; i < 5000; ++i) {
            QByteArray link = base;
            link.replace("srv.example.com:443", "srv" + QByteArray::number(i) + ".example.com:443");
            body += link + "#Server%20" + QByteArray::number(i) + "\n";
        }
        http.response = ok(body);
        QElapsedTimer timer;
        timer.start();
        QString e = QStringLiteral("pending");
        repository.addSubscription(http.url(), Subscription{}, [&e](const QString &x) { e = x; });
        QTRY_VERIFY_WITH_TIMEOUT(e != QStringLiteral("pending"), 30000);
        QVERIFY2(e.isEmpty(), qPrintable(e));
        QCOMPARE(repository.data().profiles.size(), 5000);
        const qint64 added = timer.restart();
        e = QStringLiteral("pending");
        repository.refresh(repository.data().subscriptions.first().id, [&e](const QString &x) { e = x; });
        QTRY_VERIFY_WITH_TIMEOUT(e != QStringLiteral("pending"), 30000);
        const qint64 updated = timer.elapsed();
        qInfo("5000 servers: added in %lld ms, updated in %lld ms", added, updated);
        QVERIFY2(added < 10000 && updated < 10000, "5000 servers took over 10 s");
    }

    void redirects()
    {
        QTemporaryDir dir;
        ProfileRepository repository(dir.filePath(QStringLiteral("profiles.json")), DeviceIdentity{QStringLiteral("h"), QStringLiteral("Windows"), QStringLiteral("11"), QStringLiteral("PC")});
        FakeHttp http;
        http.response = ok(Link);
        auto add = [&](const QString &path) {
            QString e = QStringLiteral("pending");
            repository.addSubscription(http.url(path), Subscription{}, [&e](const QString &x) { e = x; });
            [&]() { QTRY_VERIFY_WITH_TIMEOUT(e != QStringLiteral("pending"), 15000); }();
            return e;
        };
        QCOMPARE(add(QStringLiteral("/r5")), QString());  // five are fine
        QCOMPARE(add(QStringLiteral("/r6")), SubscriptionErrors::forNetwork(QNetworkReply::TooManyRedirectsError, {}));
        QString e = QStringLiteral("pending");
        repository.addSubscription(QStringLiteral("htp:/broken"), Subscription{}, [&e](const QString &x) { e = x; });
        QTRY_VERIFY(e != QStringLiteral("pending"));
        QCOMPARE(e, SubscriptionErrors::badUrl(QStringLiteral("htp:/broken")));
    }
};

QTEST_GUILESS_MAIN(SubErrors)
#include "tst_suberrors.moc"
