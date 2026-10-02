#pragma once

#include <QObject>
#include <QPoint>
#include <QSystemTrayIcon>
#include <QWindow>

namespace limcore {

/**
 * LimCore in the notification area: left click opens the window, right click asks QML for
 * its own menu (TrayMenu) next to the cursor instead of the plain Windows one.
 */
class Tray : public QObject {
    Q_OBJECT
    Q_PROPERTY(QString tooltip READ tooltip WRITE setTooltip NOTIFY tooltipChanged)

public:
    explicit Tray(QObject *parent = nullptr);

    QString tooltip() const { return m_icon.toolTip(); }
    void setTooltip(const QString &tooltip);
    Q_INVOKABLE void notify(const QString &title, const QString &text);
    /** Where the menu should open: the cursor (or the screen corner for LIMCORE_DEBUG_TRAY_MENU). */
    Q_INVOKABLE QPoint cursor() const;
    /** The work area (the screen without the taskbar) of the screen under [at]. */
    Q_INVOKABLE QRect workArea(QPoint at) const;
    /** Moves and resizes a window in one step (separate x/y/height changes make it jump). */
    Q_INVOKABLE void setGeometry(QWindow *window, const QRect &rect) const;

signals:
    void tooltipChanged();
    void openRequested();
    void menuRequested(QPoint at);

private:
    QSystemTrayIcon m_icon;
};

}  // namespace limcore
