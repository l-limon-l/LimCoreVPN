#include "core/Telemetry.h"

#include "core/Scrubber.h"

#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QNetworkReply>
#include <QRandomGenerator>
#include <QSaveFile>
#include <memory>

namespace limcore {

namespace {

constexpr int MaxQueue = 20;
constexpr int MaxErrorClasses = 20;

bool ok(int status) { return status >= 200 && status <= 299; }
/** Sent, or refused for good: either way it doesn't wait in the queue. */
bool settled(int status) { return status >= 200 && status <= 499; }

}  // namespace

Telemetry::Telemetry(Settings &settings, const QString &queueFile, std::function<ClientInfo()> info, QObject *parent)
    : QObject(parent), m_settings(settings), m_queueFile(queueFile), m_info(std::move(info))
{
    m_transport = [this](const QString &url, const QByteArray &json, std::function<void(int, const QByteArray &)> done) {
        QNetworkRequest request{QUrl(url)};
        request.setHeader(QNetworkRequest::ContentTypeHeader, QStringLiteral("application/json"));
        request.setHeader(QNetworkRequest::UserAgentHeader, QStringLiteral("LimCore/") + QStringLiteral(LIMCORE_VERSION));
        request.setTransferTimeout(30'000);
        QNetworkReply *reply = m_network.post(request, json);
        connect(reply, &QNetworkReply::finished, this, [reply, done] {
            reply->deleteLater();
            const int status = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
            done(status, reply->readAll());
        });
    };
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
    if (withDevice && !c.device.isEmpty()) o.insert(QStringLiteral("device"), c.device);
    return o;
}

void Telemetry::post(const QString &path, const QByteArray &json, std::function<void(int, const QByteArray &)> done)
{
    QString base = m_endpoint;
    while (base.endsWith(QLatin1Char('/'))) base.chop(1);
    m_transport(base + path, json, std::move(done));
}

QJsonObject Telemetry::errorCounts() const
{
    return QJsonDocument::fromJson(m_settings.text(QStringLiteral("telemetry_error_counts")).toUtf8()).object();
}

void Telemetry::pingIfDue(const QString &mode)
{
    if (!enabled()) return;
    const QString day = m_clock().toUTC().date().toString(Qt::ISODate);
    if (m_pinging || !m_settings.flag(QStringLiteral("telemetry_usage")) || m_settings.text(QStringLiteral("telemetry_last_ping")) == day) {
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
    if (!m_settings.flag(QStringLiteral("telemetry_usage"))) return;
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
    submit(QStringLiteral("crash"), code, {}, stack, log);
}

void Telemetry::submit(const QString &kind, const QString &code, const QString &message, const QString &stack, const QString &log)
{
    if (!enabled()) return;
    QJsonObject body = common(true);
    body.insert(QStringLiteral("kind"), kind);
    body.insert(QStringLiteral("code"), code);
    if (!message.isEmpty()) body.insert(QStringLiteral("message"), scrub(message.left(2'000)));
    if (!stack.isEmpty()) body.insert(QStringLiteral("stack"), scrub(stack.left(60'000)));
    if (!log.isEmpty()) body.insert(QStringLiteral("log"), scrub(log.right(100'000)));
    const QByteArray json = QJsonDocument(body).toJson(QJsonDocument::Compact);
    post(QStringLiteral("/v1/event"), json, [this, json](int status, const QByteArray &) {
        if (!settled(status)) enqueue(QStringLiteral("/v1/event"), json);
    });
}

void Telemetry::sendLogs(const QString &logs, const QString &note, std::function<void(const QString &, const QString &)> done)
{
    if (!enabled()) return done({}, QStringLiteral("telemetry is not configured in this build"));
    QJsonObject body = common(true);
    body.insert(QStringLiteral("logs"), scrub(logs.right(MaxLogs)));
    if (!note.trimmed().isEmpty()) body.insert(QStringLiteral("note"), scrub(note.trimmed().left(2'000)));
    post(QStringLiteral("/v1/logs"), QJsonDocument(body).toJson(QJsonDocument::Compact), [done](int status, const QByteArray &answer) {
        if (status == 429) return done({}, QStringLiteral("too many logs sent today"));
        if (status == 0) return done({}, QStringLiteral("no connection to the server"));
        if (!ok(status)) return done({}, QStringLiteral("server answered %1").arg(status));
        const QString code = QJsonDocument::fromJson(answer).object().value(QStringLiteral("code")).toString();
        if (code.isEmpty()) return done({}, QStringLiteral("bad answer from the server"));
        done(code, {});
    });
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

void Telemetry::enqueue(const QString &path, const QByteArray &body)
{
    QList<QJsonObject> queue = readQueue();
    queue << QJsonObject{{QStringLiteral("path"), path}, {QStringLiteral("body"), QString::fromUtf8(body)}};
    while (queue.size() > MaxQueue) queue.removeFirst();
    writeQueue(queue);
}

void Telemetry::flush()
{
    if (!enabled() || m_flushing) return;
    const QList<QJsonObject> queue = readQueue();
    if (queue.isEmpty()) return;
    m_flushing = true;
    // One after another; what didn't get through goes back to the queue (with anything added meanwhile).
    auto left = std::make_shared<QList<QJsonObject>>();
    auto next = std::make_shared<std::function<void(int)>>();
    *next = [this, queue, left, next](int i) {
        if (i == queue.size()) {
            QList<QJsonObject> added = readQueue().mid(queue.size());
            writeQueue(*left + added);
            m_flushing = false;
            *next = nullptr;  // breaks the cycle
            return;
        }
        const QJsonObject item = queue[i];
        post(item.value(QStringLiteral("path")).toString(), item.value(QStringLiteral("body")).toString().toUtf8(),
             [left, next, item, i](int status, const QByteArray &) {
                 if (!settled(status)) *left << item;
                 if (*next) (*next)(i + 1);
             });
    };
    (*next)(0);
}

QString Telemetry::classify(const QString &message)
{
    const QString m = message.toLower();
    auto has = [&m](const char *word) { return m.contains(QLatin1String(word)); };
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
