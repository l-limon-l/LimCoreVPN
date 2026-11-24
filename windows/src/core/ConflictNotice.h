#pragma once

#include "core/ConnectionManager.h"

#include <QStringList>

#include <algorithm>
#include <optional>

namespace limcore {

/**
 * When the conflicting software window (zapret, GoodbyeDPI) opens. LimCore reconnects by itself after
 * every change of a setting in the running config, so each edit of the per-app list brought the window
 * back: on a reconnect only programs that weren't running at the last check are worth showing again.
 */
class ConflictNotice
{
public:
    enum class Reason { NewConnection, Reconnect };

    /** The check a status change asks for, if any: one per time the connection comes up. */
    std::optional<Reason> onState(ConnectionManager::State state)
    {
        using State = ConnectionManager::State;
        const bool connected = state == State::Connected;
        std::optional<Reason> check;
        if (connected && !m_wasConnected) check = m_wasDown ? Reason::NewConnection : Reason::Reconnect;
        if (connected) m_wasDown = false;
        if (state == State::Disconnected) m_wasDown = true;
        m_wasConnected = connected;
        return check;
    }

    /** Whether the found programs open the window; known are those of the last check. */
    static bool shows(Reason reason, const QStringList &found, const QStringList &known)
    {
        if (reason == Reason::NewConnection) return !found.isEmpty();
        return std::any_of(found.begin(), found.end(), [&known](const QString &program) { return !known.contains(program); });
    }

private:
    bool m_wasConnected = false;
    /** The VPN was off since the last time it was up (a reconnect goes from Connected to Connecting). */
    bool m_wasDown = true;
};

} // namespace limcore
