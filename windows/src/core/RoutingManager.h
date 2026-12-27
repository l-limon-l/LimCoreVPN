#pragma once

#include "core/CoreClient.h"
#include "data/ProfileRepository.h"
#include "data/RoutingProfile.h"
#include "data/Settings.h"

#include <QHash>
#include <QObject>
#include <QTimer>
#include <QVariantList>
#include <functional>
#include <optional>

namespace limcore {

/**
 * Routing profiles per owner (docs/happ-spec/routing.md): routing.json, the owners' switches,
 * imports from links, the clipboard and providers, and each profile's own geo files, downloaded
 * by the core into the profile's folder (the service keeps them where it reads them) and
 * checked by parsing them. Changes apply on the next connect.
 */
class RoutingManager : public QObject {
    Q_OBJECT

public:
    enum class Source { User, Provider };
    /** What an import or copy came to. */
    struct Outcome {
        QString error;
        QString ownerId;
        QString name;
        bool added = false;
        bool updated = false;
        /** A user import of a name the owner has: replace it? (5.2) */
        bool needsConfirm = false;
    };

    RoutingManager(const QString &file, Settings &settings, ProfileRepository &repository, CoreClient &core, QObject *parent = nullptr);

    /** Reads routing.json, or (once) moves the older global profiles of settings "routing" into it. */
    void load();
    /** Once the core is set up: profiles whose geo files are missing download them. */
    void checkGeoFiles();
    /** The self-test: downloads write small generated files instead of calling the core. */
    void setTestMode(bool on) { m_testMode = on; }

    const RoutingStore &store() const { return m_store; }
    /** The proxy downloads go through while connected (the core's own SOCKS inbound); empty = direct. */
    std::function<QString()> downloadProxy = [] { return QString(); };

    QString ownerName(const QString &ownerId) const;
    /** A subscription of full Xray JSON configs: its one profile is the provider's, restricted. */
    bool isJsonOwner(const QString &ownerId) const;
    /** Owners a profile can be added to: the server list, then the subscriptions that aren't JSON. */
    QStringList ownerChoices() const;
    /** Owners with profiles, the server list first, then subscriptions in their order. */
    QStringList ownersWithProfiles() const;
    const RoutingEntry *entry(const QString &ownerId, const QString &name) const;

    /** A new default profile (2.7); returns the error or "". */
    QString create(const QString &ownerId, const QString &name);
    void remove(const QString &ownerId, const QString &name);
    void removeOwner(const QString &ownerId);
    void select(const QString &ownerId, const QString &name);
    /** False when routing can't be switched on: the owner has no profile (or is a JSON subscription). */
    bool setEnabled(const QString &ownerId, bool enabled);
    void setIgnore(const QString &ownerId, bool ignore);
    /** One of the editor's fields, saved at once; returns an error ("" = saved). */
    QString setField(const QString &ownerId, const QString &name, const QString &key, const QVariant &value);
    /** An outbound's rules as the list editor shows them: the sites, then the IPs, one per line. */
    QString rulesText(const QString &ownerId, const QString &name, const QString &outbound) const;
    void setRulesText(const QString &ownerId, const QString &name, const QString &outbound, const QString &text);
    /** The outbound's rules in the profile's default snapshot, if it has one. */
    std::optional<QString> defaultRulesText(const QString &ownerId, const QString &name, const QString &outbound) const;
    /** The tag picker: adds [tag] as a line of the outbound's rules, or takes it out wherever it is. */
    void toggleTag(const QString &ownerId, const QString &name, const QString &outbound, const QString &tag);

    /** Imports into [ownerId]; a name the owner has needs [replace] when the user imports it. */
    Outcome import(const RoutingImport &payload, const QString &ownerId, Source source, bool replace);
    /** Copies a profile into another owner under the same name (its geo files are downloaded again). */
    Outcome copy(const QString &fromOwner, const QString &fromName, const QString &toOwner, bool replace);
    /** routing/off: from a provider it sets providerRoutingDisabled, from the user it turns routing off. */
    void routingOff(const QString &ownerId, Source source);
    /** A subscription's routing header, routing lines of its body and routing-enable (skipped with ignoreProfile). */
    void applyProvider(const QString &subscriptionId, const QStringList &links, std::optional<bool> routingEnabled);
    /** Removes owners whose subscription is gone, with their profiles' folders. */
    void prune();

    void download(const QString &ownerId, const QString &name);
    bool downloading(const QString &profileId) const { return m_downloads.contains(profileId); }
    /** 0…100 of a running download (estimated from the part files against the last sizes). */
    int progress(const QString &profileId) const;
    QString geoDir(const QString &profileId) const;
    /** Both files of the profile are in its folder. */
    bool filesComplete(const QString &profileId) const;
    /** Downloads the profile in use for [ownerId] needs before a connection; [done] says whether they're in.
     *  A profile with readable files from before connects at once while the new ones download (B6). */
    void ensureFiles(const QString &profileId, std::function<void(bool ok)> done);

    /**
     * B6: every geo download for the manager window, newest first: {profileId, profile, owner,
     * state ("downloading" | "error" | "done"), file, progress (0…100, -1 unknown), done, total
     * (bytes, 0 unknown), error}. Finished ones stay a few seconds, failed ones until retried or dismissed.
     */
    QVariantList downloadList() const;
    void dismiss(const QString &profileId);
    /** The owner id and name of a profile, for opening its page. */
    std::optional<QPair<QString, QString>> ownerAndName(const QString &profileId);
    /** A geo download error in words (HTTP codes, network, "not a geo file"). */
    static QString errorText(const QString &error);
    /** Seconds a finished download stays in the list. */
    static constexpr int DoneShownMs = 4000;

signals:
    void changed();
    void geoChanged();
    /** Toasts for the user (download failures). */
    void message(const QString &text);
    void geoFinished(const QString &profileId, const QString &error);

private:
    RoutingEntry *find(const QString &ownerId, const QString &name);
    std::pair<RoutingOwner *, RoutingEntry *> findById(const QString &profileId);
    bool save() const;
    void commit();
    void startDownload(const QString &profileId, bool provider);
    void checkDownload(const QString &profileId, const QString &error);
    void finishDownload(const QString &profileId, const QString &error);
    void removeFolder(const QString &profileId);
    void pollProgress();

    QString m_file;
    Settings &m_settings;
    ProfileRepository &m_repository;
    CoreClient &m_core;
    RoutingStore m_store;
    bool m_testMode = false;
    struct Download {
        bool provider = false;
        QString dir, geoipUrl, geositeUrl;
        qint64 lastUpdated = 0;
        int progress = 0;
        QString file;  // the one downloading now
        qint64 done = 0, total = 0;
        qint64 startedAt = 0;
        QList<std::function<void(bool)>> waiting;
    };
    QHash<QString, Download> m_downloads;
    /** Finished downloads still shown (B6). */
    struct Finished {
        QString error;
        qint64 at = 0;
    };
    QHash<QString, Finished> m_finished;
    QTimer m_progressTimer;
};

}  // namespace limcore
