#pragma once

#include <QColor>
#include <QList>
#include <QPainter>
#include <QPainterPath>
#include <QPointF>
#include <QString>
#include <array>

/**
 * The meme emoji of Settings → Meme settings as vector scenes, a port of shared/…/meme/MemeScene.kt
 * (keep both in step; the numbers were fitted there, MemeFitTest): every frame is built from shapes
 * in model units, each painted in one colour role, so the colours are the user's to choose and the
 * motion is computed for every display frame instead of read from a sprite.
 *
 * Artwork: the thinking face and the sign-of-the-horns hand are Twemoji's
 * (https://github.com/jdecked/twemoji, graphics CC-BY 4.0, © Twitter, Inc. and other contributors).
 * The face with sunglasses is LimCore's own drawing.
 */
namespace limcore::meme {

/** What a shape is painted with; the user picks a colour per role. */
enum Role { Face, Details, Hand, Glasses, Glove, RoleCount };

using Contours = QList<QList<QPointF>>;

/** A colour per role, in the order of Role. */
using Colors = std::array<QColor, RoleCount>;

struct Shape {
    Contours contours;
    Role role = Face;
    /** Darkens the role's colour towards black (negative) or lightens it towards white. */
    qreal tone = 0;
    qreal alpha = 1;
    /** > 0: an open line with round caps of this width, else a filled shape. */
    qreal stroke = 0;
    /** Radial shading from the colour at the centre to edgeTone at the radius (0: none). */
    QPointF gradientCenter;
    qreal gradientRadius = 0;
    qreal edgeTone = 0;
};

/** Shapes in painting order inside a box × box square. */
struct Frame {
    qreal box = 1;
    QList<Shape> shapes;
};

/** Flattens SVG path data (M L H V C S Q Z, absolute and relative) into polylines. */
Contours parsePath(const QString &d, int segments = 16);

/** 🤔 turning on its vertical axis; one loop, as long as the original GIF's. */
constexpr int ThinkingPeriodMs = 1200;
Frame thinkingFrame(qreal t);

/** 😎 rocking its head and waving the glove. */
constexpr int CoolPeriodMs = 520;
Frame coolFrame(qreal t);

/** The original pictures' colours. */
Colors originalColors();

/** color mixed towards black (negative tone) or white (positive), alpha kept. */
QColor toned(const QColor &color, qreal tone);

/** Paints the frame into target, its box scaled to the smaller side and centred. */
void paint(QPainter *painter, const Frame &frame, const Colors &colors, const QRectF &target);

}  // namespace limcore::meme
