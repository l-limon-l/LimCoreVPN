#pragma once

#include <QAbstractNativeEventFilter>
#include <QObject>

class QWindow;

namespace limcore {

/** The main window draws its own title bar (Main.qml's TitleBar, like Telegram's): no system
 *  caption, but Windows still resizes, snaps, maximizes on a double click and animates it,
 *  and draws its shadow and round corners. The top strip drags the window; its right end
 *  holds the window buttons. Exposed to QML as Chrome. */
class WindowChrome : public QObject, public QAbstractNativeEventFilter
{
    Q_OBJECT
    Q_PROPERTY(int titleHeight READ titleHeight CONSTANT)
    Q_PROPERTY(int buttonWidth READ buttonWidth CONSTANT)

public:
    using QObject::QObject;
    int titleHeight() const { return 34; }
    int buttonWidth() const { return 46; }

    /** Takes the system caption off [window] (keeping its frame's behaviour); a window that
     *  isn't [resizable] (the installer's) neither resizes nor maximizes. */
    void attach(QWindow *window, bool resizable = true);

    bool nativeEventFilter(const QByteArray &eventType, void *message, qintptr *result) override;

private:
    QWindow *m_window = nullptr;
    void *m_hwnd = nullptr;
    bool m_resizable = true;
};

}  // namespace limcore
