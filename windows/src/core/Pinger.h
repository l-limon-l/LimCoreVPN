#pragma once

#include "core/CoreClient.h"
#include "data/ConnectionOptions.h"

#include <QObject>
#include <QSet>
#include <deque>
#include <functional>

namespace limcore {

/**
 * Delay tests, as on Android: through the server (proxy GET/HEAD via a temporary core), TCP
 * handshake or ICMP. Balancer configs are measured per member and the best one counts (a test
 * core has no observatory data).
 */
class Pinger : public QObject {
    Q_OBJECT

public:
    static constexpr qint64 Failed = -1;
    static constexpr int MaxParallel = 32;

    Pinger(Settings &settings, ConnectionOptions &options, CoreClient &core, QObject *parent = nullptr);
    ~Pinger() override;

    /** Background connection health checks share the concurrency cap but
     * never wait behind a whole subscription or get cancelled with its pings. */
    void probe(const Profile &profile, std::function<void(qint64)> done);
    void delay(const Profile &profile, std::function<void(qint64 ms)> done);
    void cancelQueued(const QSet<QString> &ids);
    static qint64 echoTime(const QByteArray &output);

private:
    using Job = std::function<void(std::function<void()> release)>;
    void measure(const Profile &profile, const QString &member, std::function<void(qint64)> done, bool probe = false);
    void tcp(const QString &host, int port, int timeoutMs, std::function<void(qint64, const QString &)> done);
    void icmp(const QString &host, int timeoutMs, std::function<void(qint64, const QString &)> done);
    void schedule(const QString &profileId, Job job);
    void runQueued();

    Settings &m_settings;
    ConnectionOptions &m_options;
    CoreClient &m_core;
    /** Servers measured at once: setting ping_concurrency (temporary cores are heavy). */
    int parallel() const;
    /** The installed core has no tcping/icmp (an older service): the app pings itself. */
    bool m_localPings = false;
    int m_active = 0;
    struct Pending { QString id; Job job; };
    std::deque<Pending> m_queue;
    std::deque<Job> m_health;
};

}  // namespace limcore
