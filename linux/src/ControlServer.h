#pragma once

#include <QJsonObject>
#include <QLocalServer>
#include <QObject>

namespace limcore {

class AppController;

/**
 * LimCore's control socket on Linux, for the Steam Deck's Decky plugin (decky/): the plugin's
 * backend runs as the same user and drives the app from Steam's Quick Access menu. One JSON
 * object per line each way: {"method": …} → the answer, or {"error": "…"}.
 *
 * state       → {state, server, selectedId, error, needsService, since, down, up, headless, ru,
 *               interceptor (a running zapret, which breaks the VPN)}
 * servers     → {selectedId, groups: [{id, title, servers: [{id, name, flag, ping}]}]}
 * select {id} · connect {id?} · disconnect · toggle · ping {group?} · refresh ·
 * stopInterceptors (stops zapret through the service) → state
 * processes → {processes: [{name, path, app}]}
 * setPerApp {mode: OFF|BYPASS|ON, apps: [name or path]} → state (reconnects when active)
 * checkUpdate · installUpdate · updateService → state (updates are explicit, service needs polkit)
 * state also includes version, perApp, updater and service status for the plugin's tabs, and
 * telemetry {enabled, usage, errors: ASK|ALWAYS|NEVER, crashPending, logs {state, code, error}}.
 * setTelemetry {usage?, errors?} → state
 * sendLogs {note, extra} → state; logs.state goes sending → sent (with the support code) | failed
 * crashReport {action: send|always|decline} → state (the last run's crash, when errors are ASK)
 * pluginError {message, stack, log} → state (sent only when errors are ALWAYS)
 * handover    → a headless LimCore quits and leaves the connection to the window that asked
 *               (it reconnects on start, like after an update)
 *
 * The socket is /run/user/<uid>/limcore-control.sock (else /tmp/limcore-control-<uid>.sock),
 * readable by the user only.
 */
class ControlServer : public QObject {
    Q_OBJECT

public:
    explicit ControlServer(AppController *app, QObject *parent = nullptr);

    static QString path();
    /** Sends one request to a running LimCore and waits for its answer; false if none answers. */
    static bool ask(const QJsonObject &request, QJsonObject *reply = nullptr, int timeoutMs = 2000);
    bool listen();

private:
    friend class ControlServerTest;
    QJsonObject handle(const QJsonObject &request);
    QJsonObject state() const;
    QJsonObject servers() const;
    QJsonObject perApp() const;

    AppController *m_app;
    QLocalServer m_server;
    /** The last "send logs" from the plugin: idle, sending, sent or failed. */
    QJsonObject m_logs{{QStringLiteral("state"), QStringLiteral("idle")}};
};

}  // namespace limcore
