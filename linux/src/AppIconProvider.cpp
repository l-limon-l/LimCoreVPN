// Program icons for the per-app list on Linux: the hicolor icon named after the program (most
// desktop apps install one), read as files: images load off the interface thread, where QIcon
// and QPixmap can't be used.
#include "app/AppIconProvider.h"

#include <QDir>
#include <QFileInfo>
#include <QImageReader>
#include <QUrl>

namespace limcore {

namespace {

QString findIcon(const QString &name)
{
    if (name.isEmpty()) return {};
    const QString local = qEnvironmentVariable("XDG_DATA_HOME", QDir::homePath() + QStringLiteral("/.local/share"));
    QStringList roots{local};
    for (const QString &dir : qEnvironmentVariable("XDG_DATA_DIRS", QStringLiteral("/usr/local/share:/usr/share")).split(QLatin1Char(':'), Qt::SkipEmptyParts))
        roots << dir;
    roots << QDir::homePath() + QStringLiteral("/.local/share/flatpak/exports/share") << QStringLiteral("/var/lib/flatpak/exports/share");
    for (const QString &root : std::as_const(roots)) {
        for (const char *size : {"128x128", "256x256", "96x96", "64x64", "48x48", "scalable"}) {
            for (const char *ext : {".png", ".svg"}) {
                const QString path = QStringLiteral("%1/icons/hicolor/%2/apps/%3%4").arg(root, QLatin1String(size), name, QLatin1String(ext));
                if (QFileInfo::exists(path)) return path;
            }
        }
        const QString pixmap = root + QStringLiteral("/pixmaps/") + name + QStringLiteral(".png");
        if (QFileInfo::exists(pixmap)) return pixmap;
    }
    return {};
}

}  // namespace

QImage AppIconProvider::requestImage(const QString &id, QSize *size, const QSize &requestedSize)
{
    const int side = requestedSize.width() > 0 ? requestedSize.width() : 32;
    const QString name = QFileInfo(QUrl::fromPercentEncoding(id.toUtf8())).fileName();
    QString path = findIcon(name);
    if (path.isEmpty()) path = findIcon(name.toLower());
    if (path.isEmpty()) path = QStringLiteral(":/linux/program.svg");
    QImageReader reader(path);
    reader.setScaledSize(QSize(side, side));
    QImage image = reader.read();
    if (size) *size = image.size();
    return image;
}

}  // namespace limcore
