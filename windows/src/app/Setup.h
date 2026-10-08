#pragma once

#include "data/Settings.h"

#include <QObject>
#include <QString>
#include <memory>

class QWindow;

namespace limcore {

/**
 * LimCore.exe --setup: the installer, in the app's own look (qml/setup/SetupWindow.qml). The
 * setup stub (setup/SetupStub.cpp) unpacks the app into a temporary folder, with administrator
 * rights, and runs it from there; this copies that folder into Program Files and does what the
 * Inno Setup script did: closes a running LimCore, removes what the old installers left, makes
 * the shortcuts, registers limcore:// and the "Apps" entry (under Inno's AppId, so it replaces
 * it), installs the service and starts LimCore as the user (not as administrator).
 * QML sees it as App (Theme reads the language through it; the colours stay the plain dark or
 * light theme) and as Setup.
 */
class Setup : public QObject
{
    Q_OBJECT
    Q_PROPERTY(Settings *settings READ settings CONSTANT)
    Q_PROPERTY(QString version READ version CONSTANT)
    Q_PROPERTY(QString installedVersion READ installedVersion CONSTANT)
    Q_PROPERTY(QString installDir READ installDir NOTIFY installDirChanged)
    Q_PROPERTY(bool desktopShortcut MEMBER m_desktopShortcut NOTIFY optionsChanged)
    Q_PROPERTY(bool startMenuShortcut MEMBER m_startMenuShortcut NOTIFY optionsChanged)
    Q_PROPERTY(bool resetSettings MEMBER m_resetSettings NOTIFY optionsChanged)
    Q_PROPERTY(bool silent READ silent CONSTANT)
    /** --uninstall <folder>: the same window removes LimCore (run by Uninstall.exe from a copy in %TEMP%). */
    Q_PROPERTY(bool uninstalling READ uninstalling CONSTANT)
    /** Uninstalling: also remove the subscriptions, servers and settings. */
    Q_PROPERTY(bool removeData MEMBER m_removeData NOTIFY optionsChanged)
    /** Linux: LimCore as a game in Steam's library (for a Steam Deck's Game Mode), and whether there is a Steam. */
    Q_PROPERTY(bool steamShortcut MEMBER m_steamShortcut NOTIFY optionsChanged)
    Q_PROPERTY(bool steamAvailable READ steamAvailable CONSTANT)
    /** Done, but something to know (Linux: the service wasn't installed). */
    Q_PROPERTY(QString notice READ notice NOTIFY stateChanged)
    /** welcome, installing, done or failed. */
    Q_PROPERTY(QString state READ state NOTIFY stateChanged)
    Q_PROPERTY(double progress READ progress NOTIFY progressChanged)
    Q_PROPERTY(QString status READ status NOTIFY progressChanged)
    Q_PROPERTY(QString error READ error NOTIFY stateChanged)

public:
    static inline const QString Arg = QStringLiteral("--setup");

    explicit Setup(const QStringList &args, QObject *parent = nullptr);
    ~Setup() override;

    Settings *settings() const { return m_settings.get(); }
    QString version() const;
    QString installedVersion() const { return m_installedVersion; }
    QString installDir() const { return m_installDir; }
    bool silent() const { return m_silent; }
    bool uninstalling() const { return m_uninstalling; }
    bool verySilent() const { return m_verySilent; }
    QString state() const { return m_state; }
    double progress() const { return m_progress; }
    QString status() const { return m_status; }
    QString error() const { return m_error; }
    bool steamAvailable() const { return m_steamAvailable; }
    QString notice() const { return m_notice; }

    Q_INVOKABLE bool systemDark() const;
    Q_INVOKABLE QString systemAccent() const;
    Q_INVOKABLE void setDarkTitleBar(QWindow *window, bool dark);
    Q_INVOKABLE void chooseFolder();
    Q_INVOKABLE void install();
    /** Starts the installed LimCore as the signed-in user. */
    Q_INVOKABLE void launch();
    /** Whether the started LimCore shows its window yet (the installer fades out then). */
    Q_INVOKABLE bool appWindowShown() const;
    Q_INVOKABLE void quit();

    /** Before [window] shows: no Windows open/close animation (the installer does its own). */
    static void prepareWindow(QWindow *window);

    /** /VERYSILENT: installs without a window and starts LimCore; the exit code. */
    int runQuietly();

signals:
    void installDirChanged();
    void optionsChanged();
    void stateChanged();
    void progressChanged();

private:
    void setProgress(double progress, const QString &status);
    void finish(const QString &error);
    /** The whole install, off the interface thread; an error message or empty. */
    QString work();
    /** The whole removal, off the interface thread; an error message or empty. */
    QString removal();

    std::unique_ptr<Settings> m_settings;
    QString m_installedVersion;
    QString m_installDir;
    bool m_desktopShortcut = true;
    bool m_startMenuShortcut = true;
    bool m_resetSettings = false;
    bool m_silent = false;
    bool m_verySilent = false;
    bool m_uninstalling = false;
    bool m_removeData = false;
    bool m_steamShortcut = false;
    bool m_steamAvailable = false;
    QString m_notice;
    QString m_state = QStringLiteral("welcome");
    double m_progress = 0;
    QString m_status;
    QString m_error;
};

}  // namespace limcore
