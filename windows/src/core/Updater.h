#pragma once

#include <QNetworkAccessManager>
#include <QObject>
#include <QVariantMap>
#include <functional>

namespace limcore {

class CoreClient;

/**
 * Updates from limcore.org/updates/desktop (GitHub's LimCore-Desktop keeps only the bridge release
 * that moved older versions there), the way the Android app does from
 * LimCore-Android: reads update.json (version, date, notes, file, size, sha256), downloads the
 * installer, checks its SHA-256 and runs it silently (Inno Setup closes and restarts the app).
 * On Linux (limcore.org/updates/linux) the new AppImage takes the installed one's place
 * and is started once this app has quit; a LimCore installed as a .deb or .rpm downloads its
 * package (update.json's "packages") and installs it through pkexec.
 * Two channels, like the OpenWrt app's: stable (the folder above) and beta (the same name with
 * "-beta", where new versions go first; setting `update_channel` STABLE|BETA). Only newer
 * versions install, so going back to stable waits for stable to pass the beta that is installed.
 */
class Updater : public QObject {
    Q_OBJECT
    /** idle, checking, upToDate, available, downloading, failed. */
    Q_PROPERTY(QString state READ state NOTIFY changed)
    Q_PROPERTY(QString version READ version NOTIFY changed)
    /** Release notes in the UI language (ru falls back to en). */
    Q_PROPERTY(QVariantMap notes READ notes NOTIFY changed)
    Q_PROPERTY(qreal progress READ progress NOTIFY changed)
    Q_PROPERTY(QString error READ error NOTIFY changed)
    /** C10: "" , "required" (below update.json's min_version) or "blocked" (in its blocked list). */
    Q_PROPERTY(QString gate READ gate NOTIFY changed)

public:
#ifdef Q_OS_WIN
    static inline const QString Site = QStringLiteral("https://limcore.org/updates/desktop/");
    static inline const QString BetaSite = QStringLiteral("https://limcore.org/updates/desktop-beta/");
#else
    // The AppImage and its update.json (tools/publish-linux-release.sh).
    static inline const QString Site = QStringLiteral("https://limcore.org/updates/linux/");
    static inline const QString BetaSite = QStringLiteral("https://limcore.org/updates/linux-beta/");
#endif
    /** Where update.json and the files come from: the site, the only place new versions go. */
    static inline const QStringList Bases{Site};

    explicit Updater(QObject *parent = nullptr);

    QString state() const { return m_state; }
    QString version() const { return m_release.value(QStringLiteral("version")).toString(); }
    QVariantMap notes() const { return m_release.value(QStringLiteral("notes")).toMap(); }
    qreal progress() const { return m_progress; }
    QString error() const { return m_error; }
    QString gate() const { return m_gate; }
    /** The gate saved by an earlier check of this same version: it holds until a check says otherwise. */
    void restoreGate(const QString &gate);
    /** C10: what update.json says about [current]: "blocked", "required" or "". */
    static QString gateFor(const QVariantMap &release, const QString &current);

    Q_INVOKABLE void check();
    /** Downloads, checks and starts the installer; quitRequested follows when it runs. */
    Q_INVOKABLE void install();
    /** Servers to download through when the site doesn't answer directly (blocked): the core
     *  runs a temporary proxy through each in turn (its relay request). configs gives their
     *  delay-test configs, the selected server first. */
    void setRelay(CoreClient *core, std::function<QStringList()> configs) { m_core = core; m_relayConfigs = std::move(configs); }
    /** The beta channel (BetaSite) instead of the stable one; a change checks again. */
    void setBeta(bool beta);
    bool beta() const { return m_beta; }
    /** Decky's backend restarts its headless child after an update. */
    void setRestartExternally(bool on) { m_restartExternally = on; }

    /** Whether a found version may be installed without a click (not when it would ask for a
     *  password nobody can type, or one the user already refused for this version). */
    bool installsByItself() const;

    /** "1.2.10" > "1.2.9". */
    static bool newer(const QString &candidate, const QString &current);

signals:
    void changed();
    void quitRequested();

private:
    void fetch(const QString &name, int base, std::function<void(const QByteArray &, const QString &)> done);
    QNetworkRequest request(const QString &name, int base) const;
    void watch(QNetworkReply *reply, const QString &name);
    /** The same file through the relays of m_relayConfigs()[server…], each from Bases[0]. */
    void fetchViaRelay(const QString &name, const QStringList &configs, int server, const QString &firstError,
                       std::function<void(const QByteArray &, const QString &)> done);
    void setState(const QString &state, const QString &error = {});
    /** What to download: file, size, sha256 (the AppImage or installer, or this system's package). */
    QVariantMap asset() const;
#ifndef Q_OS_WIN
    void installPackage(const QString &path);
    QString m_refused;
#endif

    QNetworkAccessManager m_network;
    CoreClient *m_core = nullptr;
    std::function<QStringList()> m_relayConfigs;
    QString m_state = QStringLiteral("idle");
    QVariantMap m_release;
    qreal m_progress = 0;
    QString m_error;
    QString m_gate;
    bool m_restartExternally = false;
    bool m_beta = false;
};

}  // namespace limcore
