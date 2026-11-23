#include "ui/MemeFace.h"

#include <QCache>
#include <QMutex>
#include <QPainter>
#include <QtMath>
#include <cmath>

namespace limcore {

namespace {

// A whole server list measuring shows the same small picture in every row, so frames of small
// emoji are drawn once and kept; steps are 5 ms apart (200 frames a second).
constexpr qreal StepMs = 5;
constexpr int CachedSide = 96;

QImage cachedFrame(bool cool, int step, int side, const meme::Colors &colors)
{
    static QMutex mutex;
    static QCache<QByteArray, QImage> cache(12 * 1024 * 1024);
    QByteArray key = QByteArray::number(cool ? 1 : 0) + ',' + QByteArray::number(step) + ',' + QByteArray::number(side);
    for (const QColor &c : colors) key += ',' + QByteArray::number(c.rgba(), 16);
    const QMutexLocker lock(&mutex);
    if (QImage *known = cache.object(key)) return *known;
    QImage image(side, side, QImage::Format_ARGB32_Premultiplied);
    image.fill(Qt::transparent);
    {
        QPainter painter(&image);
        const qreal t = step * StepMs / (cool ? meme::CoolPeriodMs : meme::ThinkingPeriodMs);
        meme::paint(&painter, cool ? meme::coolFrame(t) : meme::thinkingFrame(t), colors, QRectF(0, 0, side, side));
    }
    cache.insert(key, new QImage(image), image.sizeInBytes());
    return image;
}

}  // namespace

MemeFace::MemeFace(QQuickItem *parent) : QQuickPaintedItem(parent), m_colors(meme::originalColors())
{
    setAntialiasing(true);
    connect(this, &QQuickPaintedItem::textureSizeChanged, this, [this] { update(); });
}

void MemeFace::setCool(bool cool)
{
    if (cool == m_cool) return;
    m_cool = cool;
    emit coolChanged();
    update();
}

void MemeFace::setTime(qreal ms)
{
    if (ms == m_time) return;
    const bool moved = std::floor(ms / StepMs) != std::floor(m_time / StepMs);
    m_time = ms;
    emit timeChanged();
    if (moved) update();
}

void MemeFace::setColors(const QStringList &colors)
{
    if (colors == m_names) return;
    m_names = colors;
    m_colors = meme::originalColors();
    for (int i = 0; i < meme::RoleCount && i < colors.size(); ++i)
        if (const QColor c(colors[i]); c.isValid()) m_colors[i] = c;
    emit colorsChanged();
    update();
}

void MemeFace::paint(QPainter *painter)
{
    const int period = m_cool ? meme::CoolPeriodMs : meme::ThinkingPeriodMs;
    const qint64 steps = qRound64(period / StepMs);
    const int step = int(((qint64(std::floor(m_time / StepMs)) % steps) + steps) % steps);
    const QRectF area(0, 0, width(), height());
    const qreal side = qMin(width(), height());
    const int pixels = qCeil(side * painter->combinedTransform().m11());
    if (pixels <= 0) return;
    if (pixels <= CachedSide) {
        painter->setRenderHint(QPainter::SmoothPixmapTransform);
        painter->drawImage(QRectF(area.center() - QPointF(side, side) / 2, QSizeF(side, side)), cachedFrame(m_cool, step, pixels, m_colors));
        return;
    }
    const qreal t = step / qreal(steps);
    meme::paint(painter, m_cool ? meme::coolFrame(t) : meme::thinkingFrame(t), m_colors, area);
}

}  // namespace limcore
