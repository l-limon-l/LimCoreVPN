// The window's own title bar on Linux: the window is frameless (Main.qml) and QML moves and
// resizes it through the window manager (QWindow::startSystemMove/startSystemResize, which X11
// and Wayland compositors both take), so there's nothing to filter here. The system frame is
// the window manager's, through Main.qml's flags.
#include "app/WindowChrome.h"

#include <QWindow>

namespace limcore {

void WindowChrome::attach(QWindow *window, bool resizable)
{
    m_window = window;
    m_resizable = resizable;
}

void WindowChrome::setSystemFrame(bool system)
{
    if (m_systemFrame == system) return;
    m_systemFrame = system;
    emit systemFrameChanged();
}

void WindowChrome::applyStyle() {}

void WindowChrome::minimize() { m_window->showMinimized(); }

void WindowChrome::toggleMaximized()
{
    if (m_window->windowStates() & Qt::WindowMaximized) m_window->showNormal();
    else m_window->showMaximized();
}

bool WindowChrome::nativeEventFilter(const QByteArray &, void *, qintptr *) { return false; }

}  // namespace limcore
