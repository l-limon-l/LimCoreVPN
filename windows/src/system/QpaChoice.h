#pragma once

#include <QString>

namespace limcore {

/**
 * Linux: the Qt platform plugin to start with (happ-desktop.md C6, «Настройки → Интерфейс →
 * Плагин платформы»). Empty: leave Qt's own choice. [setting] is DEFAULT, XCB or WAYLAND;
 * QT_QPA_PLATFORM set by hand ([fromEnvironment]) always wins.
 *
 * DEFAULT keeps what LimCore did before: on a Wayland desktop with XWayland the windows go
 * through X11, where they can be placed (the tray menu by the panel, the installer centred);
 * plain Wayland lets only the compositor place them. A choice that can't work on this session
 * (Wayland without a compositor, X11 without a display) falls back to the default.
 */
inline QString qpaPlatform(const QString &setting, bool hasX11, bool hasWayland, const QString &fromEnvironment)
{
    if (!fromEnvironment.isEmpty()) return {};
    if (setting == QLatin1String("WAYLAND") && hasWayland) return QStringLiteral("wayland");
    if (setting == QLatin1String("XCB") && hasX11) return QStringLiteral("xcb");
    if (hasX11 && hasWayland) return QStringLiteral("xcb");
    return {};
}

}  // namespace limcore
