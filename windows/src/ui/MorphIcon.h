#pragma once

#include "ui/Icons.h"

#include <QColor>
#include <QElapsedTimer>
#include <QQuickPaintedItem>
#include <QTimer>
#include <QtQml/qqmlregistration.h>

namespace limcore {

/**
 * A Lucide icon that morphs into the next one it's given (strokes flow into each other on a
 * spring, a turned icon rotates, extra strokes grow or shrink), and that scatters into the
 * dots of a slowly turning "thinking" orb while [active] — the Android and Compose apps'
 * MorphIcon, ThinkingOrb and OrbMorph in one item. With no icon the orb grows from, and
 * shrinks into, its center.
 */
class MorphIcon : public QQuickPaintedItem {
    Q_OBJECT
    QML_NAMED_ELEMENT(PaintedMorphIcon)
    Q_PROPERTY(QString icon READ icon WRITE setIcon NOTIFY iconChanged)
    Q_PROPERTY(QColor color READ color WRITE setColor NOTIFY colorChanged)
    /** The orb instead of the icon. */
    Q_PROPERTY(bool active READ active WRITE setActive NOTIFY activeChanged)
    /** Part of the item the icon takes (the orb always fills it). */
    Q_PROPERTY(qreal iconFraction READ iconFraction WRITE setIconFraction NOTIFY iconFractionChanged)
    Q_PROPERTY(int dots READ dots WRITE setDots NOTIFY dotsChanged)
    /** Multiplies the dot size; small orbs need bigger dots to read. */
    Q_PROPERTY(qreal dotScale READ dotScale WRITE setDotScale NOTIFY dotScaleChanged)
    /** Stroke width in the icon's 24-unit viewport. */
    Q_PROPERTY(qreal lineWidth READ lineWidth WRITE setLineWidth NOTIFY lineWidthChanged)

public:
    explicit MorphIcon(QQuickItem *parent = nullptr);

    QString icon() const { return m_icon; }
    void setIcon(const QString &icon);
    QColor color() const { return m_color; }
    void setColor(const QColor &color);
    bool active() const { return m_active; }
    void setActive(bool active);
    qreal iconFraction() const { return m_iconFraction; }
    void setIconFraction(qreal f);
    int dots() const { return m_dots; }
    void setDots(int dots);
    qreal dotScale() const { return m_dotScale; }
    void setDotScale(qreal s);
    qreal lineWidth() const { return m_lineWidth; }
    void setLineWidth(qreal w);

    void paint(QPainter *painter) override;

    /** The orb's dots: base positions on the sphere and where they sit on an icon. */
    struct Dot {
        qreal x, y, depth;
        int index;
    };
    static QList<QPair<qreal, qreal>> sphere(int count);
    static QList<Dot> frame(const QList<QPair<qreal, qreal>> &base, qreal phase);
    static QList<QPointF> iconTargets(const QList<Stroke> &strokes, const QList<QPair<qreal, qreal>> &base);

signals:
    void iconChanged();
    void colorChanged();
    void activeChanged();
    void iconFractionChanged();
    void dotsChanged();
    void dotScaleChanged();
    void lineWidthChanged();

private:
    void tick();
    void ensureTicking();
    void rebuildOrb();

    QString m_icon;
    QColor m_color = Qt::white;
    bool m_active = false;
    qreal m_iconFraction = 1;
    int m_dots = 72;
    qreal m_dotScale = 2;
    qreal m_lineWidth = 2;

    // The icon morph: a spring from 0 to 1 along the current plan.
    MorphPlan m_plan;
    qreal m_progress = 1, m_velocity = 0;
    // The orb: m goes 0 → 1 (icon → orb) on an eased tween, phase turns while it's shown.
    qreal m_orb = 0, m_orbFrom = 0, m_orbElapsed = 0, m_orbDuration = 0;
    qreal m_phase = 0;
    QList<QPair<qreal, qreal>> m_base;
    QList<QPointF> m_targets;

    QTimer m_timer;
    QElapsedTimer m_clock;
};

}  // namespace limcore
