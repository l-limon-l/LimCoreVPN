#pragma once

#include "ui/MemeScene.h"

#include <QQuickPaintedItem>
#include <QtQml/qqmlregistration.h>

namespace limcore {

/**
 * The meme settings' animated emoji (ui/MemeScene): 🤔, or 😎 when [cool]. [time] is milliseconds
 * into the animation, driven by components/MemeFace.qml for every display frame.
 */
class MemeFace : public QQuickPaintedItem {
    Q_OBJECT
    QML_NAMED_ELEMENT(PaintedMemeFace)
    Q_PROPERTY(bool cool READ cool WRITE setCool NOTIFY coolChanged)
    Q_PROPERTY(qreal time READ time WRITE setTime NOTIFY timeChanged)
    /** Face, details, hand, glasses, glove; what's missing keeps the original colour. */
    Q_PROPERTY(QStringList colors READ colors WRITE setColors NOTIFY colorsChanged)

public:
    explicit MemeFace(QQuickItem *parent = nullptr);

    bool cool() const { return m_cool; }
    void setCool(bool cool);
    qreal time() const { return m_time; }
    void setTime(qreal ms);
    QStringList colors() const { return m_names; }
    void setColors(const QStringList &colors);

    void paint(QPainter *painter) override;

signals:
    void coolChanged();
    void timeChanged();
    void colorsChanged();

private:
    bool m_cool = false;
    qreal m_time = 0;
    QStringList m_names;
    meme::Colors m_colors;
};

}  // namespace limcore
