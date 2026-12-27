#pragma once

#include "data/Settings.h"

#include <QByteArray>
#include <QDateTime>
#include <QJsonObject>
#include <QMap>
#include <QNetworkAccessManager>
#include <QNetworkReply>
#include <QPointer>
#include <QSet>
#include <atomic>
#include <QObject>
#include <QString>
#include <functional>
#include <memory>

namespace limcore {

/**
 * Usage numbers and error reports for the developer, sent to the LimCore telemetry worker
 * (tools/telemetry); the Kotlin Telemetry, ported. What goes out:
 *  - a ping once a UTC day while the app runs (always enabled): a random
 *    install id, platform, version, OS, CPU, language, tunnel mode, and how many connection errors
 *    of each class (classify) happened since the last ping — no texts;
 *  - crash and error reports with a log excerpt, only as telemetry_errors (ASK/ALWAYS/NEVER) allows;
 *  - logs the user sends from the Logs screen (they get a code to tell support).
 * Texts are scrubbed first (core/Scrubber). Reports that couldn't be sent wait in the queue file.
 */
class Telemetry : public QObject {
    Q_OBJECT

public:
    /**
     * The deployed worker (tools/telemetry/README.md). Empty: telemetry is off. Keep it equal to
     * Telemetry.ENDPOINT in shared/src/main/kotlin/com/limcore/vpn/telemetry/Telemetry.kt.
     * Only official builds (made with LimCore's signing keys, LIMCORE_OFFICIAL_BUILD from CMake)
     * send anything: a fork built from this source reports nothing to LimCore.
     */
#ifdef LIMCORE_OFFICIAL_BUILD
    static inline const QString Endpoint = QStringLiteral("https://stats.limcore.cc");
#else
    static inline const QString Endpoint;
#endif
    static constexpr int MaxLogs = 1'000'000;
    /**
     * Logs go zlib-compressed in pieces of PartBytes (~8 KB of base64), a connection for each, to
     * /v1/logs/part: some Russian networks cut a connection to Cloudflare after 16-20 KB.
     */
    static constexpr int PartBytes = 6'000;
    static constexpr int MaxParts = 40;

    struct ClientInfo {
        /** windows, linux or decky (the plugin's headless LimCore). */
        QString platform, version, os, arch, lang, device;
        /**
         * The IANA time zone ("Europe/Moscow"); empty: the system's. The server reads the user's
         * country from it, as the request's own address is often the VPN server's.
         */
        QString timeZone;
    };
    /** Posts JSON; [done] gets the status (0 when it didn't get through) and the answer. */
    using Transport = std::function<void(const QString &url, const QByteArray &json, std::function<void(int status, const QByteArray &answer)> done)>;

    Telemetry(Settings &settings, const QString &queueFile, std::function<ClientInfo()> info, QObject *parent = nullptr);

    /** Tests: another server and transport, and a clock. */
    void setEndpoint(const QString &endpoint) { m_endpoint = endpoint; }
    void setTransport(Transport transport) { m_transport = std::move(transport); }
    void setClock(std::function<QDateTime()> clock) { m_clock = std::move(clock); }

    bool enabled() const { return !m_endpoint.isEmpty(); }
    /** Made on first use and kept, also through a settings reset. */
    QString installId();

    /** Sends the daily ping if it's due and allowed, then the reports that waited. */
    void pingIfDue(const QString &mode);
    /** Counts a failed connection by its class (for the next ping); nothing of [message] is kept. */
    void countError(const QString &message);
    /** A failed connection worth a report: sent only with telemetry_errors ALWAYS. */
    void reportError(const QString &message, const QString &log, const QString &code = {});
    /** A crash: sent with ALWAYS, or when [userChose] to send this one. */
    void reportCrash(const QString &stack, const QString &log, const QString &code = QStringLiteral("uncaught"), bool userChose = false);
    /** Sends logs with the user's note; [done] gets the code for support or an error. */
    void sendLogs(const QString &logs, const QString &note, std::function<void(const QString &code, const QString &error)> done);
    using ReportDone = std::function<void(const QString &, const QString &)>;
    struct ReportTask {
        std::atomic_bool cancelled{false};
        std::function<void(int sent, int total)> progress;
        QPointer<QNetworkReply> reply;
        // The worker only reads the atomic flag. The reply belongs to the event loop.
        void cancel();
    };
    using Task = std::shared_ptr<ReportTask>;
    // The worker reads each file up to its initial size. A same-named string
    // supplies a fallback when a file is missing (notably the in-memory app log).
    void sendDiagnostic(const QMap<QString, QString> &logs, const QString &note, ReportDone done, Task task = {},
                        const QMap<QString, QString> &files = {}, const QSet<QString> &deviceIds = {});
    /** Send queued reports still allowed by the user. Keep transient failures for later. */
    void flush();

    /** The class of a connection error message, the same as Telemetry.classify in Kotlin. */
    static QString classify(const QString &message);

private:
    QJsonObject common(bool withDevice);
    void submit(const QString &kind, const QString &code, const QString &message, const QString &stack, const QString &log, bool manual = false);
    void post(const QString &path, const QByteArray &json, std::function<void(int, const QByteArray &)> done, Task task = {});
    void sendPacked(const QByteArray &packed, const QString &note, bool diagnostic, ReportDone done, Task task = {});
    struct Upload {
        QString path;
        int total;
        std::function<QByteArray(int)> part;
    };
    void sendPart(std::shared_ptr<const Upload> upload, int n, int attempt, ReportDone done, Task task);
    QJsonObject errorCounts() const;
    QList<QJsonObject> readQueue() const;
    void writeQueue(const QList<QJsonObject> &items) const;
    void enqueue(const QByteArray &body, bool manual);
    bool allowed(const QJsonObject &item) const;
    void discardUnapproved();
    void flushAt(const QList<QJsonObject> &pending, qsizetype index);

    Settings &m_settings;
    QString m_queueFile;
    std::function<ClientInfo()> m_info;
    QString m_endpoint = Endpoint;
    Transport m_transport;
    std::function<QDateTime()> m_clock = [] { return QDateTime::currentDateTimeUtc(); };
    QNetworkAccessManager m_network;
    bool m_pinging = false;
    bool m_flushing = false;
};

}  // namespace limcore
