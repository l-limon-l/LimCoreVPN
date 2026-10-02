#pragma once

#include <QQuickPaintedItem>
#include <QtQml/qqmlregistration.h>

namespace limcore {

/**
 * A country flag (flag-icons SVG, by its two-letter code) drawn straight into a circle, the way
 * Happ shows servers. Painted directly so it shows from the first frame in every window and
 * renderer (a mask effect sometimes left the circle empty). [valid] is false for unknown codes.
 */
class FlagIcon : public QQuickPaintedItem {
    Q_OBJECT
    QML_ELEMENT
    Q_PROPERTY(QString code READ code WRITE setCode NOTIFY codeChanged)
    Q_PROPERTY(bool valid READ valid NOTIFY codeChanged)

public:
    explicit FlagIcon(QQuickItem *parent = nullptr);

    QString code() const { return m_code; }
    void setCode(const QString &code);
    bool valid() const { return m_valid; }

    void paint(QPainter *painter) override;

signals:
    void codeChanged();

private:
    QString m_code;
    bool m_valid = false;
};

}  // namespace limcore
