#include "ui/FlagIcon.h"

#include <QFile>
#include <QHash>
#include <QPainter>
#include <QPainterPath>
#include <QSvgRenderer>
#include <memory>

namespace limcore {

namespace {

QString pathOf(const QString &code) { return QStringLiteral(":/qt/qml/LimCore/resources/flags/") + code + QStringLiteral(".svg"); }

/** One renderer per flag, shared by every item that shows it. */
QSvgRenderer *rendererFor(const QString &code)
{
    static QHash<QString, std::shared_ptr<QSvgRenderer>> cache;
    auto it = cache.find(code);
    if (it == cache.end()) {
        auto renderer = std::make_shared<QSvgRenderer>(pathOf(code));
        it = cache.insert(code, renderer->isValid() ? renderer : nullptr);
    }
    return it->get();
}

}  // namespace

FlagIcon::FlagIcon(QQuickItem *parent) : QQuickPaintedItem(parent)
{
    setAntialiasing(true);
    connect(this, &QQuickPaintedItem::textureSizeChanged, this, [this] { update(); });
}

void FlagIcon::setCode(const QString &code)
{
    const QString lower = code.toLower();
    if (lower == m_code) return;
    m_code = lower;
    m_valid = lower.size() == 2 && QFile::exists(pathOf(lower));
    emit codeChanged();
    update();
}

void FlagIcon::paint(QPainter *painter)
{
    if (!m_valid) return;
    QSvgRenderer *renderer = rendererFor(m_code);
    if (!renderer) return;
    painter->setRenderHint(QPainter::Antialiasing);
    const qreal side = qMin(width(), height());
    const QRectF circle((width() - side) / 2, (height() - side) / 2, side, side);
    QPainterPath clip;
    clip.addEllipse(circle);
    painter->setClipPath(clip);
    renderer->render(painter, circle);
    painter->setClipping(false);
    // A hairline edge, so white flags stand out on light backgrounds.
    painter->setPen(QPen(QColor(0, 0, 0, 64), 0.5));
    painter->setBrush(Qt::NoBrush);
    painter->drawEllipse(circle.adjusted(0.25, 0.25, -0.25, -0.25));
}

}  // namespace limcore
