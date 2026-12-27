#pragma once

#include "data/Models.h"
#include "data/Settings.h"
#include "parser/SubscriptionParser.h"

#include <QNetworkAccessManager>
#include <QObject>
#include <functional>
#include <memory>

namespace limcore {

/** Settings → Subscriptions, for options a subscription leaves to the global ones. */
struct SubscriptionDefaults {
    bool sendHwid = true;
    DeviceIdentity device;
    int timeoutSeconds = Subscription::DefaultRequestTimeout;
    ServerSort sort = ServerSort::None;
    bool rejectDuplicates = true;
};

/**
 * Subscriptions, servers and the selection, kept in profiles.json. Subscriptions download
 * through QNetworkAccessManager the way panels such as Remnawave expect (Happ's User-Agent,
 * x-hwid and x-device-* headers).
 */
/**
 * Subscription download errors in words (docs/happ-spec/happ-desktop.md B1). Pure functions,
 * tested on their own.
 */
namespace SubscriptionErrors {
/** "Неверный формат ссылки на подписку: …" when [url] isn't an http(s) address with a host, else empty. */
QString badUrl(const QString &url);
/** The human name of an HTTP status ("доступ запрещён", "ошибка шлюза"…). */
QString statusName(int code);
/** The text for an HTTP status the server answered with ([headers] lower-case names, [body] its start). */
QString forStatus(int code, const QMap<QByteArray, QByteArray> &headers, const QByteArray &body);
/** The text for a network failure (Qt's error code; [detail] Qt's own words). */
QString forNetwork(int qtError, const QString &detail);
}  // namespace SubscriptionErrors

/** Why pasted text couldn't be imported, in words (B2). */
namespace ImportErrors {
QString emptyClipboard();
/** The reason for [text] that gave no server: by what it looks like (link kind, JSON…). */
QString reason(const QString &text);
}  // namespace ImportErrors

class ProfileRepository : public QObject {
    Q_OBJECT

public:
    using Done = std::function<void(const QString &error)>;

    ProfileRepository(const QString &file, const DeviceIdentity &realDevice, QObject *parent = nullptr);

    const StoredData &data() const { return m_data; }
    const DeviceIdentity &realDevice() const { return m_realDevice; }
    const Profile *selectedProfile() const { return m_data.profile(m_data.selectedProfileId); }
    const Subscription *subscription(const QString &id) const;

    /** Options for every subscription that doesn't set its own. */
    std::function<SubscriptionDefaults()> defaults = [] { return SubscriptionDefaults(); };
    /** After each download, with the provider's headers; the flag is true on the first one. */
    std::function<void(const Subscription &, const SubscriptionMeta &, bool firstDownload)> onProviderHeaders;

    void select(const QString &profileId);
    /** Adds a subscription (url and the user's options) and downloads it. */
    void addSubscription(const QString &url, Subscription options, Done done);
    using Added = std::function<void(const QString &id, const QString &error)>;
    void addIdentified(const QString &url, Subscription options, Added done);
    /**
     * Downloads the subscription again. When the answer moves it (new-url / new-domain), it is
     * downloaded once more from the new address at once, so that answer's servers and settings
     * apply now rather than at the next update (Happ 4.8.3, part D). [moved]: that second time.
     */
    void refresh(const QString &subscriptionId, Done done, bool moved = false);
    void updateSubscription(const QString &id, const std::function<void(Subscription &)> &change);
    void deleteSubscription(const QString &id);
    void deleteProfile(const QString &id);
    void deleteManualServers();
    void clearProfiles();
    /** Imports share links or Xray JSON (a URL adds a subscription); done gets the count or an error. */
    void import(const QString &text, std::function<void(int added, const QString &error)> done,
                std::function<void(const QString &subscriptionId)> onSubscription = {});
    /** Saves a server edited by hand as a JSON profile; returns an error or empty. */
    QString saveProfile(const QString &profileId, const QString &name, const QString &configJson);
    /** Ids of subscriptions being downloaded. */
    QSet<QString> refreshing() const { return {m_downloads.keyBegin(), m_downloads.keyEnd()}; }

    static inline const QString HappCompatVersion = QStringLiteral("4.4.1");
    /** Panels serve full Xray JSON only to clients they know, so we present ourselves as Happ-compatible. */
    static QString userAgent();
    /** A stable 16-hex-digit HWID derived from a machine id. */
    static QString hwidOf(const QString &deviceId);
    /** How far the local clock is ahead of a server's HTTP Date header, in seconds; empty if it can't be read. */
    static std::optional<qint64> clockSkewSeconds(const QByteArray &dateHeader, qint64 nowMs);

signals:
    void dataChanged();
    void refreshingChanged();
    /** The provider sent subscriptions-expand-now: the server list opens that subscription. */
    void expandRequested(const QString &subscriptionId);
    /** A subscription server answered; skew is clockSkewSeconds() of its Date header. */
    void serverClock(qint64 skewSeconds);

private:
    struct FetchOptions {
        bool sendHwid = true;
        bool hwidInCookie = false;
        bool allowInsecure = false;
        int timeoutSeconds = Subscription::DefaultRequestTimeout;
        QString userAgent;
        DeviceIdentity device;
    };
    using Fetched = std::function<void(const QString &body, const QMap<QString, QString> &headers, const QString &error)>;
    void fetch(const QString &url, const FetchOptions &options, Fetched done);
    struct Download {
        QString url;
        QList<Done> waiting;
    };
    void applyDownload(const QString &subscriptionId, const std::shared_ptr<Download> &request,
                       const QString &body, const QMap<QString, QString> &headers, Done done);
    /** Removes servers that repeat an earlier one exactly (name and config); returns how many. */
    static int dropDuplicates(QList<ImportedServer> &servers);
    Profile toProfile(const ImportedServer &server, const QString &subscriptionId) const;
    void mutate(const std::function<void(StoredData &)> &change);
    void save() const;

    QString m_file;
    DeviceIdentity m_realDevice;
    StoredData m_data;
    QHash<QString, std::shared_ptr<Download>> m_downloads;
    QNetworkAccessManager m_network;
};

}  // namespace limcore
