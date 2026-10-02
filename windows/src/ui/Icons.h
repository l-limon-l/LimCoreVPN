#pragma once

#include <QHash>
#include <QList>
#include <QPointF>
#include <QString>
#include <QStringList>

namespace limcore {

/** One stroke of an icon, resampled to MorphPlan::Points points evenly spaced along it (24×24 viewport). */
struct Stroke {
    QList<QPointF> points;
    bool closed = false;

    QPointF centroid() const;
    bool isPoint() const;
};

namespace Icons {

/** SVG path data of every Lucide icon by name ("ChevronDown"). */
const QHash<QString, QStringList> &paths();
/** The icon's strokes, one per contour of its paths; empty for an unknown name. Cached. */
const QList<Stroke> &strokes(const QString &name);
/** Every contour of an SVG path as polylines (curves and arcs flattened), for tests. */
QList<QList<QPointF>> contours(const QString &svgPath, QList<bool> *closed = nullptr);

}  // namespace Icons

/**
 * How one icon turns into another: pairs of strokes (a stroke with no partner grows from, or
 * shrinks into, a point) and a rotation of the whole icon when the target is mostly the source
 * turned around its center (a chevron pointing elsewhere), found in closed form like a 2D
 * Procrustes fit. The desktop Kotlin app's MorphPlan, ported.
 */
class MorphPlan {
public:
    static constexpr int Points = 48;

    MorphPlan() = default;
    static MorphPlan plan(const QList<Stroke> &a, const QList<Stroke> &b);

    /** Strokes at progress t (0…1, may overshoot a little with a spring) and their alpha. */
    QList<QPair<QList<QPointF>, qreal>> at(qreal t) const;
    bool isEmpty() const { return m_from.isEmpty(); }

    static Stroke point(QPointF p);

private:
    MorphPlan(QList<Stroke> from, QList<Stroke> to, qreal rotation);

    QList<Stroke> m_from, m_to;
    qreal m_rotation = 0;
    QList<QList<QPointF>> m_fullyTurned;
};

}  // namespace limcore
