#pragma once

#include <QAbstractNativeEventFilter>
#include <QObject>

class QWindow;

namespace limcore {

/** The main window draws its own title bar (Main.qml's TitleBar, like Telegram's): no system
 *  caption, but Windows still resizes, snaps, maximizes on a double click and animates it,
 *  and draws its shadow and round corners. The top strip drags the window; its right end
 *  holds the window buttons. With [systemFrame] the window keeps the system's caption and
 *  frame instead (Settings → Interface). Exposed to QML as Chrome. */
class WindowChrome : public QObject, public QAbstractNativeEventFilter
{
    Q_OBJECT
    Q_PROPERTY(int titleHeight READ titleHeight CONSTANT)
    Q_PROPERTY(int buttonWidth READ buttonWidth CONSTANT)
    Q_PROPERTY(bool systemFrame READ systemFrame NOTIFY systemFrameChanged)

public:
    using QObject::QObject;
    int titleHeight() const { return 34; }
    int buttonWidth() const { return 46; }
    bool systemFrame() const { return m_systemFrame; }

    /** Switches between the system's frame and the app's own. Main.qml's flags follow
     *  systemFrame, so they change first; the window's styles are redone after. */
    void setSystemFrame(bool system);

    /** Takes the system caption off [window] (keeping its frame's behaviour); a window that
     *  isn't [resizable] (the installer's) neither resizes nor maximizes. */
    void attach(QWindow *window, bool resizable = true);

    bool nativeEventFilter(const QByteArray &eventType, void *message, qintptr *result) override;

signals:
    void systemFrameChanged();

private:
    void applyStyle();

    QWindow *m_window = nullptr;
    void *m_hwnd = nullptr;
    bool m_resizable = true;
    bool m_systemFrame = false;
};

}  // namespace limcore
