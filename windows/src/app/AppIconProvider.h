#pragma once

#include <QQuickImageProvider>

namespace limcore {

/** "image://appicon/<path>": a program's own icon (Windows' generic one when it has none or
 *  the path is empty), for the per-app proxy lists. */
class AppIconProvider : public QQuickImageProvider
{
public:
    AppIconProvider() : QQuickImageProvider(QQuickImageProvider::Image) {}
    QImage requestImage(const QString &id, QSize *size, const QSize &requestedSize) override;
};

}  // namespace limcore
