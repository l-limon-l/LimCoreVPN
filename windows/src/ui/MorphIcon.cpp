#include "ui/MorphIcon.h"

#include <QEasingCurve>
#include <QPainter>
#include <QPainterPath>
#include <QtMath>
#include <algorithm>
#include <cmath>
#include <numeric>

namespace limcore {

namespace {

constexpr int OrbPeriodMs = 4800;
const qreal Tilt = qDegreesToRadians(24.0);
const qreal GoldenAngle = M_PI * (3 - std::sqrt(5.0));
// Compose's spring(dampingRatio = 0.72, stiffness = StiffnessMediumLow).
constexpr qreal Stiffness = 400;
constexpr qreal Damping = 0.72;

QEasingCurve fastOutSlowIn()
{
    QEasingCurve curve(QEasingCurve::BezierSpline);
    curve.addCubicBezierSegment(QPointF(0.4, 0), QPointF(0.2, 1), QPointF(1, 1));
    return curve;
}

/** How far the dots have slid to the equator: 0 on the sphere, 1 in the ring. */
qreal squeeze(qreal phase)
{
    const qreal q = phase < 0.5 ? phase : 1 - phase;
    const qreal x = qBound<qreal>(0, q / 0.44, 1);
    return x * x * (3 - 2 * x);
}

QPainterPath polyline(const QList<QPointF> &points, qreal unit, QPointF origin)
{
    QPainterPath path;
    for (qsizetype k = 0; k < points.size(); ++k) {
        const QPointF p = origin + points[k] * unit;
        if (k == 0) path.moveTo(p);
        else path.lineTo(p);
    }
    return path;
}

}  // namespace

MorphIcon::MorphIcon(QQuickItem *parent) : QQuickPaintedItem(parent)
{
    setAntialiasing(true);
    connect(this, &QQuickPaintedItem::textureSizeChanged, this, [this] { update(); });
    // Every ping indicator invalidates the whole list layer. Share the same
    // 30 Hz cadence as the connection waves instead of redrawing at 60 Hz.
    m_timer.setInterval(33);
    m_timer.setTimerType(Qt::PreciseTimer);
    connect(&m_timer, &QTimer::timeout, this, &MorphIcon::tick);
    rebuildOrb();
}

void MorphIcon::setIcon(const QString &icon)
{
    if (icon == m_icon) return;
    const QList<Stroke> &target = Icons::strokes(icon);
    if (m_icon.isEmpty() || m_plan.isEmpty()) {
        m_plan = MorphPlan::plan(target, target);
        m_progress = 1;
    } else {
        // Start from what is on screen now, even mid-animation.
        QList<Stroke> visible;
        for (const auto &[points, alpha] : m_plan.at(m_progress))
            if (alpha > 0.05) visible << Stroke{points, false};
        m_plan = MorphPlan::plan(visible.isEmpty() ? target : visible, target);
        m_progress = 0;
        m_velocity = 0;
        ensureTicking();
    }
    m_icon = icon;
    m_targets = iconTargets(target, m_base);
    emit iconChanged();
    update();
}

void MorphIcon::setColor(const QColor &color)
{
    if (color == m_color) return;
    m_color = color;
    emit colorChanged();
    update();
}

void MorphIcon::setActive(bool active)
{
    if (active == m_active) return;
    m_active = active;
    m_orbFrom = m_orb;
    m_orbElapsed = 0;
    m_orbDuration = active ? 650 : 550;
    ensureTicking();
    emit activeChanged();
}

void MorphIcon::setIconFraction(qreal f)
{
    if (qFuzzyCompare(f, m_iconFraction)) return;
    m_iconFraction = f;
    emit iconFractionChanged();
    update();
}

void MorphIcon::setDots(int dots)
{
    if (dots == m_dots) return;
    m_dots = dots;
    rebuildOrb();
    emit dotsChanged();
    update();
}

void MorphIcon::setDotScale(qreal s)
{
    if (qFuzzyCompare(s, m_dotScale)) return;
    m_dotScale = s;
    emit dotScaleChanged();
    update();
}

void MorphIcon::setLineWidth(qreal w)
{
    if (qFuzzyCompare(w, m_lineWidth)) return;
    m_lineWidth = w;
    emit lineWidthChanged();
    update();
}

void MorphIcon::rebuildOrb()
{
    m_base = sphere(m_dots);
    m_targets = m_icon.isEmpty() ? QList<QPointF>() : iconTargets(Icons::strokes(m_icon), m_base);
}

void MorphIcon::ensureTicking()
{
    if (m_timer.isActive()) return;
    m_clock.start();
    m_timer.start();
}

void MorphIcon::tick()
{
    const qreal dt = qMin<qreal>(m_clock.restart(), 64);
    bool busy = false;
    // The icon's spring, integrated in small steps.
    if (m_progress != 1 || m_velocity != 0) {
        for (qreal left = dt / 1000; left > 0; left -= 0.004) {
            const qreal h = qMin<qreal>(left, 0.004);
            const qreal accel = -Stiffness * (m_progress - 1) - 2 * Damping * std::sqrt(Stiffness) * m_velocity;
            m_velocity += accel * h;
            m_progress += m_velocity * h;
        }
        if (std::abs(m_progress - 1) < 0.001 && std::abs(m_velocity) < 0.01) {
            m_progress = 1;
            m_velocity = 0;
        } else {
            busy = true;
        }
    }
    // The orb fading in or out, and its turn.
    const qreal target = m_active ? 1 : 0;
    if (m_orb != target) {
        m_orbElapsed += dt;
        const qreal t = qBound<qreal>(0, m_orbElapsed / m_orbDuration, 1);
        static const QEasingCurve ease = fastOutSlowIn();
        m_orb = m_orbFrom + (target - m_orbFrom) * ease.valueForProgress(t);
        if (t >= 1) m_orb = target;
    }
    if (m_active || m_orb > 0) {
        m_phase = std::fmod(m_phase + dt / OrbPeriodMs, 1.0);
        busy = true;
    }
    update();
    if (!busy) m_timer.stop();
}

void MorphIcon::paint(QPainter *painter)
{
    painter->setRenderHint(QPainter::Antialiasing);
    const qreal side = qMin(width(), height());
    const QPointF center(width() / 2, height() / 2);
    const qreal iconSide = side * m_iconFraction;
    const QPointF origin(center.x() - iconSide / 2, center.y() - iconSide / 2);
    const qreal unit = iconSide / 24;
    const qreal strokeWidth = m_lineWidth * unit;
    QPen pen(m_color, strokeWidth, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin);

    if (m_orb <= 0) {
        // At rest: the icon, morphing when it changes.
        for (const auto &[points, alpha] : m_plan.at(m_progress)) {
            if (alpha <= 0.01) continue;
            QColor c = m_color;
            c.setAlphaF(c.alphaF() * alpha);
            pen.setColor(c);
            painter->strokePath(polyline(points, unit, origin), pen);
        }
        return;
    }
    // The crisp icon fades out as its strokes break into dots.
    if (!m_icon.isEmpty() && m_orb < 0.6) {
        const qreal a = (1 - m_orb / 0.6) * (1 - m_orb / 0.6);
        QColor c = m_color;
        c.setAlphaF(c.alphaF() * a);
        pen.setColor(c);
        for (const Stroke &s : Icons::strokes(m_icon)) painter->strokePath(polyline(s.points, unit, origin), pen);
    }
    painter->setPen(Qt::NoPen);
    const qreal radius = side * 0.41;
    for (const Dot &dot : frame(m_base, m_phase)) {
        const qreal orbX = center.x() + dot.x * radius;
        const qreal orbY = center.y() - dot.y * radius;
        const qreal orbDiameter = radius * 0.049 * (1 + 0.785 * dot.depth) * m_dotScale;
        const qreal orbAlpha = 0.9 * (0.49 + 0.45 * dot.depth);
        const bool hasTarget = dot.index < m_targets.size();
        const QPointF from = hasTarget ? origin + m_targets[dot.index] * unit : center;
        const qreal fromDiameter = hasTarget ? strokeWidth : 0;
        const qreal x = from.x() + (orbX - from.x()) * m_orb;
        const qreal y = from.y() + (orbY - from.y()) * m_orb;
        const qreal diameter = fromDiameter + (orbDiameter - fromDiameter) * m_orb;
        const qreal alpha = 1 + (orbAlpha - 1) * m_orb;
        if (diameter <= 0 || alpha <= 0.01) continue;
        QColor c = m_color;
        c.setAlphaF(c.alphaF() * qBound<qreal>(0, alpha, 1));
        painter->setBrush(c);
        painter->drawEllipse(QPointF(x, y), diameter / 2, diameter / 2);
    }
}

QList<QPair<qreal, qreal>> MorphIcon::sphere(int count)
{
    // Dots spread evenly over the sphere (a Fibonacci sphere): latitude, longitude.
    QList<QPair<qreal, qreal>> base;
    for (int i = 0; i < count; ++i) base.append({std::asin(1 - 2 * (i + 0.5) / count), i * GoldenAngle});
    return base;
}

QList<MorphIcon::Dot> MorphIcon::frame(const QList<QPair<qreal, qreal>> &base, qreal phase)
{
    const qreal s = squeeze(phase);
    const qreal turnAngle = 2 * M_PI * phase;
    const qreal ct = std::cos(Tilt), st = std::sin(Tilt);
    QList<Dot> dots;
    dots.reserve(base.size());
    for (int index = 0; index < base.size(); ++index) {
        const qreal lat = base[index].first * (1 - s);
        const qreal lon = base[index].second - turnAngle;
        const qreal x = std::cos(lat) * std::sin(lon);
        const qreal y0 = std::sin(lat);
        const qreal z0 = std::cos(lat) * std::cos(lon);
        // The axis leans away from the viewer, so the ring is seen slightly from below.
        dots.append({x, y0 * ct + z0 * st, -y0 * st + z0 * ct, index});
    }
    // Far ones first so near ones are drawn on top.
    std::sort(dots.begin(), dots.end(), [](const Dot &a, const Dot &b) { return a.depth < b.depth; });
    return dots;
}

QList<QPointF> MorphIcon::iconTargets(const QList<Stroke> &strokes, const QList<QPair<qreal, qreal>> &base)
{
    // Points spread evenly along the icon's strokes, one per dot, paired by angle around the center.
    QList<QPair<QPointF, QPointF>> segments;
    QList<qreal> lengths;
    qreal total = 0;
    for (const Stroke &s : strokes)
        for (qsizetype k = 1; k < s.points.size(); ++k) {
            segments.append({s.points[k - 1], s.points[k]});
            const qreal l = std::hypot(s.points[k].x() - s.points[k - 1].x(), s.points[k].y() - s.points[k - 1].y());
            lengths << l;
            total += l;
        }
    if (strokes.isEmpty() || base.isEmpty()) return {};
    QList<QPointF> points;
    for (int k = 0; k < base.size(); ++k) {
        if (total <= 0) {
            points << strokes.first().points.first();
            continue;
        }
        qreal d = total * k / base.size();
        qsizetype i = 0;
        while (i < lengths.size() - 1 && d > lengths[i]) d -= lengths[i++];
        const auto &[a, b] = segments[i];
        const qreal f = lengths[i] == 0 ? 0 : d / lengths[i];
        points << a + (b - a) * f;
    }
    QList<Dot> rest = frame(base, 0);
    std::sort(rest.begin(), rest.end(), [](const Dot &a, const Dot &b) { return a.index < b.index; });
    QList<int> dotOrder(rest.size()), pointOrder(points.size());
    std::iota(dotOrder.begin(), dotOrder.end(), 0);
    std::iota(pointOrder.begin(), pointOrder.end(), 0);
    std::sort(dotOrder.begin(), dotOrder.end(), [&](int a, int b) { return std::atan2(-rest[a].y, rest[a].x) < std::atan2(-rest[b].y, rest[b].x); });
    std::sort(pointOrder.begin(), pointOrder.end(), [&](int a, int b) {
        return std::atan2(points[a].y() - 12, points[a].x() - 12) < std::atan2(points[b].y() - 12, points[b].x() - 12);
    });
    QList<QPointF> result(base.size());
    for (int rank = 0; rank < dotOrder.size(); ++rank) result[dotOrder[rank]] = points[pointOrder[rank]];
    return result;
}

}  // namespace limcore
