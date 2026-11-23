#include "ui/MemeScene.h"

#include <QPen>
#include <QRadialGradient>
#include <QtMath>
#include <algorithm>
#include <cmath>

namespace limcore::meme {

namespace {

QList<QPointF> ellipse(qreal cx, qreal cy, qreal rx, qreal ry, int points = 72)
{
    QList<QPointF> out;
    out.reserve(points);
    for (int k = 0; k < points; ++k) {
        const qreal a = 2 * M_PI * k / points;
        out << QPointF(cx + rx * std::cos(a), cy + ry * std::sin(a));
    }
    return out;
}

/** Turns all points by degrees around pivot and moves them down by dy. */
Contours rotated(Contours contours, qreal degrees, QPointF pivot, qreal dy)
{
    const qreal a = qDegreesToRadians(degrees), c = std::cos(a), s = std::sin(a);
    for (auto &contour : contours)
        for (QPointF &p : contour) {
            const QPointF d = p - pivot;
            p = QPointF(pivot.x() + d.x() * c - d.y() * s, pivot.y() + d.x() * s + d.y() * c + dy);
        }
    return contours;
}

/** The contours with their first point repeated at the end, for closed outlines. */
Contours closed(Contours contours)
{
    for (auto &c : contours) c << QPointF(c.first());
    return contours;
}

Shape fill(Contours contours, Role role, qreal tone = 0, qreal alpha = 1)
{
    Shape s;
    s.contours = std::move(contours);
    s.role = role;
    s.tone = tone;
    s.alpha = alpha;
    return s;
}

Shape shaded(Contours contours, Role role, qreal tone, QPointF center, qreal radius, qreal edgeTone)
{
    Shape s = fill(std::move(contours), role, tone);
    s.gradientCenter = center;
    s.gradientRadius = radius;
    s.edgeTone = edgeTone;
    return s;
}

Shape line(Contours contours, Role role, qreal width, qreal tone = 0, qreal alpha = 1)
{
    Shape s = fill(std::move(contours), role, tone, alpha);
    s.stroke = width;
    return s;
}

// ---- 🤔 ----

// Fitted to the original GIF (shared's MemeFitTest): degrees the ball turns in one loop (also the
// angle between neighbouring copies), the first copy's angle at the start, the radius of the
// cylinder the hand lies on and the hand's thickness in face radii, the picture's size and place.
constexpr qreal Turn = 120, Phase = 1, HandRadius = 1.05, HandThickness = 0.18, Scale = 0.99, Dx = 0, Dy = -0.5;
constexpr qreal ThinkBox = 40;
// Twemoji 1f914 in its 36-unit viewbox; the box adds 2 units round it.
constexpr qreal Shift = 2, Cx = 18, Cy = 17.018, R = 17;
/** Slices that make up the hand's thickness. */
constexpr int HandSlices = 10;

struct ThinkArt {
    Contours features, hand;
    QPointF handCenter;
    QList<QPointF> ball;
};

const ThinkArt &thinkArt()
{
    static const ThinkArt art = [] {
        ThinkArt a;
        a.features = parsePath(QStringLiteral("M14.524 21.036c-.145-.116-.258-.274-.312-.464-.134-.46.13-.918.59-1.021 4.528-1.021 7.577 1.363 7.706 1.465.384.306.459.845.173 1.205-.286.358-.828.401-1.211.097-.11-.084-2.523-1.923-6.182-1.098-.274.061-.554-.016-.764-.184z"));
        a.features << ellipse(13.119, 11.174, 2.125, 2.656) << ellipse(24.375, 12.236, 2.125, 2.656);
        a.features += parsePath(QStringLiteral("M9.296 6.351c-.164-.088-.303-.224-.391-.399-.216-.428-.04-.927.393-1.112 4.266-1.831 7.699-.043 7.843.034.433.231.608.747.391 1.154-.216.405-.74.546-1.173.318-.123-.063-2.832-1.432-6.278.047-.257.109-.547.085-.785-.042zm12.135 3.75c-.156-.098-.286-.243-.362-.424-.187-.442.023-.927.468-1.084 4.381-1.536 7.685.48 7.823.567.415.26.555.787.312 1.178-.242.39-.776.495-1.191.238-.12-.072-2.727-1.621-6.267-.379-.266.091-.553.046-.783-.096z"));
        a.hand = parsePath(QStringLiteral("M17.276 35.149s1.265-.411 1.429-1.352c.173-.972-.624-1.167-.624-1.167s1.041-.208 1.172-1.376c.123-1.101-.861-1.363-.861-1.363s.97-.4 1.016-1.539c.038-.959-.995-1.428-.995-1.428s5.038-1.221 5.556-1.341c.516-.12 1.32-.615 1.069-1.694-.249-1.08-1.204-1.118-1.697-1.003-.494.115-6.744 1.566-8.9 2.068l-1.439.334c-.54.127-.785-.11-.404-.512.508-.536.833-1.129.946-2.113.119-1.035-.232-2.313-.433-2.809-.374-.921-1.005-1.649-1.734-1.899-1.137-.39-1.945.321-1.542 1.561.604 1.854.208 3.375-.833 4.293-2.449 2.157-3.588 3.695-2.83 6.973.828 3.575 4.377 5.876 7.952 5.048l3.152-.681z"));
        QPointF sum;
        int n = 0;
        for (const auto &c : std::as_const(a.hand))
            for (const QPointF &p : c) { sum += p; ++n; }
        a.handCenter = sum / qMax(1, n);
        a.ball = ellipse(Cx, Cy, R, R, 120);
        return a;
    }();
    return art;
}

/** Eyes, brows and mouth turned by angle on the ball; what's behind it is left out. */
Contours onBall(qreal angle)
{
    Contours out;
    for (const auto &contour : thinkArt().features) {
        bool visible = false;
        QList<QPointF> turned;
        turned.reserve(contour.size());
        for (const QPointF &p : contour) {
            const qreal v = qBound(-0.999, (p.y() - Cy) / R, 0.999);
            const qreal ring = std::sqrt(1 - v * v);
            const qreal u = qBound(-ring, (p.x() - Cx) / R, ring);
            const qreal lon = std::asin(qBound(-1.0, u / ring, 1.0)) + angle;
            qreal x;
            if (std::cos(lon) >= 0) {
                visible = true;
                x = std::sin(lon);
            } else {
                // Points past the rim stay on it, so a feature half round the side is cut there.
                const qreal side = std::sin(lon);
                x = side > 0 ? 1 : side < 0 ? -1 : 0;
            }
            turned << QPointF(Cx + R * ring * x, p.y());
        }
        if (visible) out << turned;
    }
    return out;
}

/** Longitude of the picture's point at x on an upright cylinder of radius face radii. */
qreal longitude(qreal x, qreal radius) { return std::asin(qBound(-1.0, (x - Cx) / (R * radius), 1.0)); }

/**
 * The hand laid on an upright cylinder of mapRadius face radii round the ball, shown at radius
 * (its outer skin, or a slice further in), turned by angle: seen side-on it narrows to an edge.
 */
Contours onHandBall(qreal angle, qreal radius, qreal mapRadius)
{
    Contours out = thinkArt().hand;
    for (auto &c : out)
        for (QPointF &p : c) p.setX(Cx + R * radius * std::sin(longitude(p.x(), mapRadius) + angle));
    return out;
}

// ---- 😎 ----

constexpr qreal CoolBox = 100;
constexpr QPointF Neck{41, 97};
// Twemoji 1f918, the size and lean of the clip's glove.
constexpr qreal GloveScale = 0.82, GloveLean = 28;
constexpr QPointF Wrist{83.5, 28.5};

Contours glovePath(const QString &d)
{
    Contours out = parsePath(d);
    for (auto &c : out)
        for (QPointF &p : c) p = QPointF(Wrist.x() + (p.x() - 19) * GloveScale, Wrist.y() + (p.y() - 36) * GloveScale);
    return out;
}

struct CoolArt {
    Contours head, cheeks, brows, frameBar, hinge, rims, lenses, reflections, mouth, gloveBack, gloveFront;
};

const CoolArt &coolArt()
{
    static const CoolArt art = [] {
        CoolArt a;
        a.head = {ellipse(41, 57, 39.5, 42, 140)};
        a.cheeks = {ellipse(35, 31.5, 9.5, 4.5), ellipse(60, 31, 8.5, 4.5)};
        a.brows = parsePath(QStringLiteral("M28.5 22.8 L39.5 22.8 M56 22.6 L64.5 23.8"));
        a.frameBar = parsePath(QStringLiteral("M2.5 40.5 C18 38 58 37.2 79 39.3"));
        a.hinge = parsePath(QStringLiteral("M2.4 40 L3 50"));
        a.rims = {ellipse(35.5, 48.5, 15.5, 12.8), ellipse(62.8, 48.2, 13.8, 12.8)};
        a.lenses = {ellipse(35.5, 49.2, 13.4, 10.9), ellipse(62.8, 48.9, 11.8, 10.9)};
        a.reflections = {ellipse(35.5, 49.2, 10, 8), ellipse(62.8, 48.9, 8.8, 8)};
        a.mouth = parsePath(QStringLiteral("M16.5 63.5 C26 70 38 74 48 73.6 C58 73.2 68 66.5 75.5 59 M16.8 64 Q15.6 62.6 17.2 61.4"));
        a.gloveBack = glovePath(QStringLiteral("M18 32.625l-8.146-7.583L11 17c0-.811.485-1.507 1.18-1.82L16 16c0-.811.485-1.507 1.18-1.82l3.716.799L21 15V6c0-.811.485-1.507 1.18-1.82l3.612 13.66L26 18c.922 0 1.723 2 1.723 2l.002.015L18 32.625z"));
        a.gloveFront = glovePath(QStringLiteral("M16 18.778c-.609.549-1 1.336-1 2.222 0 .753.287 1.433.745 1.959C15.404 23.576 14.755 24 14 24c-1.104 0-2-.896-2-2v-6c0-.293.067-.569.18-.82.313-.695 1.009-1.18 1.82-1.18 1.104 0 2 .896 2 2v2.778z"
                                                "M7 8c0-1.104.896-2 2-2s2 .896 2 2v14c0 .839.378 1.659.999 2.221 1.168.96 2.843 1.043 4-.002.202-.184.384-.387.53-.618l-.003-.003C16.727 23.713 17 24 18 24h2.537c-1.809 1.365-3.037 3.99-3.037 7 0 .276.224.5.5.5s.5-.224.5-.5c0-3.859 2.187-7 4.875-7 .713.079.847-1 .125-1H18c-1.104 0-2-.896-2-2s.896-2 2-2h8c.968 0 1.481.596 1.725 1.015.126.217.185.389.188.4L29 24c.103.335.479 1.871.411 2.191C29.411 31 24.715 36 19 36c-6.537 0-12-5.25-12-12 .008.007 0-16 0-16z"
                                                "M21 18h-3c-.352 0-.685.072-1 .184V15c0-.293.067-.569.18-.82.313-.695 1.009-1.18 1.82-1.18 1.104 0 2 .896 2 2v3zm1 0V5c0-.293.067-.569.18-.82C22.493 3.485 23.189 3 24 3c1.104 0 2 .896 2 2v13h-4z"));
        return a;
    }();
    return art;
}

}  // namespace

Contours parsePath(const QString &d, int segments)
{
    Contours contours;
    QList<QPointF> points;
    QPointF at, start, lastControl;
    qsizetype i = 0;
    const auto isNumberStart = [&](QChar c) { return c.isDigit() || c == u'.' || c == u'-' || c == u'+'; };
    const auto skip = [&] {
        while (i < d.size() && (d[i].isSpace() || d[i] == u',')) ++i;
    };
    // "1.5.5-2" is three numbers: a second dot or a sign starts the next one.
    const auto number = [&]() -> qreal {
        skip();
        const qsizetype from = i;
        if (i < d.size() && (d[i] == u'-' || d[i] == u'+')) ++i;
        bool dot = false;
        while (i < d.size() && (d[i].isDigit() || (d[i] == u'.' && !dot))) {
            dot = dot || d[i] == u'.';
            ++i;
        }
        if (i == from) ++i;  // Not a number: never loop on it.
        return QStringView(d).mid(from, i - from).toDouble();
    };
    const auto pair = [&](QPointF origin) {
        const qreal x = number();
        const qreal y = number();
        return origin + QPointF(x, y);
    };
    const auto flush = [&] {
        if (points.size() >= 2) contours << points;
        points.clear();
    };
    const auto cubic = [&](QPointF c1, QPointF c2, QPointF end) {
        for (int k = 1; k <= segments; ++k) {
            const qreal t = k / qreal(segments), u = 1 - t;
            points << u * u * u * at + 3 * u * u * t * c1 + 3 * u * t * t * c2 + t * t * t * end;
        }
        lastControl = c2;
        at = end;
    };
    QChar command = u'M';
    for (skip(); i < d.size(); skip()) {
        if (!isNumberStart(d[i])) command = d[i++];
        const QPointF origin = command.isLower() ? at : QPointF();
        switch (command.toUpper().unicode()) {
        case u'M':
            flush();
            start = at = pair(origin);
            points << at;
            // Further pairs after a moveto are linetos.
            command = command.isLower() ? u'l' : u'L';
            break;
        case u'L':
            at = pair(origin);
            points << at;
            break;
        case u'H':
            at.setX(origin.x() + number());
            points << at;
            break;
        case u'V':
            at.setY(origin.y() + number());
            points << at;
            break;
        case u'C': {
            const QPointF c1 = pair(origin), c2 = pair(origin), end = pair(origin);
            cubic(c1, c2, end);
            continue;
        }
        case u'S': {
            const QPointF c1 = 2 * at - lastControl, c2 = pair(origin), end = pair(origin);
            cubic(c1, c2, end);
            continue;
        }
        case u'Q': {
            const QPointF q = pair(origin), end = pair(origin);
            cubic(at + (q - at) * 2 / 3, end + (q - end) * 2 / 3, end);
            continue;
        }
        case u'Z':
            flush();
            at = start;
            break;
        default:
            return contours;
        }
        // A cubic keeps its control point for S; anything else resets it.
        lastControl = at;
    }
    flush();
    return contours;
}

Frame thinkingFrame(qreal t)
{
    const ThinkArt &art = thinkArt();
    const qreal turn = qDegreesToRadians(Turn);
    // Features travel right to left, like the original.
    const qreal first = qDegreesToRadians(Phase) - turn * t;
    QList<Shape> behind, front;
    Contours surface;
    // One copy every Turn degrees round the ball (the turn divides a full circle).
    for (int copy = 0; copy < qRound(360 / Turn); ++copy) {
        const qreal angle = first + copy * turn;
        surface += onBall(angle);
        // The hand is solid: slices from the far skin to the near one, the near skin in the
        // hand's colour and the side wall behind it a little darker, so its edge reads as depth.
        const qreal outer = HandRadius, inner = HandRadius - HandThickness;
        const bool facing = std::cos(longitude(art.handCenter.x(), outer) + angle) >= 0;
        QList<Shape> &side = facing ? front : behind;
        for (int k = 0; k <= HandSlices; ++k) {
            const qreal f = k / qreal(HandSlices);
            const qreal radius = facing ? inner + (outer - inner) * f : outer - (outer - inner) * f;
            side << fill(onHandBall(angle, radius, outer), Hand, k == HandSlices ? 0 : -0.16 + 0.06 * f);
        }
    }
    Frame frame{ThinkBox, behind};
    frame.shapes << fill({art.ball}, Face) << fill(surface, Details);
    frame.shapes += front;
    // Place the picture: scaled about the ball's centre, moved, and set into the box.
    for (Shape &shape : frame.shapes)
        for (auto &c : shape.contours)
            for (QPointF &p : c) p = QPointF(Shift + Dx + Cx + (p.x() - Cx) * Scale, Shift + Dy + Cy + (p.y() - Cy) * Scale);
    return frame;
}

Frame coolFrame(qreal t)
{
    const CoolArt &art = coolArt();
    const qreal beat = 2 * M_PI * t;
    const qreal roll = 2.5 * std::sin(beat);
    const qreal bob = 0.6 * std::cos(2 * beat);
    const qreal wave = GloveLean + 6 * std::sin(beat + 0.9);
    const auto headPart = [&](const Contours &c) { return rotated(c, roll, Neck, bob); };
    const auto gloved = [&](const Contours &c) { return rotated(c, wave, Wrist, bob * 1.4); };
    // Light from the upper left; it moves with the head.
    const QPointF light = headPart({{QPointF(36, 36)}})[0][0];
    const QList<QPointF> lensLight = headPart({{QPointF(35.5, 44), QPointF(62.8, 43.5)}})[0];
    return Frame{CoolBox,
                 {
                     fill(gloved(art.gloveBack), Glove, -0.35),
                     shaded(gloved(art.gloveFront), Glove, 0, QPointF(Wrist.x() + 4, 6), 30, -0.3),
                     shaded(headPart(art.head), Face, -0.08, light, 78, -0.42),
                     line(headPart(closed(art.head)), Face, 1.3, -0.7, 0.85),
                     fill(headPart(art.cheeks), Face, 0.08, 0.3),
                     line(headPart(art.brows), Details, 4.6, -0.25),
                     line(headPart(art.brows), Details, 3.2, 0.12),
                     line(headPart(art.mouth), Details, 1.9, -0.15, 0.9),
                     line(headPart(art.hinge), Glasses, 3.6),
                     fill(headPart(art.rims), Glasses),
                     line(headPart(art.frameBar), Glasses, 5.6),
                     shaded(headPart({art.lenses[0]}), Glasses, 0.1, lensLight[0], 12, -0.15),
                     shaded(headPart({art.lenses[1]}), Glasses, 0.1, lensLight[1], 12, -0.15),
                     line(headPart(closed(art.reflections)), Glasses, 0.8, 0.22, 0.35),
                 }};
}

Colors originalColors()
{
    return {QColor(0xFF, 0xCB, 0x4C), QColor(0x65, 0x47, 0x1B), QColor(0xF1, 0x90, 0x20), QColor(0x11, 0x1A, 0x24), QColor(0xD2, 0xD2, 0xD2)};
}

QColor toned(const QColor &color, qreal tone)
{
    if (tone == 0) return color;
    const int target = tone < 0 ? 0 : 255;
    const qreal k = qMin(qAbs(tone), 1.0);
    const auto mix = [&](int c) { return qBound(0, int(c + (target - c) * k), 255); };
    return QColor(mix(color.red()), mix(color.green()), mix(color.blue()), color.alpha());
}

void paint(QPainter *painter, const Frame &frame, const Colors &colors, const QRectF &target)
{
    const qreal side = qMin(target.width(), target.height());
    if (side <= 0) return;
    painter->save();
    painter->setRenderHint(QPainter::Antialiasing);
    painter->translate(target.center() - QPointF(side, side) / 2);
    painter->scale(side / frame.box, side / frame.box);
    for (const Shape &shape : frame.shapes) {
        QPainterPath path;
        path.setFillRule(Qt::WindingFill);
        for (const auto &contour : shape.contours) {
            path.addPolygon(QPolygonF(contour));
            if (shape.stroke <= 0) path.closeSubpath();
        }
        const QColor color = toned(colors[shape.role], shape.tone);
        painter->setOpacity(shape.alpha);
        if (shape.stroke > 0) {
            painter->strokePath(path, QPen(color, shape.stroke, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin));
        } else if (shape.gradientRadius > 0) {
            QRadialGradient gradient(shape.gradientCenter, shape.gradientRadius);
            gradient.setColorAt(0, color);
            gradient.setColorAt(1, toned(colors[shape.role], shape.edgeTone));
            painter->fillPath(path, gradient);
        } else {
            painter->fillPath(path, color);
        }
    }
    painter->restore();
}

}  // namespace limcore::meme
