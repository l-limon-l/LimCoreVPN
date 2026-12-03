#include "ui/TextMenuFilter.h"

#include <QMouseEvent>
#include <QQuickItem>
#include <QQuickWindow>

namespace limcore {

namespace {

bool isText(const QQuickItem *item)
{
    return item->inherits("QQuickTextInput") || item->inherits("QQuickTextEdit");
}

}  // namespace

QQuickItem *TextMenuFilter::textItemAt(QQuickWindow *window, QPointF scenePos)
{
    if (!window) return nullptr;
    // The topmost item under the point, then up through its parents: a TextArea's own children
    // (its cursor, placeholder) and the items a field sits in lead to the field.
    QQuickItem *item = window->contentItem();
    while (QQuickItem *child = item->childAt(item->mapFromScene(scenePos).x(), item->mapFromScene(scenePos).y()))
        item = child;
    for (; item; item = item->parentItem()) {
        if (isText(item)) return item->isEnabled() && item->isVisible() ? item : nullptr;
    }
    return nullptr;
}

bool TextMenuFilter::eventFilter(QObject *watched, QEvent *event)
{
    auto *window = qobject_cast<QQuickWindow *>(watched);
    if (!window) return false;
    if (event->type() == QEvent::MouseButtonRelease && m_swallowRelease) {
        if (static_cast<QMouseEvent *>(event)->button() == Qt::RightButton) {
            m_swallowRelease = false;
            return true;
        }
        return false;
    }
    if (event->type() != QEvent::MouseButtonPress) return false;
    auto *mouse = static_cast<QMouseEvent *>(event);
    if (mouse->button() != Qt::RightButton) return false;
    QQuickItem *target = textItemAt(window, mouse->scenePosition());
    if (!target) return false;
    const QPointF local = target->mapFromScene(mouse->scenePosition());
    m_swallowRelease = true;
    emit requested(target, local.x(), local.y());
    return true;
}

}  // namespace limcore
