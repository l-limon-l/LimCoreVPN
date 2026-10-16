#pragma once

#include <QImage>
#include <QObject>
#include <QPoint>
#include <QSystemTrayIcon>
#include <QWindow>

namespace limcore {

class StatusNotifierItem;

/**
 * LimCore in the notification area: left click opens the window, right click asks QML for
 * its own menu (TrayMenu) next to the cursor instead of the plain Windows one.
 */
class Tray : public QObject {
    Q_OBJECT
    Q_PROPERTY(QString tooltip READ tooltip WRITE setTooltip NOTIFY tooltipChanged)
    /** The icon: a white shield while disconnected, a green one while connected. */
    Q_PROPERTY(bool connected READ connected WRITE setConnected NOTIFY connectedChanged)

public:
    explicit Tray(QObject *parent = nullptr);

    QString tooltip() const { return m_tooltip; }
    void setTooltip(const QString &tooltip);
    bool connected() const { return m_connected; }
    void setConnected(bool connected);
    /** The tray shield at [size] px. */
    static QImage shield(bool connected, int size);
    Q_INVOKABLE void notify(const QString &title, const QString &text);
    /** Where the menu should open: the cursor (or the screen corner for LIMCORE_DEBUG_TRAY_MENU). */
    Q_INVOKABLE QPoint cursor() const;
    /** The work area (the screen without the taskbar) of the screen under [at]. */
    Q_INVOKABLE QRect workArea(QPoint at) const;
    /** Moves and resizes a window in one step (separate x/y/height changes make it jump). */
    Q_INVOKABLE void setGeometry(QWindow *window, const QRect &rect) const;

signals:
    void tooltipChanged();
    void connectedChanged();
    void openRequested();
    void menuRequested(QPoint at);

private:
    QSystemTrayIcon m_icon;
    QString m_tooltip = QStringLiteral("LimCore");
    bool m_connected = false;
    void applyIcon();
    /** Linux: LimCore's own tray item, which knows where it was clicked (null without a panel for it). */
    StatusNotifierItem *m_item = nullptr;
    /** Linux: where the panel last said the icon was clicked; null when it didn't say. */
    QPoint m_clickedAt;
};

}  // namespace limcore
