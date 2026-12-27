#include "core/Telemetry.h"
#include "core/DiagnosticReport.h"

#include "core/Scrubber.h"

#include <QFile>
#include <QFutureWatcher>
#include <QRegularExpression>
#include <QtConcurrent/QtConcurrentRun>
#include <QJsonArray>
#include <QJsonDocument>
#include <QNetworkReply>
#include <QRandomGenerator>
#include <QSaveFile>
#include <QSet>
#include <QTimer>
#include <QTimeZone>
#include <QUuid>
#include <memory>

namespace limcore {

namespace {

constexpr int MaxQueue = 20;
constexpr int MaxErrorClasses = 20;
constexpr int PartTries = 3;
// A report is kept under ~11 KB, as a blocked network cuts a request to Cloudflare after 16-20 KB;
// the full logs go with "Send to the developer" (sendLogs), in pieces.
constexpr int EventStack = 5'000;
constexpr int EventLog = 3'000;

bool ok(int status) { return status >= 200 && status <= 299; }
/** Sent, or refused for good: either way it doesn't wait in the queue. */
bool settled(int status) { return ok(status) || (status >= 400 && status < 500 && status != 408 && status != 429); }

}  // namespace

Telemetry::Telemetry(Settings &settings, const QString &queueFile, std::function<ClientInfo()> info, QObject *parent)
    : QObject(parent), m_settings(settings), m_queueFile(queueFile), m_info(std::move(info))
{
    connect(&settings, &Settings::changed, this, [this](const QString &key) {
        if (key == QLatin1String("telemetry_errors")) discardUnapproved();
    });
}

void Telemetry::ReportTask::cancel()
{
    cancelled = true;
    if (reply && reply->isRunning()) reply->abort();
}

QString Telemetry::installId()
{
    QString id = m_settings.text(QStringLiteral("telemetry_id"));
    if (id.isEmpty()) {
        quint32 words[4];
        QRandomGenerator::system()->fillRange(words);
        for (const quint32 w : words) id += QStringLiteral("%1").arg(w, 8, 16, QLatin1Char('0'));
        m_settings.set(QStringLiteral("telemetry_id"), id);
    }
    return id;
}

QJsonObject Telemetry::common(bool withDevice)
{
    const ClientInfo c = m_info();
    QJsonObject o{
        {QStringLiteral("id"), installId()}, {QStringLiteral("platform"), c.platform}, {QStringLiteral("version"), c.version},
        {QStringLiteral("os"), c.os}, {QStringLiteral("arch"), c.arch}, {QStringLiteral("lang"), c.lang},
    };
    const QString tz = c.timeZone.isEmpty() ? QString::fromUtf8(QTimeZone::systemTimeZoneId()) : c.timeZone;
    if (!tz.isEmpty()) o.insert(QStringLiteral("tz"), tz);
    if (withDevice && !c.device.isEmpty()) o.insert(QStringLiteral("device"), c.device);
    return o;
}

void Telemetry::post(const QString &path, const QByteArray &json, std::function<void(int, const QByteArray &)> done, Task task)
{
    QString base = m_endpoint;
    while (base.endsWith(QLatin1Char('/'))) base.chop(1);
    if (m_transport) return m_transport(base + path, json, std::move(done));
    QNetworkRequest request{QUrl(base + path)};
    request.setHeader(QNetworkRequest::ContentTypeHeader, QStringLiteral("application/json"));
    request.setHeader(QNetworkRequest::UserAgentHeader, QStringLiteral("LimCore/") + QStringLiteral(LIMCORE_VERSION));
    request.setTransferTimeout(30'000);
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::ManualRedirectPolicy);
    request.setAttribute(QNetworkRequest::Http2AllowedAttribute, false);
    request.setRawHeader("Connection", "close");
    QNetworkReply *reply = m_network.post(request, json);
    if (task) task->reply = reply;
    connect(reply, &QNetworkReply::readyRead, reply, [reply] {
        if (reply->bytesAvailable() > 64 * 1024) reply->abort();
    });
    connect(reply, &QNetworkReply::finished, this, [reply, done, task] {
        reply->deleteLater();
        if (task) task->reply.clear();
        int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        if (ok(status) && reply->error() != QNetworkReply::NoError) status = 0;
        done(status, reply->isReadable() ? reply->read(64 * 1024) : QByteArray());
    });
}

QJsonObject Telemetry::errorCounts() const
{
    return QJsonDocument::fromJson(m_settings.text(QStringLiteral("telemetry_error_counts")).toUtf8()).object();
}

void Telemetry::pingIfDue(const QString &mode)
{
    if (!enabled()) return;
    const QString day = m_clock().toUTC().date().toString(Qt::ISODate);
    if (m_pinging || m_settings.text(QStringLiteral("telemetry_last_ping")) == day) {
        flush();
        return;
    }
    m_pinging = true;
    QJsonObject body = common(false);
    body.insert(QStringLiteral("mode"), mode);
    const QJsonObject errors = errorCounts();
    if (!errors.isEmpty()) body.insert(QStringLiteral("errors"), errors);
    post(QStringLiteral("/v1/ping"), QJsonDocument(body).toJson(QJsonDocument::Compact), [this, day, errors](int status, const QByteArray &) {
        m_pinging = false;
        if (ok(status)) {
            m_settings.set(QStringLiteral("telemetry_last_ping"), day);
            // Errors counted while the ping was on its way stay for the next one.
            QJsonObject now = errorCounts();
            for (auto it = errors.begin(); it != errors.end(); ++it) {
                const int left = now.value(it.key()).toInt() - it.value().toInt();
                if (left > 0) now.insert(it.key(), left);
                else now.remove(it.key());
            }
            m_settings.set(QStringLiteral("telemetry_error_counts"), now.isEmpty() ? QString() : QString::fromUtf8(QJsonDocument(now).toJson(QJsonDocument::Compact)));
        }
        flush();
    });
}

void Telemetry::countError(const QString &message)
{
    QJsonObject counts = errorCounts();
    const QString code = classify(message);
    if (!counts.contains(code) && counts.size() >= MaxErrorClasses) return;
    counts.insert(code, counts.value(code).toInt() + 1);
    m_settings.set(QStringLiteral("telemetry_error_counts"), QString::fromUtf8(QJsonDocument(counts).toJson(QJsonDocument::Compact)));
}

void Telemetry::reportError(const QString &message, const QString &log, const QString &code)
{
    if (m_settings.text(QStringLiteral("telemetry_errors")) != QLatin1String("ALWAYS")) return;
    submit(QStringLiteral("error"), code.isEmpty() ? classify(message) : code, message, {}, log);
}

void Telemetry::reportCrash(const QString &stack, const QString &log, const QString &code, bool userChose)
{
    if (!userChose && m_settings.text(QStringLiteral("telemetry_errors")) != QLatin1String("ALWAYS")) return;
    submit(QStringLiteral("crash"), code, {}, stack, log, userChose);
}

void Telemetry::submit(const QString &kind, const QString &code, const QString &message, const QString &stack, const QString &log, bool manual)
{
    if (!enabled()) return;
    QJsonObject body = common(true);
    body.insert(QStringLiteral("kind"), kind);
    body.insert(QStringLiteral("code"), code);
    if (!message.isEmpty()) body.insert(QStringLiteral("message"), scrub(message.left(2'000)));
    if (!stack.isEmpty()) body.insert(QStringLiteral("stack"), scrub(stack.left(EventStack)));
    if (!log.isEmpty()) body.insert(QStringLiteral("log"), scrub(log.right(EventLog)));
    const QByteArray json = QJsonDocument(body).toJson(QJsonDocument::Compact);
    post(QStringLiteral("/v1/event"), json, [this, json, manual](int status, const QByteArray &) {
        if (!settled(status)) enqueue(json, manual);
    });
}

void Telemetry::sendLogs(const QString &logs, const QString &note, std::function<void(const QString &, const QString &)> done)
{
    if (!enabled()) return done({}, QStringLiteral("telemetry is not configured in this build"));
    QString text = scrub(logs.right(MaxLogs));
    // qCompress: a 4-byte length, then a zlib stream (what the worker inflates).
    QByteArray packed = qCompress(text.toUtf8()).mid(4);
    while (packed.size() > MaxParts * PartBytes) {
        text = text.right(text.size() * 3 / 4);
        packed = qCompress(text.toUtf8()).mid(4);
    }
    sendPacked(packed, note, false, std::move(done));
}

void Telemetry::sendDiagnostic(const QMap<QString, QString> &logs, const QString &note, ReportDone done, Task task,
                               const QMap<QString, QString> &files, const QSet<QString> &deviceIds)
{
    if (!enabled()) return done({}, QStringLiteral("telemetry is not configured in this build"));
    if (task && task->cancelled) return done({}, QStringLiteral("cancelled"));
    if ((!logs.contains(QStringLiteral("app.log")) && !files.contains(QStringLiteral("app.log"))) || !logs.contains(QStringLiteral("summary")))
        return done({}, QStringLiteral("incomplete diagnostic report"));
    auto *watcher = new QFutureWatcher<DiagnosticReport>(this);
    connect(watcher, &QFutureWatcher<DiagnosticReport>::finished, this, [this, watcher, note, done, task] {
        watcher->deleteLater();
        if (task && task->cancelled) return done({}, QStringLiteral("cancelled"));
        const auto report = watcher->result();
        if (!report.error.isEmpty()) return done({}, report.error);
        if (!report.zip.isEmpty()) return sendPacked(report.zip, note, true, done, task);

        auto metadata = common(true);
        metadata.insert(QStringLiteral("upload"), QUuid::createUuid().toString(QUuid::Id128));
        auto upload = std::make_shared<Upload>();
        upload->path = QStringLiteral("/v1/logs/desktop");
        upload->total = int(report.blocks.size());
        upload->part = [report, metadata, note = scrub(note.trimmed().left(2'000))](int n) {
            auto body = metadata;
            if (n + 1 == report.blocks.size() && !note.isEmpty()) body.insert(QStringLiteral("note"), note);
            return report.part(n, body);
        };
        if (task && task->progress) task->progress(0, upload->total);
        sendPart(upload, 0, 0, done, task);
    });
    watcher->setFuture(QtConcurrent::run(prepareDiagnostic, logs, files, deviceIds, m_info(), task));
}

void Telemetry::sendPacked(const QByteArray &packed, const QString &note, bool diagnostic, ReportDone done, Task task)
{
    auto upload = std::make_shared<Upload>();
    upload->path = QStringLiteral("/v1/logs/part");
    upload->total = int((packed.size() + PartBytes - 1) / PartBytes);
    auto metadata = common(true);
    metadata.insert(QStringLiteral("upload"), QUuid::createUuid().toString(QUuid::Id128));
    metadata.insert(QStringLiteral("total"), upload->total);
    if (diagnostic) {
        metadata.insert(QStringLiteral("diagnostic"), true);
        metadata.insert(QStringLiteral("format"), QStringLiteral("zip"));
    }
    upload->part = [metadata, packed, note](int n) {
        QJsonObject body = metadata;
        body.insert(QStringLiteral("n"), n);
        body.insert(QStringLiteral("data"), QString::fromLatin1(packed.mid(qsizetype(n) * PartBytes, PartBytes).toBase64()));
        if (n == 0 && !note.trimmed().isEmpty()) body.insert(QStringLiteral("note"), scrub(note.trimmed().left(2'000)));
        return QJsonDocument(body).toJson(QJsonDocument::Compact);
    };
    if (task && task->progress) task->progress(0, upload->total);
    sendPart(upload, 0, 0, std::move(done), task);
}

// Retries always use the identical upload id and bytes, including after a
// successful HTTP status with a missing or incomplete final acknowledgement.
void Telemetry::sendPart(std::shared_ptr<const Upload> upload, int n, int attempt, ReportDone done, Task task)
{
    if (task && task->cancelled) return done({}, QStringLiteral("cancelled"));
    const auto json = upload->part(n);
    if (json.isEmpty()) return done({}, QStringLiteral("diagnostic storage error"));
    post(upload->path, json, [this, upload, n, attempt, done, task](int status, const QByteArray &answer) {
        if (task && task->cancelled) return done({}, QStringLiteral("cancelled"));
        if (status == 429) return done({}, QStringLiteral("too many logs sent today"));
        if (status == 413) return done({}, QStringLiteral("diagnostic report too large"));
        const bool last = n + 1 == upload->total;
        const bool chunked = upload->path == QLatin1String("/v1/logs/desktop");
        const auto response = QJsonDocument::fromJson(answer).object();
        const auto code = response.value(QStringLiteral("code")).toString();
        static const QRegularExpression receipt(QStringLiteral(R"(\A[A-Z0-9]{4}-[A-Z0-9]{4}\z)"));
        const bool confirmed = last ? receipt.match(code).hasMatch() : !chunked || response.value(QStringLiteral("received")).toInt() == n + 1;
        if (!ok(status) || !confirmed) {
            if (attempt + 1 < PartTries && (!settled(status) || ok(status))) {
                if (!chunked || ok(status)) return sendPart(upload, n, attempt + 1, done, task);
                // Give a transient connection failure time to clear before retrying.
                QTimer::singleShot(attempt == 0 ? 500 : 1500, this, [this, upload, n, attempt, done, task] {
                    sendPart(upload, n, attempt + 1, done, task);
                });
                return;
            }
            if (ok(status)) return done({}, QStringLiteral("bad answer from the server"));
            return done({}, status == 0 ? QStringLiteral("no connection to the server") : QStringLiteral("server answered %1").arg(status));
        }
        if (task && task->progress) task->progress(n + 1, upload->total);
        if (last) return done(code, {});
        if (!chunked && !task) return sendPart(upload, n + 1, 0, done, task);
        QMetaObject::invokeMethod(this, [this, upload, n, done, task] { sendPart(upload, n + 1, 0, done, task); }, Qt::QueuedConnection);
    }, task);
}

QList<QJsonObject> Telemetry::readQueue() const
{
    QFile f(m_queueFile);
    if (!f.open(QIODevice::ReadOnly)) return {};
    QList<QJsonObject> items;
    for (const QJsonValue &v : QJsonDocument::fromJson(f.readAll()).array())
        if (v.isObject()) items << v.toObject();
    return items;
}

void Telemetry::writeQueue(const QList<QJsonObject> &items) const
{
    if (items.isEmpty()) {
        QFile::remove(m_queueFile);
        return;
    }
    QJsonArray array;
    for (const QJsonObject &o : items) array.append(o);
    QSaveFile f(m_queueFile);
    if (f.open(QIODevice::WriteOnly)) {
        f.write(QJsonDocument(array).toJson(QJsonDocument::Compact));
        f.commit();
    }
}

bool Telemetry::allowed(const QJsonObject &item) const
{
    if (item.value(QStringLiteral("path")).toString() != QLatin1String("/v1/event")) return false;
    const auto mode = m_settings.text(QStringLiteral("telemetry_errors"));
    return mode == QLatin1String("ALWAYS") || (mode == QLatin1String("ASK") && item.value(QStringLiteral("manual")).toBool());
}

void Telemetry::enqueue(const QByteArray &body, bool manual)
{
    const QJsonObject item{{QStringLiteral("path"), QStringLiteral("/v1/event")}, {QStringLiteral("body"), QString::fromUtf8(body)},
                           {QStringLiteral("manual"), manual}, {QStringLiteral("entry"), QUuid::createUuid().toString(QUuid::Id128)}};
    if (!allowed(item)) return;
    auto queue = readQueue();
    queue << item;
    while (queue.size() > MaxQueue) queue.removeFirst();
    writeQueue(queue);
}

void Telemetry::discardUnapproved()
{
    auto queue = readQueue();
    if (queue.removeIf([this](const auto &item) { return !allowed(item); })) writeQueue(queue);
}

void Telemetry::flush()
{
    if (!enabled() || m_flushing) return;
    discardUnapproved();
    const auto pending = readQueue();
    if (pending.isEmpty()) return;
    m_flushing = true;
    flushAt(pending, 0);
}

void Telemetry::flushAt(const QList<QJsonObject> &pending, qsizetype index)
{
    // An event can arrive while a different one is being delivered, even when
    // the queue is full. Remove by identity, not by an index into an old snapshot.
    while (index < pending.size() && !allowed(pending.at(index))) ++index;
    if (index >= pending.size()) {
        m_flushing = false;
        return;
    }
    const auto item = pending.at(index);
    post(QStringLiteral("/v1/event"), item.value(QStringLiteral("body")).toString().toUtf8(),
         [this, pending, index, item](int status, const QByteArray &) {
             if (settled(status)) {
                 auto current = readQueue();
                 if (current.removeOne(item)) writeQueue(current);
             }
             flushAt(pending, index + 1);
         });
}

QString Telemetry::classify(const QString &message)
{
    const QString m = message.toLower();
    auto has = [&m](const char *word) { return m.contains(QLatin1String(word)); };
    // The core watchdog restarted a core that stopped answering (ConnectionManager::coreRestarted).
    if (has("core watchdog")) return QStringLiteral("watchdog");
    if (has("permission") || has("not permitted") || has("access is denied") || has("operation not permitted")) return QStringLiteral("permission");
    if (has("service") && (has("outdated") || has("not installed") || has("not running"))) return QStringLiteral("service");
    if (has("tun") || has("wintun") || has("hev")) return QStringLiteral("tun");
    if (has("timeout") || has("timed out") || has("deadline exceeded")) return QStringLiteral("timeout");
    if (has("no such host") || has("resolve") || has("dns")) return QStringLiteral("dns");
    if (has("refused")) return QStringLiteral("refused");
    if (has("reset") || has("broken pipe") || has("eof")) return QStringLiteral("reset");
    if (has("unreachable") || has("no route") || has("network is down")) return QStringLiteral("unreachable");
    if (has("tls") || has("x509") || has("certificate") || has("reality") || has("handshake")) return QStringLiteral("tls");
    if (has("config") || has("json") || has("invalid") || has("unknown") || has("failed to parse")) return QStringLiteral("config");
    if (has("core") || has("xray")) return QStringLiteral("core");
    return QStringLiteral("other");
}

}  // namespace limcore
