#include "app/Tray.h"

#include <QCursor>
#include <QGuiApplication>
#include <QScreen>
#include <QTimer>

namespace limcore {

Tray::Tray(QObject *parent) : QObject(parent)
{
    m_icon.setIcon(QIcon(QStringLiteral(":/qt/qml/LimCore/resources/limcore.png")));
    m_icon.setToolTip(QStringLiteral("LimCore"));
    connect(&m_icon, &QSystemTrayIcon::activated, this, [this](QSystemTrayIcon::ActivationReason reason) {
        if (reason == QSystemTrayIcon::Context) emit menuRequested(QCursor::pos());
        else if (reason == QSystemTrayIcon::Trigger || reason == QSystemTrayIcon::DoubleClick) emit openRequested();
    });
    m_icon.show();
    // LIMCORE_DEBUG_TRAY_MENU=1: open the menu at the screen's bottom-right corner on start, to
    // check it without clicking the taskbar.
    if (qEnvironmentVariable("LIMCORE_DEBUG_TRAY_MENU") == QLatin1String("1"))
        QTimer::singleShot(1500, this, [this] { emit menuRequested(cursor()); });
}

void Tray::setTooltip(const QString &tooltip)
{
    if (tooltip == m_icon.toolTip()) return;
    m_icon.setToolTip(tooltip);
    emit tooltipChanged();
}

void Tray::notify(const QString &title, const QString &text) { m_icon.showMessage(title, text, QSystemTrayIcon::Information); }

QPoint Tray::cursor() const
{
    if (qEnvironmentVariable("LIMCORE_DEBUG_TRAY_MENU") == QLatin1String("1")) {
        const QRect r = QGuiApplication::primaryScreen()->geometry();
        return {r.right() - 120, r.bottom() - 10};
    }
    return QCursor::pos();
}

QRect Tray::workArea(QPoint at) const
{
    QScreen *screen = QGuiApplication::screenAt(at);
    if (!screen) screen = QGuiApplication::primaryScreen();
    return screen->availableGeometry();
}

void Tray::setGeometry(QWindow *window, const QRect &rect) const
{
    if (window && window->geometry() != rect) window->setGeometry(rect);
}

}  // namespace limcore
