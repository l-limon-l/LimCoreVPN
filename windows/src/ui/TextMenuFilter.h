#pragma once

#include <QObject>
#include <QPointF>

class QQuickItem;
class QQuickWindow;

namespace limcore {

/**
 * The edit menu of every text field (happ-desktop.md B10). Installed on the application, it
 * takes right presses in Quick windows: when the item under the cursor is (or sits inside) an
 * editable or selectable text item, requested() tells QML to open the menu there and the press
 * goes no further. One filter covers every field, present and future, so no screen has to wire
 * its own.
 */
class TextMenuFilter : public QObject {
    Q_OBJECT

public:
    using QObject::QObject;

    /** The text item at [scenePos] of [window], or null. */
    static QQuickItem *textItemAt(QQuickWindow *window, QPointF scenePos);

signals:
    /** [x], [y]: in [target]'s coordinates. */
    void requested(QQuickItem *target, qreal x, qreal y);

protected:
    bool eventFilter(QObject *watched, QEvent *event) override;

private:
    /** The press that opened a menu: its release is swallowed too. */
    bool m_swallowRelease = false;
};

}  // namespace limcore
