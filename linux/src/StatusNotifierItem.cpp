#include "StatusNotifierItem.h"

#include <QCoreApplication>
#include <QDBusConnection>
#include <QDBusConnectionInterface>
#include <QDBusMessage>
#include <QDBusMetaType>
#include <QDBusServiceWatcher>
#include <QDBusVariant>
#include <QtEndian>

namespace limcore {

namespace {
const QString kWatcher = QStringLiteral("org.kde.StatusNotifierWatcher");
const QString kWatcherPath = QStringLiteral("/StatusNotifierWatcher");
const QString kItemPath = QStringLiteral("/StatusNotifierItem");
const QString kItemInterface = QStringLiteral("org.kde.StatusNotifierItem");

/** Sends one of the item's change signals (the adaptor's own signals would need an object to emit from). */
void announce(const QString &signal, const QVariantList &args = {})
{
    QDBusMessage message = QDBusMessage::createSignal(kItemPath, kItemInterface, signal);
    message.setArguments(args);
    QDBusConnection::sessionBus().send(message);
}
}  // namespace

QDBusArgument &operator<<(QDBusArgument &arg, const SniPixmap &pixmap)
{
    arg.beginStructure();
    arg << pixmap.width << pixmap.height << pixmap.data;
    arg.endStructure();
    return arg;
}

const QDBusArgument &operator>>(const QDBusArgument &arg, SniPixmap &pixmap)
{
    arg.beginStructure();
    arg >> pixmap.width >> pixmap.height >> pixmap.data;
    arg.endStructure();
    return arg;
}

QDBusArgument &operator<<(QDBusArgument &arg, const SniToolTip &tip)
{
    arg.beginStructure();
    arg << tip.iconName << tip.icon << tip.title << tip.text;
    arg.endStructure();
    return arg;
}

const QDBusArgument &operator>>(const QDBusArgument &arg, SniToolTip &tip)
{
    arg.beginStructure();
    arg >> tip.iconName >> tip.icon >> tip.title >> tip.text;
    arg.endStructure();
    return arg;
}

StatusNotifierItem::StatusNotifierItem(QObject *parent) : QObject(parent)
{
    qDBusRegisterMetaType<SniPixmap>();
    qDBusRegisterMetaType<SniPixmaps>();
    qDBusRegisterMetaType<SniToolTip>();
    new StatusNotifierItemAdaptor(this);
    m_service = QStringLiteral("org.kde.StatusNotifierItem-%1-1").arg(QCoreApplication::applicationPid());
}

bool StatusNotifierItem::hostAvailable()
{
    QDBusConnection bus = QDBusConnection::sessionBus();
    if (!bus.isConnected() || !bus.interface()->isServiceRegistered(kWatcher)) return false;
    QDBusMessage call = QDBusMessage::createMethodCall(kWatcher, kWatcherPath,
        QStringLiteral("org.freedesktop.DBus.Properties"), QStringLiteral("Get"));
    call.setArguments({kWatcher, QStringLiteral("IsStatusNotifierHostRegistered")});
    const QDBusMessage reply = bus.call(call, QDBus::Block, 2000);
    return reply.type() == QDBusMessage::ReplyMessage && !reply.arguments().isEmpty()
        && reply.arguments().first().value<QDBusVariant>().variant().toBool();
}

void StatusNotifierItem::show()
{
    if (m_shown) return;
    m_shown = true;
    QDBusConnection bus = QDBusConnection::sessionBus();
    bus.registerService(m_service);
    bus.registerObject(kItemPath, this, QDBusConnection::ExportAdaptors);
    registerWithWatcher();
    // The panel restarted (plasmashell, GNOME Shell): the new watcher doesn't know the item yet.
    m_watcher = new QDBusServiceWatcher(kWatcher, bus, QDBusServiceWatcher::WatchForRegistration, this);
    connect(m_watcher, &QDBusServiceWatcher::serviceRegistered, this, &StatusNotifierItem::registerWithWatcher);
}

void StatusNotifierItem::registerWithWatcher()
{
    QDBusMessage call = QDBusMessage::createMethodCall(kWatcher, kWatcherPath, kWatcher,
        QStringLiteral("RegisterStatusNotifierItem"));
    call.setArguments({m_service});
    QDBusConnection::sessionBus().asyncCall(call);
}

void StatusNotifierItem::setToolTip(const QString &text)
{
    if (text == m_toolTip) return;
    m_toolTip = text;
    if (m_shown) announce(QStringLiteral("NewToolTip"));
}

void StatusNotifierItem::setIcon(const QImage &image)
{
    m_pixmaps.clear();
    // A few sizes, so the panel needn't scale a big picture down itself.
    for (const int size : {16, 22, 24, 32, 48, 64}) {
        const QImage scaled = image.scaled(size, size, Qt::KeepAspectRatio, Qt::SmoothTransformation)
                                  .convertToFormat(QImage::Format_ARGB32);
        SniPixmap pixmap{scaled.width(), scaled.height(), {}};
        pixmap.data.resize(qsizetype(scaled.width()) * scaled.height() * 4);
        auto *out = reinterpret_cast<quint32 *>(pixmap.data.data());
        for (int y = 0; y < scaled.height(); ++y) {
            const auto *line = reinterpret_cast<const quint32 *>(scaled.constScanLine(y));
            for (int x = 0; x < scaled.width(); ++x) *out++ = qToBigEndian(line[x]);
        }
        m_pixmaps.append(pixmap);
    }
    if (m_shown) announce(QStringLiteral("NewIcon"));
}

SniToolTip StatusNotifierItem::dbusToolTip() const
{
    // Plasma shows the title in bold and the text under it: the first line is the title.
    const qsizetype newline = m_toolTip.indexOf(QLatin1Char('\n'));
    if (newline < 0) return {QString(), {}, m_toolTip, QString()};
    return {QString(), {}, m_toolTip.left(newline), m_toolTip.mid(newline + 1)};
}

void StatusNotifierItem::notify(const QString &title, const QString &text)
{
    QDBusMessage call = QDBusMessage::createMethodCall(QStringLiteral("org.freedesktop.Notifications"),
        QStringLiteral("/org/freedesktop/Notifications"), QStringLiteral("org.freedesktop.Notifications"),
        QStringLiteral("Notify"));
    call.setArguments({QStringLiteral("LimCore"), 0u, QStringLiteral("limcore"), title, text, QStringList(),
                       QVariantMap{{QStringLiteral("desktop-entry"), QStringLiteral("limcore")}}, -1});
    QDBusConnection::sessionBus().asyncCall(call);
}

StatusNotifierItemAdaptor::StatusNotifierItemAdaptor(StatusNotifierItem *item)
    : QDBusAbstractAdaptor(item), m_item(item)
{
}

void StatusNotifierItemAdaptor::Activate(int x, int y) { emit m_item->activated({x, y}); }
// The middle button: the menu too. GNOME's AppIndicator never asks for ContextMenu (a right
// click there only opens a D-Bus menu), its middle click is the one that says where it was.
void StatusNotifierItemAdaptor::SecondaryActivate(int x, int y) { emit m_item->contextMenuRequested({x, y}); }
void StatusNotifierItemAdaptor::ContextMenu(int x, int y) { emit m_item->contextMenuRequested({x, y}); }
void StatusNotifierItemAdaptor::Scroll(int, const QString &) {}
void StatusNotifierItemAdaptor::ProvideXdgActivationToken(const QString &token)
{
    // Wayland's permission to take the focus: the window raised next uses it.
    qputenv("XDG_ACTIVATION_TOKEN", token.toUtf8());
}

}  // namespace limcore
