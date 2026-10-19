#include "app/Tray.h"

#include "ui/Icons.h"

#include <QCursor>
#include <QGuiApplication>
#include <QPainter>
#include <QPainterPath>
#include <QScreen>
#include <QTimer>
#include <QSvgRenderer>

#ifdef Q_OS_LINUX
#include "StatusNotifierItem.h"
#endif

namespace limcore {

Tray::Tray(QObject *parent) : QObject(parent)
{
#ifdef Q_OS_LINUX
    // Panels with status notifier items: LimCore's own one gets where the icon was clicked,
    // which QSystemTrayIcon keeps to itself. Plasma opens the menu on a right click; GNOME's
    // AppIndicator lets a right click open only a D-Bus menu, so there it's the middle button.
    // Without such a panel (an XEmbed tray) QSystemTrayIcon stays.
    if (StatusNotifierItem::hostAvailable()) {
        m_item = new StatusNotifierItem(this);
        m_item->setIcon(shield(false, 64));
        m_item->setToolTip(m_tooltip);
        connect(m_item, &StatusNotifierItem::activated, this, [this](QPoint) { emit openRequested(); });
        connect(m_item, &StatusNotifierItem::contextMenuRequested, this, [this](QPoint at) {
            m_clickedAt = at;
            emit menuRequested(cursor());
        });
        m_item->show();
    }
#endif
    if (!m_item) {
        applyIcon();
        m_icon.setToolTip(m_tooltip);
        connect(&m_icon, &QSystemTrayIcon::activated, this, [this](QSystemTrayIcon::ActivationReason reason) {
            if (reason == QSystemTrayIcon::Context) emit menuRequested(cursor());
            else if (reason == QSystemTrayIcon::Trigger || reason == QSystemTrayIcon::DoubleClick) emit openRequested();
        });
        m_icon.show();
    }
    // LIMCORE_DEBUG_TRAY_MENU=1: open the menu at the screen's bottom-right corner on start, to
    // check it without clicking the taskbar.
    if (qEnvironmentVariable("LIMCORE_DEBUG_TRAY_MENU") == QLatin1String("1"))
        QTimer::singleShot(1500, this, [this] { emit menuRequested(cursor()); });
}

QImage Tray::shield(bool connected, int size)
{
    // Lucide's shield (24×24 units), filled: green while connected, white (with a dark rim so it
    // shows on a light taskbar too) while not.
    QPainterPath path;
    for (const QString &svg : Icons::paths().value(QStringLiteral("Shield"))) {
        for (const auto &contour : Icons::contours(svg)) {
            if (contour.isEmpty()) continue;
            path.moveTo(contour.first());
            for (qsizetype i = 1; i < contour.size(); ++i) path.lineTo(contour[i]);
            path.closeSubpath();
        }
    }
    QImage image(size, size, QImage::Format_ARGB32_Premultiplied);
    image.fill(Qt::transparent);
    QPainter p(&image);
    p.setRenderHint(QPainter::Antialiasing);
    // The shape spans x 4…20, y 2…22: scaled to fill the icon with a small margin.
    const qreal scale = size / 21.0;
    p.translate(size / 2.0, size / 2.0);
    p.scale(scale, scale);
    p.translate(-12, -12);
    const QColor fill = connected ? QColor(0x22, 0xc5, 0x5e) : QColor(0xff, 0xff, 0xff);
    const QColor rim = connected ? QColor(0x15, 0x80, 0x3d) : QColor(0, 0, 0, 150);
    p.setPen(QPen(rim, 1.6, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin));
    p.setBrush(fill);
    p.drawPath(path);
    return image;
}

void Tray::setConnected(bool connected)
{
    if (connected == m_connected) return;
    m_connected = connected;
    applyIcon();
    emit connectedChanged();
}

void Tray::setMemeFace(bool enabled)
{
    if (m_memeFace == enabled) return;
    m_memeFace = enabled;
    applyIcon();
    emit memeFaceChanged();
}

QImage Tray::iconImage(int size) const
{
    if (!m_memeFace) return shield(m_connected, size);
    QImage image(size, size, QImage::Format_ARGB32_Premultiplied);
    image.fill(Qt::transparent);
    QPainter painter(&image);
    QSvgRenderer face(QStringLiteral(":/qt/qml/LimCore/resources/memes/smirk.svg"));
    face.render(&painter);
    painter.setCompositionMode(QPainter::CompositionMode_SourceIn);
    painter.fillRect(image.rect(), m_connected ? QColor(0x22, 0xc5, 0x5e) : QColor(Qt::white));
    return image;
}

void Tray::applyIcon()
{
#ifdef Q_OS_LINUX
    if (m_item) return m_item->setIcon(iconImage(64));
#endif
    QIcon icon;
    for (int size : {16, 20, 24, 32, 40, 48, 64}) icon.addPixmap(QPixmap::fromImage(iconImage(size)));
    m_icon.setIcon(icon);
}

void Tray::setTooltip(const QString &tooltip)
{
    if (tooltip == m_tooltip) return;
    m_tooltip = tooltip;
#ifdef Q_OS_LINUX
    if (m_item) m_item->setToolTip(tooltip);
    else
#endif
        m_icon.setToolTip(tooltip);
    emit tooltipChanged();
}

void Tray::notify(const QString &title, const QString &text)
{
#ifdef Q_OS_LINUX
    if (m_item) return m_item->notify(title, text);
#endif
    m_icon.showMessage(title, text, QSystemTrayIcon::Information);
}

QPoint Tray::cursor() const
{
    if (qEnvironmentVariable("LIMCORE_DEBUG_TRAY_MENU") == QLatin1String("1")) {
        const QRect r = QGuiApplication::primaryScreen()->geometry();
        return {r.right() - 120, r.bottom() - 10};
    }
#ifdef Q_OS_LINUX
    // The panel said where its icon was clicked.
    if (!m_clickedAt.isNull()) return m_clickedAt;
    // An X11 session: the cursor is still over the icon that was just clicked. Under Wayland
    // (XWayland included) the cursor is unknown outside the app's own windows: the tray sits in
    // the panel's right end, so the menu opens over that corner.
    if (qEnvironmentVariable("XDG_SESSION_TYPE") != QLatin1String("wayland") && qEnvironmentVariableIsEmpty("WAYLAND_DISPLAY"))
        return QCursor::pos();
    QScreen *screen = QGuiApplication::primaryScreen();
    const QRect area = workArea(screen->geometry().center());
    const QRect full = screen->geometry();
    const bool panelOnTop = area.top() > full.top();
    return {area.right() - 8, panelOnTop ? area.top() + 8 : area.bottom()};
#else
    return QCursor::pos();
#endif
}

QRect Tray::workArea(QPoint at) const
{
    QScreen *screen = QGuiApplication::screenAt(at);
    if (!screen) screen = QGuiApplication::primaryScreen();
#ifdef Q_OS_LINUX
    // Wayland panels reserve no space Qt can see: the bottom panel's height is kept free.
    if (screen->availableGeometry() == screen->geometry()) return screen->geometry().adjusted(0, 0, 0, -48);
#endif
    return screen->availableGeometry();
}

void Tray::setGeometry(QWindow *window, const QRect &rect) const
{
#ifdef Q_OS_LINUX
    // The window manager may have moved it without Qt knowing yet: always asked again.
    if (window) window->setGeometry(rect);
#else
    if (window && window->geometry() != rect) window->setGeometry(rect);
#endif
}

}  // namespace limcore
