#pragma once

#include <QNetworkAccessManager>
#include <QObject>
#include <QVariantMap>

namespace limcore {

/**
 * Updates from limcore.org/updates/desktop (github.com/l-limon-l/LimCore-Desktop, the same layout,
 * as the fallback), the way the Android app does from
 * LimCore-Android: reads update.json (version, date, notes, file, size, sha256), downloads the
 * installer, checks its SHA-256 and runs it silently (Inno Setup closes and restarts the app).
 * On Linux (github.com/l-limon-l/LimCore-Linux) the new AppImage takes the installed one's place
 * and is started once this app has quit; a LimCore installed as a .deb or .rpm downloads its
 * package (update.json's "packages") and installs it through pkexec.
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

public:
#ifdef Q_OS_WIN
    static inline const QString Repository = QStringLiteral("l-limon-l/LimCore-Desktop");
    static inline const QString Site = QStringLiteral("https://limcore.org/updates/desktop/");
#else
    // The AppImage and its update.json (tools/publish-linux-release.sh).
    static inline const QString Repository = QStringLiteral("l-limon-l/LimCore-Linux");
    static inline const QString Site = QStringLiteral("https://limcore.org/updates/linux/");
#endif
    static inline const QString Page = QStringLiteral("https://github.com/") + Repository;
    /** Where update.json and the files are tried, in order: the site, then GitHub (raw.githubusercontent.com
     * is blocked by some providers; github.com/…/raw redirects to it). */
    static inline const QStringList Bases{
        Site,
        QStringLiteral("https://raw.githubusercontent.com/") + Repository + QStringLiteral("/main/"),
        QStringLiteral("https://github.com/") + Repository + QStringLiteral("/raw/main/"),
    };

    explicit Updater(QObject *parent = nullptr);

    QString state() const { return m_state; }
    QString version() const { return m_release.value(QStringLiteral("version")).toString(); }
    QVariantMap notes() const { return m_release.value(QStringLiteral("notes")).toMap(); }
    qreal progress() const { return m_progress; }
    QString error() const { return m_error; }

    Q_INVOKABLE void check();
    /** Downloads, checks and starts the installer; quitRequested follows when it runs. */
    Q_INVOKABLE void install();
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
    void setState(const QString &state, const QString &error = {});
    /** What to download: file, size, sha256 (the AppImage or installer, or this system's package). */
    QVariantMap asset() const;
#ifndef Q_OS_WIN
    void installPackage(const QString &path);
    QString m_refused;
#endif

    QNetworkAccessManager m_network;
    QString m_state = QStringLiteral("idle");
    QVariantMap m_release;
    qreal m_progress = 0;
    QString m_error;
    bool m_restartExternally = false;
};

}  // namespace limcore
