// Telemetry and Scrubber: the Kotlin TelemetryTest, ported.
#include "core/CpuWatch.h"
#include "core/CrashGuard.h"
#include "core/Scrubber.h"
#include "core/Telemetry.h"
#include "data/Settings.h"

#include <QElapsedTimer>
#include <QBuffer>
#include <QtCore/private/qzipreader_p.h>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QRandomGenerator>
#include <QProcess>
#include <cstdio>
#include <cstdlib>
#include <QSet>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QtTest>

using namespace limcore;

class TelemetryTest : public QObject {
    Q_OBJECT

    struct Request {
        QString path;
        QJsonObject body;
    };

    QTemporaryDir m_dir;
    std::unique_ptr<Settings> m_settings;
    std::unique_ptr<Telemetry> m_telemetry;
    QList<Request> m_requests;
    int m_status = 204;
    QDateTime m_now;

    QString queueFile() const { return m_dir.filePath(QStringLiteral("queue.json")); }
    int m_failFirst = 0;

    /** The logs the worker would put together from the pieces it got. */
    QString assembled() const
    {
        QByteArray packed;
        for (const Request &r : m_requests)
            if (r.path == QLatin1String("/v1/logs/part")) packed += QByteArray::fromBase64(r.body[QStringLiteral("data")].toString().toLatin1());
        // qUncompress wants qCompress's 4-byte length in front; a small one only means it grows its buffer.
        return QString::fromUtf8(qUncompress(QByteArray("\x00\x00\x10\x00", 4) + packed));
    }

private slots:
    // Half a core for a whole minute is reported once, then not for 6 hours; a short burst isn't.
    void cpuWindowDetails()
    {
        CpuWatch watch;
        int interval = 0;
        watch.takeActivity = [&] { return QString::number(++interval); };
        for (int i = 0; i <= 4; ++i) {
            for (int frame = 0; frame < 450; ++frame) watch.frames->swapped();
            watch.add(i * 15000, i * 9000);
        }
        const QString report = watch.details();
        QCOMPARE(report.count(QStringLiteral("15000ms total=9000")), 4);
        QVERIFY(report.contains(QStringLiteral("FPS=30.0 2")));
        QVERIFY(report.endsWith(QStringLiteral("FPS=30.0 5")));
#ifdef Q_OS_WIN
        QVERIFY(report.contains(QStringLiteral("render=in-GUI")));
#endif
    }

    void cpuWatchReportsBusyMinute()
    {
        CpuWatch watch;
        const qint64 step = CpuWatch::SampleEveryMs;
        qint64 at = 1'000'000, cpu = 0;
        QVERIFY(watch.add(at, cpu) < 0);
        // A 15 s burst at a full core, then idle: 15 s of CPU over a minute is 0.25 cores.
        cpu += step;
        for (int i = 0; i < CpuWatch::Window; ++i) QVERIFY(watch.add(at += step, cpu) < 0);
        // A full core for a minute.
        double cores = -1;
        for (int i = 0; i < CpuWatch::Window && cores < 0; ++i) cores = watch.add(at += step, cpu += step);
        QVERIFY2(cores >= CpuWatch::BusyCores, QByteArray::number(cores));
        for (int i = 0; i < 20; ++i) QVERIFY(watch.add(at += step, cpu += step) < 0);
        at += CpuWatch::ReportEveryMs;
        cores = -1;
        for (int i = 0; i <= CpuWatch::Window && cores < 0; ++i) cores = watch.add(at += step, cpu += step);
        QVERIFY(cores > 0.9);
        QVERIFY(CpuWatch::processCpuMs() >= 0);
    }
    void init()
    {
        QFile::remove(m_dir.filePath(QStringLiteral("settings.json")));
        QFile::remove(queueFile());
        m_settings = std::make_unique<Settings>(m_dir.filePath(QStringLiteral("settings.json")));
        m_requests.clear();
        m_status = 204;
        m_failFirst = 0;
        m_now = QDateTime(QDate(2026, 10, 20), QTime(10, 0), QTimeZone::UTC);
        m_telemetry = std::make_unique<Telemetry>(*m_settings, queueFile(), [] {
            return Telemetry::ClientInfo{QStringLiteral("windows"), QStringLiteral("2.6.4"), QStringLiteral("Windows 11"),
                                         QStringLiteral("x86_64"), QStringLiteral("ru"), QStringLiteral("ASUS X"), QStringLiteral("Europe/Moscow")};
        });
        m_telemetry->setEndpoint(QStringLiteral("https://t.example/"));
        m_telemetry->setClock([this] { return m_now; });
        m_telemetry->setTransport([this](const QString &url, const QByteArray &json, std::function<void(int, const QByteArray &)> done) {
            if (m_status == 0) return done(0, {});
            if (m_failFirst > 0) {
                --m_failFirst;
                return done(0, {});
            }
            m_requests << Request{url.mid(QStringLiteral("https://t.example").size()), QJsonDocument::fromJson(json).object()};
            const QJsonObject body = m_requests.last().body;
            const bool last = url.endsWith(QLatin1String("/v1/logs/part")) && body[QStringLiteral("n")].toInt() == body[QStringLiteral("total")].toInt() - 1;
            done(m_status, last ? QByteArray(R"({"code":"K7M2-Q9XA"})") : QByteArray());
        });
    }

    void scrubsLikeTheWorker()
    {
        QFile f(QStringLiteral(LIMCORE_SCRUB_CASES));
        QVERIFY(f.open(QIODevice::ReadOnly));
        const QJsonArray cases = QJsonDocument::fromJson(f.readAll()).array();
        QVERIFY(cases.size() > 10);
        for (const QJsonValue &c : cases) {
            const QString in = c[QStringLiteral("in")].toString();
            QCOMPARE(scrub(in), c[QStringLiteral("out")].toString());
        }
    }

    /** Logs go up to 1 MB: no rule may backtrack quadratically on long runs without spaces. */
    void scrubIsFastOnLongRuns()
    {
        const QString input = QStringList{QString(300'000, QLatin1Char('x')), QStringLiteral("a.").repeated(100'000), QStringLiteral("1:").repeated(100'000),
                                          QStringLiteral("a@").repeated(50'000), QStringLiteral("1.").repeated(100'000)}.join(QLatin1Char(' '));
        QElapsedTimer timer;
        timer.start();
        scrub(input);
        QVERIFY2(timer.elapsed() < 3000, qPrintable(QString::number(timer.elapsed())));
    }

    void pingsOncePerDayWithErrorCounts()
    {
        m_telemetry->countError(QStringLiteral("dial tcp 1.2.3.4:443: i/o timeout"));
        m_telemetry->countError(QStringLiteral("context deadline exceeded"));
        m_telemetry->countError(QStringLiteral("lookup x: no such host"));
        m_telemetry->pingIfDue(QStringLiteral("tun"));
        m_telemetry->pingIfDue(QStringLiteral("tun"));
        QCOMPARE(m_requests.size(), 1);
        const QJsonObject body = m_requests[0].body;
        QCOMPARE(m_requests[0].path, QStringLiteral("/v1/ping"));
        QCOMPARE(body[QStringLiteral("mode")].toString(), QStringLiteral("tun"));
        QVERIFY(!body.contains(QStringLiteral("device")));
        QCOMPARE(body[QStringLiteral("errors")].toObject(), (QJsonObject{{QStringLiteral("timeout"), 2}, {QStringLiteral("dns"), 1}}));
        QCOMPARE(body[QStringLiteral("id")].toString().size(), 32);
        QCOMPARE(m_settings->text(QStringLiteral("telemetry_error_counts")), QString());

        m_now = m_now.addDays(1);
        m_telemetry->pingIfDue(QStringLiteral("proxy"));
        QCOMPARE(m_requests.size(), 2);
        QVERIFY(!m_requests[1].body.contains(QStringLiteral("errors")));
    }

    void legacyUsageOffIsIgnoredButEmptyEndpointDisablesSending()
    {
        m_settings->set(QStringLiteral("telemetry_usage"), false);
        m_telemetry->countError(QStringLiteral("timeout"));
        m_telemetry->pingIfDue(QStringLiteral("tun"));
        QCOMPARE(m_requests.size(), 1);
        QCOMPARE(m_requests[0].body[QStringLiteral("errors")].toObject()[QStringLiteral("timeout")].toInt(), 1);
        m_requests.clear();
        m_telemetry->setEndpoint({});
        m_telemetry->pingIfDue(QStringLiteral("tun"));
        m_telemetry->reportCrash(QStringLiteral("x"), {}, QStringLiteral("uncaught"), true);
        QVERIFY(m_requests.isEmpty());
    }

    void reportsFollowTheUsersChoice()
    {
        m_telemetry->reportError(QStringLiteral("dial tcp 8.8.4.4:443: connection refused"), {});
        m_telemetry->reportCrash(QStringLiteral("boom"), {});
        QVERIFY(m_requests.isEmpty());

        m_telemetry->reportCrash(QStringLiteral("exception at sub.example.com"), QStringLiteral("from 1.2.3.4"), QStringLiteral("native"), true);
        QCOMPARE(m_requests.size(), 1);
        const QJsonObject crash = m_requests[0].body;
        QCOMPARE(crash[QStringLiteral("kind")].toString(), QStringLiteral("crash"));
        QCOMPARE(crash[QStringLiteral("code")].toString(), QStringLiteral("native"));
        QCOMPARE(crash[QStringLiteral("stack")].toString(), QStringLiteral("exception at <host>"));
        QCOMPARE(crash[QStringLiteral("log")].toString(), QStringLiteral("from <ip>"));
        QCOMPARE(crash[QStringLiteral("device")].toString(), QStringLiteral("ASUS X"));

        m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("ALWAYS"));
        m_telemetry->reportError(QStringLiteral("dial tcp 8.8.4.4:443: connection refused"), {});
        QCOMPARE(m_requests.last().body[QStringLiteral("code")].toString(), QStringLiteral("refused"));
        QCOMPARE(m_requests.last().body[QStringLiteral("message")].toString(), QStringLiteral("dial tcp <ip>:443: connection refused"));

        m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("NEVER"));
        m_telemetry->reportError(QStringLiteral("x"), {});
        QCOMPARE(m_requests.size(), 2);
    }

    void reportsWaitForTheNetwork()
    {
        m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("ALWAYS"));
        m_status = 0;
        m_telemetry->reportCrash(QStringLiteral("one"), {});
        m_telemetry->reportError(QStringLiteral("timeout"), {});
        QVERIFY(QFile::exists(queueFile()));
        m_status = 204;
        m_telemetry->pingIfDue(QStringLiteral("tun"));
        QStringList paths;
        for (const auto &r : m_requests) paths << r.path;
        QCOMPARE(paths, (QStringList{QStringLiteral("/v1/ping"), QStringLiteral("/v1/event"), QStringLiteral("/v1/event")}));
        QVERIFY(!QFile::exists(queueFile()));
    }

    void transientStatusesAndChangedConsent()
    {
        const auto key = QStringLiteral("telemetry_errors");
        m_settings->set(key, QStringLiteral("ALWAYS"));
        for (int status : {408, 429, 503, 301, 400}) {
            m_status = status;
            m_telemetry->reportError(QString::number(status), {});
        }
        m_telemetry->reportCrash(QStringLiteral("requested"), {}, QStringLiteral("native"), true);
        m_status = 0;
        m_telemetry->reportCrash(QStringLiteral("manual"), {}, QStringLiteral("native"), true);
        m_requests.clear();
        m_status = 503;
        m_telemetry->flush();
        QCOMPARE(m_requests.size(), 5);
        m_requests.clear();
        m_settings->set(key, QStringLiteral("ASK"));
        m_telemetry->flush();
        QCOMPARE(m_requests.size(), 1);
        QCOMPARE(m_requests.first().body.value(QStringLiteral("stack")).toString(), QStringLiteral("manual"));
        m_settings->set(key, QStringLiteral("NEVER"));
        QVERIFY(!QFile::exists(queueFile()));
        m_telemetry->flush();
        QCOMPARE(m_requests.size(), 1);
    }

    void newEventSurvivesFullQueueFlush()
    {
        m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("ALWAYS"));
        m_status = 0;
        for (int n = 0; n < 20; ++n) m_telemetry->reportError(QString::number(n), {});
        std::function<void(int, const QByteArray &)> first;
        QStringList delivered;
        m_telemetry->setTransport([&](const QString &, const QByteArray &data, auto done) {
            const QString message = QJsonDocument::fromJson(data).object().value(QStringLiteral("message")).toString();
            if (message == QLatin1String("new") && delivered.isEmpty()) return done(0, {});
            if (message == QLatin1String("0") && !first) { first = std::move(done); return; }
            delivered << message;
            done(204, {});
        });
        m_telemetry->flush();
        QVERIFY(first);
        m_telemetry->reportError(QStringLiteral("new"), {});
        m_telemetry->flush();
        QVERIFY(delivered.isEmpty());
        first(204, {});
        QCOMPARE(delivered.size(), 19);
        QVERIFY(QFile::exists(queueFile()));
        m_telemetry->flush();
        QCOMPARE(delivered.size(), 20);
        QCOMPARE(delivered.last(), QStringLiteral("new"));
        QVERIFY(!QFile::exists(queueFile()));
    }

    void confirmationMustMatchTheReceiptFormat()
    {
        QList<QByteArray> attempts;
        bool giveReceipt = true;
        m_telemetry->setTransport([&](const QString &, const QByteArray &json, auto done) {
            attempts << json;
            if (attempts.size() == 1) return done(200, {});
            if (attempts.size() == 2) return done(408, {});
            done(200, giveReceipt ? QByteArray(R"({"code":"K7M2-Q9XA"})") : QByteArray(R"({"code":"ok"})"));
        });
        QString code, error;
        auto send = [&] {
            attempts.clear();
            m_telemetry->sendLogs(QStringLiteral("x"), {}, [&](const QString &c, const QString &e) { code = c; error = e; });
            QCOMPARE(attempts.size(), 3);
            QCOMPARE(attempts.first(), attempts[1]);
            QCOMPARE(attempts.last(), attempts.first());
        };
        send();
        QCOMPARE(code, QStringLiteral("K7M2-Q9XA"));
        QVERIFY(error.isEmpty());
        giveReceipt = false;
        send();
        QVERIFY(code.isEmpty());
        QCOMPARE(error, QStringLiteral("bad answer from the server"));
    }

    void diagnosticCanBeCancelledBetweenParts()
    {
        QString code, error;
        int finished = 0;
        auto done = [&](const QString &c, const QString &e) { code = c; error = e; ++finished; };
        m_telemetry->sendDiagnostic({{QStringLiteral("summary"), QStringLiteral("system")}}, {}, done);
        QCOMPARE(finished, 1);
        QCOMPARE(error, QStringLiteral("incomplete diagnostic report"));
        QVERIFY(m_requests.isEmpty());
        auto task = std::make_shared<Telemetry::ReportTask>();
        QList<int> progress;
        task->progress = [&](int sent, int total) {
            QVERIFY(total > 1);
            progress << sent;
            if (sent == 1) task->cancel();
        };
        QString text;
        QRandomGenerator random(9);
        for (int i = 0; i < 25000; ++i) text += QChar(u'a' + random.bounded(26));
        m_telemetry->sendDiagnostic({{QStringLiteral("summary"), QStringLiteral("system")}, {QStringLiteral("app.log"), text}}, {}, done, task);
        QTRY_COMPARE_WITH_TIMEOUT(finished, 2, 10000);
        QCOMPARE(progress, (QList<int>{0, 1}));
        QVERIFY(code.isEmpty());
        QCOMPARE(error, QStringLiteral("cancelled"));
        QCOMPARE(m_requests.size(), 1);
    }

    void completeDiagnosticPreservesBothEnds()
    {
        const QString body = QStringLiteral("test message ").repeated(100) + QLatin1Char('\n');
        const QString logs = QStringLiteral("summary sub.example.com\nAuthorization: Bearer abc\n") + body.repeated(1200) + QStringLiteral("last trace");
        QString code;
        m_telemetry->sendDiagnostic({{QStringLiteral("summary"), QStringLiteral("subscriptions=2 servers=400")}, {QStringLiteral("app.log"), logs},
                                     {QStringLiteral("unrelated.txt"), QStringLiteral("ignored")}}, {}, [&](const QString &c, const QString &) { code = c; });
        QTRY_COMPARE_WITH_TIMEOUT(code, QStringLiteral("K7M2-Q9XA"), 30000);
        QVERIFY(m_requests.first().body.value(QStringLiteral("diagnostic")).toBool());
        QByteArray archive;
        for (const auto &part : m_requests) {
            QCOMPARE(part.body.value(QStringLiteral("format")).toString(), QStringLiteral("zip"));
            archive += QByteArray::fromBase64(part.body.value(QStringLiteral("data")).toString().toLatin1());
        }
        QBuffer buffer(&archive);
        buffer.open(QIODevice::ReadOnly);
        QZipReader zip(&buffer);
        auto summary = QJsonDocument::fromJson(zip.fileData(QStringLiteral("summary.json"))).object();
        QCOMPARE(summary.value(QStringLiteral("schema")).toInt(), 1);
        QCOMPARE(summary.value(QStringLiteral("metrics")).toObject().value(QStringLiteral("servers")).toInt(), 400);
        QVERIFY(zip.fileData(QStringLiteral("unrelated.txt")).isEmpty());
        QCOMPARE(QString::fromUtf8(zip.fileData(QStringLiteral("app.log"))), QStringLiteral("summary <host>\n<redacted>\n") + body.repeated(1200) + QStringLiteral("last trace"));
    }

    void largeDiagnosticSendsTheWholeSnapshot()
    {
        QTemporaryDir directory;
        QFile source(directory.filePath(QStringLiteral("test.log")));
        QVERIFY(source.open(QIODevice::WriteOnly));
        // The credential crosses a read boundary. Incompressible text also
        // exceeds the old 768-part ZIP limit even after scrubbing.
        const QByteArray first = QByteArray("trace \n").repeated(37448);
        const QByteArray secret = "Authorization: do-not-send\nMyDeviceId\n";
        QByteArray payload(9 * 1024 * 1024, Qt::Uninitialized);
        QRandomGenerator random(7);
        for (int i = 0; i < payload.size(); ++i)
            payload[i] = i % 128 == 127 ? '\n' : i % 16 == 15 ? ' ' : char('a' + random.bounded(26));
        payload += QByteArray("trace message\r\n").repeated(560000) + QStringLiteral("конец").toUtf8();
        const auto raw = first + secret + payload;
        QVERIFY(raw.size() > 16 * 1024 * 1024);
        QCOMPARE(source.write(raw), raw.size());
        source.close();
        int next = 0, progress = 0, count = 0, retries = 0;
        qint64 compressed = 0;
        QByteArray retry;
        QMap<QString, QByteArray> files;
        auto task = std::make_shared<Telemetry::ReportTask>();
        task->progress = [&](int sent, int total) {
            if (sent == 0) {
                QVERIFY(source.open(QIODevice::Append));
                source.write("too late");
                source.close();
            }
            progress = sent;
            count = total;
        };
        m_telemetry->setTransport([&](const QString &url, const QByteArray &json, auto done) {
            QVERIFY(url.endsWith(QLatin1String("/v1/logs/desktop")));
            const auto body = QJsonDocument::fromJson(json).object();
            QCOMPARE(body.value(QStringLiteral("n")).toInt(-1), next);
            const bool last = body.value(QStringLiteral("last")).toBool();
            if (retry.isEmpty() && (next == 1 || last)) {
                retry = json;
                if (!last) return done(503, {});
                return done(200, R"({"received":-1})");
            }
            if (!retry.isEmpty()) {
                QCOMPARE(json, retry);
                retry.clear();
                ++retries;
            }
            const auto name = body.value(QStringLiteral("name")).toString();
            QCOMPARE(name == QLatin1String("summary.json"), last);
            const auto bytes = QByteArray::fromBase64(body.value(QStringLiteral("data")).toString().toLatin1());
            compressed += bytes.size();
            files[name] += bytes.isEmpty() ? QByteArray() : qUncompress(QByteArray("\x00\x04\x00\x00", 4) + bytes);
            ++next;
            if (last) {
                QCOMPARE(body.value(QStringLiteral("note")).toString(), QStringLiteral("<redacted>"));
                return done(200, R"({"code":"K7M2-Q9XA"})");
            }
            done(200, QByteArray("{\"received\":") + QByteArray::number(next) + "}");
        });
        QString code, error;
        m_telemetry->sendDiagnostic({{QStringLiteral("summary"), QStringLiteral("servers=3")}, {QStringLiteral("app.log"), QStringLiteral("fallback")},
                                     {QStringLiteral("crash.log"), QString()}}, QStringLiteral("token=secret"),
                                    [&](const QString &c, const QString &e) { code = c; error = e; }, task,
                                    {{QStringLiteral("app.log"), source.fileName()}, {QStringLiteral("settings.json"), source.fileName()}},
                                    {QStringLiteral("mydeviceid")});
        QTRY_VERIFY_WITH_TIMEOUT(!code.isEmpty() || !error.isEmpty(), 60000);
        QVERIFY2(error.isEmpty(), qPrintable(error));
        QCOMPARE(code, QStringLiteral("K7M2-Q9XA"));
        QCOMPARE(progress, count);
        QCOMPARE(next, count);
        QCOMPARE(retries, 2);
        QVERIFY(compressed > 768 * Telemetry::PartBytes);
        QVERIFY(!files.contains(QStringLiteral("settings.json")));
        QVERIFY(files.contains(QStringLiteral("crash.log")) && files.value(QStringLiteral("crash.log")).isEmpty());
        QVERIFY(files.value(QStringLiteral("app.log")) == first + "<redacted>\n<hwid>\n" + payload);
        QVERIFY(files.value(QStringLiteral("summary.json")).contains("\"servers\":3"));
    }

    void oversizedEntryIsNotSilentlyTruncated()
    {
        QString error;
        m_telemetry->sendDiagnostic({{QStringLiteral("summary"), QStringLiteral("system")},
                                     {QStringLiteral("app.log"), QString(1024 * 1024 + 1, QLatin1Char('a'))}},
                                    {}, [&](const QString &, const QString &e) { error = e; });
        QTRY_COMPARE_WITH_TIMEOUT(error, QStringLiteral("diagnostic entry too large"), 10000);
        QVERIFY(m_requests.isEmpty());
    }

    void largeDiagnosticStopsAfterCancellation()
    {
        int requests = 0;
        auto task = std::make_shared<Telemetry::ReportTask>();
        m_telemetry->setTransport([&](const QString &, const QByteArray &, auto done) {
            ++requests;
            done(200, R"({"received":1})");
        });
        task->progress = [&](int sent, int) { if (sent == 1) task->cancel(); };
        QString error;
        m_telemetry->sendDiagnostic({{QStringLiteral("summary"), QStringLiteral("system")},
                                     {QStringLiteral("app.log"), QStringLiteral("test line\n").repeated(450000)}},
                                    {}, [&](const QString &, const QString &e) { error = e; }, task);
        QTRY_COMPARE_WITH_TIMEOUT(error, QStringLiteral("cancelled"), 10000);
        QCOMPARE(requests, 1);
    }

    void logsComeBackWithACode()
    {
        QString code, error;
        m_telemetry->sendLogs(QStringLiteral("connect sub.example.com"), QStringLiteral("  не работает "), [&](const QString &c, const QString &e) {
            code = c;
            error = e;
        });
        QCOMPARE(code, QStringLiteral("K7M2-Q9XA"));
        QCOMPARE(assembled(), QStringLiteral("connect <host>"));
        QCOMPARE(m_requests[0].body[QStringLiteral("note")].toString(), QStringLiteral("не работает"));
        m_requests.clear();
        m_status = 429;
        m_telemetry->sendLogs(QStringLiteral("x"), {}, [&](const QString &c, const QString &e) {
            code = c;
            error = e;
        });
        QCOMPARE(error, QStringLiteral("too many logs sent today"));
        QCOMPARE(m_requests.size(), 1);
    }

    void logsGoInSmallPiecesOnTheirOwn()
    {
        // Random short words compress badly: well over 10 pieces, and nothing the scrubber touches.
        QRandomGenerator random(7);
        QStringList words;
        for (int i = 0; i < 30'000; ++i) {
            QString w;
            for (int k = 0, n = 3 + random.bounded(5); k < n; ++k) w += QChar(u'a' + random.bounded(26));
            words << w;
        }
        const QString text = words.join(QLatin1Char(' '));
        QString code;
        m_telemetry->sendLogs(text, {}, [&](const QString &c, const QString &) { code = c; });
        QCOMPARE(code, QStringLiteral("K7M2-Q9XA"));
        QVERIFY(m_requests.size() > 10);
        QSet<QString> uploads;
        for (int i = 0; i < m_requests.size(); ++i) {
            const QJsonObject body = m_requests[i].body;
            QCOMPARE(m_requests[i].path, QStringLiteral("/v1/logs/part"));
            QCOMPARE(body[QStringLiteral("n")].toInt(), i);
            QCOMPARE(body[QStringLiteral("total")].toInt(), m_requests.size());
            QVERIFY(QJsonDocument(body).toJson(QJsonDocument::Compact).size() < 9'500);
            uploads << body[QStringLiteral("upload")].toString();
        }
        QCOMPARE(uploads.size(), 1);
        QCOMPARE(assembled(), text);
    }

    void aPieceThatDidNotGetThroughIsTriedAgain()
    {
        QString code, error;
        m_failFirst = 2;
        m_telemetry->sendLogs(QStringLiteral("hello"), {}, [&](const QString &c, const QString &) { code = c; });
        QCOMPARE(code, QStringLiteral("K7M2-Q9XA"));
        m_status = 0;
        m_telemetry->sendLogs(QStringLiteral("hello"), {}, [&](const QString &, const QString &e) { error = e; });
        QCOMPARE(error, QStringLiteral("no connection to the server"));
    }

    void reportsStaySmall()
    {
        m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("ALWAYS"));
        m_telemetry->reportCrash(QStringLiteral("frame\n").repeated(20'000), QStringLiteral("log line\n").repeated(20'000));
        QCOMPARE(m_requests.size(), 1);
        QVERIFY(QJsonDocument(m_requests[0].body).toJson(QJsonDocument::Compact).size() < 11'500);
    }

    void requestsSayTheTimeZone()
    {
        m_settings->set(QStringLiteral("telemetry_errors"), QStringLiteral("ALWAYS"));
        m_telemetry->reportCrash(QStringLiteral("boom"), {});
        QCOMPARE(m_requests.size(), 1);
        QCOMPARE(m_requests[0].body[QStringLiteral("tz")].toString(), QStringLiteral("Europe/Moscow"));
        QVERIFY(!m_requests[0].body.contains(QStringLiteral("cc")));
    }

    void installIdSurvivesReset()
    {
        const QString id = m_telemetry->installId();
        m_settings->reset();
        QCOMPARE(m_telemetry->installId(), id);
    }

    void classifiesConnectionErrors()
    {
        QCOMPARE(Telemetry::classify(QStringLiteral("dial tcp: i/o timeout")), QStringLiteral("timeout"));
        QCOMPARE(Telemetry::classify(QStringLiteral("wintun: failed to create adapter")), QStringLiteral("tun"));
        QCOMPARE(Telemetry::classify(QStringLiteral("Access is denied.")), QStringLiteral("permission"));
        QCOMPARE(Telemetry::classify(QStringLiteral("REALITY: processed invalid connection")), QStringLiteral("tls"));
        QCOMPARE(Telemetry::classify(QStringLiteral("something odd")), QStringLiteral("other"));
        QCOMPARE(Telemetry::classify(QStringLiteral("core watchdog restart")), QStringLiteral("watchdog"));
    }

    void graphicsRecoveryOnlyForRenderFaults()
    {
        QTemporaryDir dir;
        QVERIFY(!CrashGuard::graphicsCrash(dir.path()));
        QFile marker(dir.filePath(QStringLiteral("running.txt")));
        const QByteArray frames = "#8 Qt6Quick.dll+0x1\n#9 Qt6Quick.dll+0x2\n#10 Qt6Quick.dll+0x3\n#11 Qt6Quick.dll+0x4\n";
        auto check = [&](QByteArray module, QByteArray stack, bool recover) {
            const QByteArray data = "LimCore 2.8.10 on Windows\nexception 0xC0000005 at " + module + "+0x123\n" + stack;
            QVERIFY(marker.open(QIODevice::WriteOnly));
            QCOMPARE(marker.write(data), data.size());
            marker.close();
            QCOMPARE(CrashGuard::graphicsCrash(dir.path()), recover);
            QVERIFY(marker.open(QIODevice::ReadOnly));
            QCOMPARE(marker.readAll(), data);
            marker.close();
        };
        check("Qt6Gui.dll", frames, true);
        check("Qt6Quick.dll", frames, true);
        check("nvwgf2umx.dll", {}, true);
        check("FPS-MON64.DLL", {}, true);
        check("Qt6Gui.dll", {}, false);
        check("LimCore.exe", frames, false);
    }

    void crashGuardTellsAKillFromACrash()
    {
        QTemporaryDir dir;
        // Each launch owns its marker handle and message handler until process exit.
        auto launch = [&](bool clean = false) {
            QProcess child;
            QStringList args{QStringLiteral("--crash-guard-fixture"), dir.path()};
            if (clean) args << QStringLiteral("--clean");
            child.start(QCoreApplication::applicationFilePath(), args);
            if (!child.waitForFinished(10'000) || child.exitStatus() != QProcess::NormalExit || child.exitCode() != 0)
                return QStringLiteral("fixture failed");
            return QString::fromUtf8(child.readAllStandardOutput());
        };
        QCOMPARE(launch(), QString());
        // Killed: only the header is left, which isn't a crash.
        QCOMPARE(launch(), QString());
        QFile marker(dir.filePath(QStringLiteral("running.txt")));
        QVERIFY(marker.open(QIODevice::Append));
        marker.write("signal SIGSEGV\n#0 LimCore+0x10\n");
        marker.close();
        const QString report = launch(true);
        QVERIFY(report.startsWith(QStringLiteral("LimCore 1.0 on ")));
        QVERIFY(report.contains(QStringLiteral("signal SIGSEGV")));
        QVERIFY(!marker.exists());
        QCOMPARE(launch(true), QString());
        QVERIFY(!marker.exists());
    }
};

int main(int argc, char **argv)
{
    QCoreApplication app(argc, argv);
    const QStringList args = app.arguments();
    if (args.size() >= 3 && args[1] == QLatin1String("--crash-guard-fixture")) {
        const QByteArray previous = CrashGuard::install(args[2], QStringLiteral("1.0")).toUtf8();
        std::fwrite(previous.constData(), 1, size_t(previous.size()), stdout);
        std::fflush(stdout);
        if (args.contains(QStringLiteral("--clean"))) CrashGuard::cleanExit();
        std::_Exit(0); // A killed process leaves its marker, but releases native handles.
    }
    TelemetryTest test;
    return QTest::qExec(&test, argc, argv);
}
#include "tst_telemetry.moc"
