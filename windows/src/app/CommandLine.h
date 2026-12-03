#pragma once

#include <QStringList>

namespace limcore::CommandLine {

/**
 * B12: LimCore.exe --connect | --disconnect | --toggle (Task Scheduler, desktop shortcuts, scripts)
 * do what limcore://connect|disconnect|toggle do: they become those links, so a running LimCore
 * gets them through the single-instance forwarding and a new one handles them after it starts.
 */
inline QStringList withActionLinks(QStringList args)
{
    for (QString &a : args)
        if (a == QLatin1String("--connect") || a == QLatin1String("--disconnect") || a == QLatin1String("--toggle"))
            a = QStringLiteral("limcore://") + a.mid(2);
    return args;
}

}  // namespace limcore::CommandLine
