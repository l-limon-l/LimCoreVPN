#include "ui/Icons.h"

#include <QPainterPath>
#include <QtMath>
#include <algorithm>
#include <cmath>
#include <limits>

namespace limcore {

namespace {

constexpr qreal Center = 12;

/** Reads SVG path data: commands and the numbers after them (with SVG's packed number syntax). */
class PathReader {
public:
    explicit PathReader(const QString &d) : m_d(d) {}

    bool atEnd()
    {
        skip();
        return m_i >= m_d.size();
    }
    bool nextIsCommand()
    {
        skip();
        return m_i < m_d.size() && m_d[m_i].isLetter();
    }
    QChar command() { return m_d[m_i++]; }
    qreal number()
    {
        skip();
        const qsizetype start = m_i;
        if (m_i < m_d.size() && (m_d[m_i] == QLatin1Char('-') || m_d[m_i] == QLatin1Char('+'))) ++m_i;
        bool dot = false, exp = false;
        while (m_i < m_d.size()) {
            const QChar c = m_d[m_i];
            if (c.isDigit()) {
                ++m_i;
            } else if (c == QLatin1Char('.') && !dot && !exp) {
                dot = true;
                ++m_i;
            } else if ((c == QLatin1Char('e') || c == QLatin1Char('E')) && !exp) {
                exp = true;
                ++m_i;
                if (m_i < m_d.size() && (m_d[m_i] == QLatin1Char('-') || m_d[m_i] == QLatin1Char('+'))) ++m_i;
            } else {
                break;
            }
        }
        return m_d.mid(start, m_i - start).toDouble();
    }
    /** Arc flags may be written without separators ("a1 1 0 1012 0"). */
    bool flag()
    {
        skip();
        return m_d[m_i++] == QLatin1Char('1');
    }

private:
    void skip()
    {
        while (m_i < m_d.size() && (m_d[m_i].isSpace() || m_d[m_i] == QLatin1Char(','))) ++m_i;
    }
    const QString &m_d;
    qsizetype m_i = 0;
};

/** An SVG elliptical arc as cubic Béziers (endpoint parameterization, SVG 1.1 F.6). */
void arcTo(QPainterPath &path, QPointF from, qreal rx, qreal ry, qreal angle, bool large, bool sweep, QPointF to)
{
    if (from == to) return;
    rx = std::abs(rx);
    ry = std::abs(ry);
    if (rx == 0 || ry == 0) {
        path.lineTo(to);
        return;
    }
    const qreal phi = qDegreesToRadians(angle);
    const qreal cp = std::cos(phi), sp = std::sin(phi);
    const qreal dx = (from.x() - to.x()) / 2, dy = (from.y() - to.y()) / 2;
    const qreal x1 = cp * dx + sp * dy, y1 = -sp * dx + cp * dy;
    const qreal lambda = x1 * x1 / (rx * rx) + y1 * y1 / (ry * ry);
    if (lambda > 1) {
        rx *= std::sqrt(lambda);
        ry *= std::sqrt(lambda);
    }
    const qreal num = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1;
    const qreal den = rx * rx * y1 * y1 + ry * ry * x1 * x1;
    qreal coef = std::sqrt(std::max<qreal>(0, num / den));
    if (large == sweep) coef = -coef;
    const qreal cx1 = coef * rx * y1 / ry, cy1 = -coef * ry * x1 / rx;
    const qreal cx = cp * cx1 - sp * cy1 + (from.x() + to.x()) / 2;
    const qreal cy = sp * cx1 + cp * cy1 + (from.y() + to.y()) / 2;
    auto angleOf = [](qreal ux, qreal uy, qreal vx, qreal vy) { return std::atan2(ux * vy - uy * vx, ux * vx + uy * vy); };
    const qreal theta = angleOf(1, 0, (x1 - cx1) / rx, (y1 - cy1) / ry);
    qreal delta = angleOf((x1 - cx1) / rx, (y1 - cy1) / ry, (-x1 - cx1) / rx, (-y1 - cy1) / ry);
    if (!sweep && delta > 0) delta -= 2 * M_PI;
    if (sweep && delta < 0) delta += 2 * M_PI;
    const int segments = int(std::ceil(std::abs(delta) / (M_PI / 2) - 1e-9));
    const qreal step = delta / segments;
    const qreal k = 4.0 / 3.0 * std::tan(step / 4);
    auto point = [&](qreal t) { return QPointF(cx + rx * std::cos(t) * cp - ry * std::sin(t) * sp, cy + rx * std::cos(t) * sp + ry * std::sin(t) * cp); };
    auto derivative = [&](qreal t) { return QPointF(-rx * std::sin(t) * cp - ry * std::cos(t) * sp, -rx * std::sin(t) * sp + ry * std::cos(t) * cp); };
    qreal t = theta;
    for (int i = 0; i < segments; ++i) {
        const qreal t2 = t + step;
        const QPointF p1 = point(t), p2 = point(t2);
        path.cubicTo(p1 + k * derivative(t), p2 - k * derivative(t2), i == segments - 1 ? to : p2);
        t = t2;
    }
}

/** Every contour of the path data as its own QPainterPath. */
QList<QPair<QPainterPath, bool>> parse(const QString &d)
{
    QList<QPair<QPainterPath, bool>> result;
    QPainterPath path;
    bool closed = false;
    QPointF current, start, lastControl;
    QChar lastCommand;
    PathReader r(d);
    auto flush = [&] {
        if (!path.isEmpty()) result.append({path, closed});
        path = QPainterPath();
        closed = false;
    };
    QChar cmd;
    while (!r.atEnd()) {
        if (r.nextIsCommand()) cmd = r.command();
        const bool rel = cmd.isLower();
        const QPointF base = rel ? current : QPointF();
        switch (cmd.toUpper().unicode()) {
        case 'M': {
            flush();
            const qreal x = r.number(), y = r.number();
            current = start = base + QPointF(x, y);
            path.moveTo(current);
            // Further pairs after M are line-tos.
            cmd = rel ? QLatin1Char('l') : QLatin1Char('L');
            lastCommand = QLatin1Char('M');
            continue;
        }
        case 'L': {
            const qreal x = r.number(), y = r.number();
            current = base + QPointF(x, y);
            path.lineTo(current);
            break;
        }
        case 'H': {
            const qreal x = r.number();
            current.setX(rel ? current.x() + x : x);
            path.lineTo(current);
            break;
        }
        case 'V': {
            const qreal y = r.number();
            current.setY(rel ? current.y() + y : y);
            path.lineTo(current);
            break;
        }
        case 'C': {
            const qreal x1 = r.number(), y1 = r.number(), x2 = r.number(), y2 = r.number(), x = r.number(), y = r.number();
            const QPointF c1 = base + QPointF(x1, y1), c2 = base + QPointF(x2, y2);
            current = base + QPointF(x, y);
            path.cubicTo(c1, c2, current);
            lastControl = c2;
            lastCommand = QLatin1Char('C');
            continue;
        }
        case 'S': {
            const qreal x2 = r.number(), y2 = r.number(), x = r.number(), y = r.number();
            const QPointF c1 = lastCommand == QLatin1Char('C') ? 2 * current - lastControl : current;
            const QPointF c2 = base + QPointF(x2, y2);
            current = base + QPointF(x, y);
            path.cubicTo(c1, c2, current);
            lastControl = c2;
            lastCommand = QLatin1Char('C');
            continue;
        }
        case 'Q': {
            const qreal x1 = r.number(), y1 = r.number(), x = r.number(), y = r.number();
            const QPointF c = base + QPointF(x1, y1);
            current = base + QPointF(x, y);
            path.quadTo(c, current);
            lastControl = c;
            lastCommand = QLatin1Char('Q');
            continue;
        }
        case 'T': {
            const qreal x = r.number(), y = r.number();
            const QPointF c = lastCommand == QLatin1Char('Q') ? 2 * current - lastControl : current;
            current = base + QPointF(x, y);
            path.quadTo(c, current);
            lastControl = c;
            lastCommand = QLatin1Char('Q');
            continue;
        }
        case 'A': {
            const qreal rx = r.number(), ry = r.number(), angle = r.number();
            const bool large = r.flag(), sweep = r.flag();
            const qreal x = r.number(), y = r.number();
            const QPointF to = base + QPointF(x, y);
            arcTo(path, current, rx, ry, angle, large, sweep, to);
            current = to;
            break;
        }
        case 'Z':
            path.closeSubpath();
            closed = true;
            current = start;
            break;
        default:
            return result;  // malformed
        }
        lastCommand = cmd.toUpper();
    }
    flush();
    return result;
}

qreal distance(const QList<QPointF> &a, const QList<QPointF> &b)
{
    qreal sum = 0;
    for (qsizetype k = 0; k < a.size(); ++k) sum += std::hypot(a[k].x() - b[k].x(), a[k].y() - b[k].y());
    return sum / a.size();
}

qreal angleBetween(const QList<QPointF> &a, const QList<QPointF> &b)
{
    qreal cross = 0, dot = 0;
    for (qsizetype k = 0; k < a.size(); ++k) {
        const qreal ax = a[k].x() - Center, ay = a[k].y() - Center, bx = b[k].x() - Center, by = b[k].y() - Center;
        cross += ax * by - ay * bx;
        dot += ax * bx + ay * by;
    }
    return std::atan2(cross, dot);
}

QList<QPointF> turn(const QList<QPointF> &points, qreal angle)
{
    const qreal c = std::cos(angle), s = std::sin(angle);
    QList<QPointF> result;
    result.reserve(points.size());
    for (const QPointF &p : points) {
        const qreal dx = p.x() - Center, dy = p.y() - Center;
        result << QPointF(Center + dx * c - dy * s, Center + dx * s + dy * c);
    }
    return result;
}

qreal turnedDistance(const QList<QPointF> &a, const QList<QPointF> &b) { return distance(turn(a, angleBetween(a, b)), b); }

/** [b] reversed and/or (if closed) started elsewhere so its points follow [a]'s. */
Stroke align(const Stroke &a, const Stroke &b)
{
    QList<QList<QPointF>> candidates{b.points};
    QList<QPointF> reversed = b.points;
    std::reverse(reversed.begin(), reversed.end());
    candidates << reversed;
    if (b.closed) {
        const QList<QPointF> ring = b.points.mid(0, b.points.size() - 1);
        for (qsizetype shift = 1; shift < ring.size(); shift += 2) {
            QList<QPointF> rotated = ring.mid(shift) + ring.mid(0, shift);
            QList<QPointF> back = rotated;
            std::reverse(back.begin(), back.end());
            rotated << rotated.first();
            back << back.first();
            candidates << rotated << back;
        }
    }
    const QList<QPointF> *best = nullptr;
    qreal bestScore = std::numeric_limits<qreal>::max();
    for (const auto &c : candidates) {
        // A candidate is good if it's close as it is or once turned around the center.
        const qreal score = std::min(distance(a.points, c), turnedDistance(a.points, c));
        if (score < bestScore) {
            bestScore = score;
            best = &c;
        }
    }
    return {*best, b.closed};
}

qreal cost(const Stroke &a, const Stroke &b) { return distance(a.points, align(a, b).points); }

/** The turn around the center that best maps [from] onto [to], if it explains most of the difference. */
qreal bestRotation(const QList<Stroke> &from, const QList<Stroke> &to)
{
    QList<QPointF> a, b;
    for (const auto &s : from) a += s.points;
    for (const auto &s : to) b += s.points;
    if (a.isEmpty()) return 0;
    const qreal angle = angleBetween(a, b);
    if (std::abs(angle) < 0.2) return 0;
    return distance(turn(a, angle), b) < distance(a, b) * 0.35 ? angle : 0;
}

}  // namespace

QPointF Stroke::centroid() const
{
    QPointF sum;
    for (const QPointF &p : points) sum += p;
    return points.isEmpty() ? QPointF(Center, Center) : sum / qreal(points.size());
}

bool Stroke::isPoint() const
{
    for (const QPointF &p : points)
        if (p != points.first()) return false;
    return true;
}

namespace Icons {

QList<QList<QPointF>> contours(const QString &svgPath, QList<bool> *closed)
{
    QList<QList<QPointF>> result;
    for (const auto &[path, isClosed] : parse(svgPath)) {
        QList<QPointF> points;
        for (const QPolygonF &poly : path.toSubpathPolygons()) points += poly;
        result << points;
        if (closed) *closed << isClosed;
    }
    return result;
}

const QList<Stroke> &strokes(const QString &name)
{
    static QHash<QString, QList<Stroke>> cache;
    auto it = cache.find(name);
    if (it != cache.end()) return *it;
    QList<Stroke> result;
    for (const QString &d : paths().value(name)) {
        for (const auto &[path, closed] : parse(d)) {
            const qreal length = path.length();
            Stroke stroke;
            stroke.closed = closed;
            for (int k = 0; k < MorphPlan::Points; ++k)
                stroke.points << (length > 0 ? path.pointAtPercent(path.percentAtLength(length * k / (MorphPlan::Points - 1))) : path.currentPosition());
            result << stroke;
        }
    }
    return *cache.insert(name, result);
}

}  // namespace Icons

MorphPlan::MorphPlan(QList<Stroke> from, QList<Stroke> to, qreal rotation)
    : m_from(std::move(from)), m_to(std::move(to)), m_rotation(rotation)
{
    for (const Stroke &s : m_from) m_fullyTurned << turn(s.points, m_rotation);
}

Stroke MorphPlan::point(QPointF p) { return {QList<QPointF>(Points, p), false}; }

MorphPlan MorphPlan::plan(const QList<Stroke> &a, const QList<Stroke> &b)
{
    QList<qsizetype> remainingB;
    for (qsizetype j = 0; j < b.size(); ++j) remainingB << j;
    // Greedy matching by distance; strokes without a partner collapse to a point.
    QList<qsizetype> order;
    QList<qreal> bestCost;
    for (qsizetype i = 0; i < a.size(); ++i) {
        order << i;
        qreal best = 0;
        bool any = false;
        for (qsizetype j : remainingB) {
            const qreal c = cost(a[i], b[j]);
            if (!any || c < best) best = c;
            any = true;
        }
        bestCost << best;
    }
    std::stable_sort(order.begin(), order.end(), [&](qsizetype x, qsizetype y) { return bestCost[x] < bestCost[y]; });
    QHash<qsizetype, qsizetype> matched;
    for (qsizetype i : order) {
        if (remainingB.isEmpty()) break;
        qsizetype bestJ = remainingB.first();
        qreal best = std::numeric_limits<qreal>::max();
        for (qsizetype j : remainingB) {
            const qreal c = cost(a[i], b[j]);
            if (c < best) {
                best = c;
                bestJ = j;
            }
        }
        matched.insert(i, bestJ);
        remainingB.removeOne(bestJ);
    }
    QList<Stroke> from, to;
    for (qsizetype i = 0; i < a.size(); ++i) {
        from << a[i];
        to << (matched.contains(i) ? align(a[i], b[matched.value(i)]) : point(a[i].centroid()));
    }
    for (qsizetype j : remainingB) {
        from << point(b[j].centroid());
        to << b[j];
    }
    const qreal rotation = bestRotation(from, to);
    return MorphPlan(from, to, rotation);
}

QList<QPair<QList<QPointF>, qreal>> MorphPlan::at(qreal t) const
{
    const qreal angle = m_rotation * t;
    const qreal c = std::cos(angle), s = std::sin(angle);
    QList<QPair<QList<QPointF>, qreal>> result;
    result.reserve(m_from.size());
    for (qsizetype i = 0; i < m_from.size(); ++i) {
        const auto &a = m_from[i].points;
        const auto &b = m_to[i].points;
        const auto &full = m_fullyTurned[i];
        QList<QPointF> points;
        points.reserve(a.size());
        for (qsizetype k = 0; k < a.size(); ++k) {
            // Turn the source by t·rotation and add t of what the full turn leaves over:
            // a pure rotation keeps its shape all the way.
            const qreal dx = a[k].x() - Center, dy = a[k].y() - Center;
            points << QPointF(Center + dx * c - dy * s + (b[k].x() - full[k].x()) * t, Center + dx * s + dy * c + (b[k].y() - full[k].y()) * t);
        }
        // Strokes that appear or disappear fade with the progress.
        qreal alpha = 1;
        if (m_from[i].isPoint() && !m_to[i].isPoint()) alpha = qBound<qreal>(0, t, 1);
        else if (!m_from[i].isPoint() && m_to[i].isPoint()) alpha = qBound<qreal>(0, 1 - t, 1);
        result.append({points, alpha});
    }
    return result;
}

}  // namespace limcore
