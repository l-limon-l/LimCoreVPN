#pragma once

#include <QDBusAbstractAdaptor>
#include <QDBusArgument>
#include <QDBusObjectPath>
#include <QImage>
#include <QObject>
#include <QPoint>

class QDBusServiceWatcher;

namespace limcore {

/** One picture of an icon as the StatusNotifierItem spec sends it: width, height, ARGB32 in network order. */
struct SniPixmap {
    int width = 0;
    int height = 0;
    QByteArray data;
};
using SniPixmaps = QList<SniPixmap>;
/** ToolTip: icon name, icon pictures, title, text. */
struct SniToolTip {
    QString iconName;
    SniPixmaps icon;
    QString title;
    QString text;
};

/**
 * LimCore's tray icon on Linux: an org.kde.StatusNotifierItem of its own on the session bus.
 * QSystemTrayIcon is one too, but it drops the position the panel sends with a click (and under
 * Wayland the app can't ask where the cursor is), so the tray menu had nowhere to open. Plasma
 * calls ContextMenu(x, y) on a right click when the item has no D-Bus menu, Activate(x, y) on a
 * left click; GNOME's AppIndicator SecondaryActivate(x, y) on a middle click and Activate(x, y)
 * on a double click. All carry the click's place on the screen.
 */
class StatusNotifierItem : public QObject {
    Q_OBJECT

public:
    explicit StatusNotifierItem(QObject *parent = nullptr);

    /** Whether a panel shows status notifier items (else the caller keeps QSystemTrayIcon). */
    static bool hostAvailable();
    void show();

    QString toolTip() const { return m_toolTip; }
    void setToolTip(const QString &text);
    void setIcon(const QImage &image);
    /** A desktop notification (org.freedesktop.Notifications). */
    void notify(const QString &title, const QString &text);

    // What the adaptor hands to D-Bus.
    SniPixmaps pixmaps() const { return m_pixmaps; }
    SniToolTip dbusToolTip() const;

signals:
    void activated(QPoint at);
    void contextMenuRequested(QPoint at);

private:
    void registerWithWatcher();

    QString m_service;
    QString m_toolTip;
    SniPixmaps m_pixmaps;
    QDBusServiceWatcher *m_watcher = nullptr;
    bool m_shown = false;
};

class StatusNotifierItemAdaptor : public QDBusAbstractAdaptor {
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.kde.StatusNotifierItem")
    Q_PROPERTY(QString Category READ category)
    Q_PROPERTY(QString Id READ id)
    Q_PROPERTY(QString Title READ title)
    Q_PROPERTY(QString Status READ status)
    Q_PROPERTY(int WindowId READ windowId)
    Q_PROPERTY(QString IconName READ iconName)
    Q_PROPERTY(limcore::SniPixmaps IconPixmap READ iconPixmap)
    Q_PROPERTY(QString OverlayIconName READ emptyName)
    Q_PROPERTY(limcore::SniPixmaps OverlayIconPixmap READ emptyPixmaps)
    Q_PROPERTY(QString AttentionIconName READ emptyName)
    Q_PROPERTY(limcore::SniPixmaps AttentionIconPixmap READ emptyPixmaps)
    Q_PROPERTY(QString AttentionMovieName READ emptyName)
    Q_PROPERTY(limcore::SniToolTip ToolTip READ toolTip)
    Q_PROPERTY(bool ItemIsMenu READ itemIsMenu)
    Q_PROPERTY(QDBusObjectPath Menu READ menu)

public:
    explicit StatusNotifierItemAdaptor(StatusNotifierItem *item);

    QString category() const { return QStringLiteral("ApplicationStatus"); }
    QString id() const { return QStringLiteral("limcore"); }
    QString title() const { return QStringLiteral("LimCore"); }
    QString status() const { return QStringLiteral("Active"); }
    int windowId() const { return 0; }
    QString iconName() const { return {}; }
    SniPixmaps iconPixmap() const { return m_item->pixmaps(); }
    QString emptyName() const { return {}; }
    SniPixmaps emptyPixmaps() const { return {}; }
    SniToolTip toolTip() const { return m_item->dbusToolTip(); }
    bool itemIsMenu() const { return false; }
    // No D-Bus menu: the panel then asks for ContextMenu and LimCore opens its own.
    QDBusObjectPath menu() const { return QDBusObjectPath(QStringLiteral("/NO_DBUSMENU")); }

public slots:
    void Activate(int x, int y);
    void SecondaryActivate(int x, int y);
    void ContextMenu(int x, int y);
    void Scroll(int delta, const QString &orientation);
    void ProvideXdgActivationToken(const QString &token);

signals:
    void NewTitle();
    void NewIcon();
    void NewAttentionIcon();
    void NewOverlayIcon();
    void NewToolTip();
    void NewStatus(const QString &status);

private:
    StatusNotifierItem *m_item;
};

QDBusArgument &operator<<(QDBusArgument &arg, const SniPixmap &pixmap);
const QDBusArgument &operator>>(const QDBusArgument &arg, SniPixmap &pixmap);
QDBusArgument &operator<<(QDBusArgument &arg, const SniToolTip &tip);
const QDBusArgument &operator>>(const QDBusArgument &arg, SniToolTip &tip);

}  // namespace limcore

Q_DECLARE_METATYPE(limcore::SniPixmap)
Q_DECLARE_METATYPE(limcore::SniToolTip)
