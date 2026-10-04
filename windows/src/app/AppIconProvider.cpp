#include "app/AppIconProvider.h"

#include <QDir>
#include <QUrl>
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>

namespace limcore {

QImage AppIconProvider::requestImage(const QString &id, QSize *size, const QSize &requestedSize)
{
    const int side = requestedSize.width() > 0 ? requestedSize.width() : 32;
    const std::wstring path = QDir::toNativeSeparators(QUrl::fromPercentEncoding(id.toUtf8())).toStdWString();
    // Shell calls on the image loader's thread want COM there.
    const HRESULT com = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    HICON icon = nullptr;
    if (!path.empty() && SHDefExtractIconW(path.c_str(), 0, 0, &icon, nullptr, MAKELONG(side, 0)) != S_OK) icon = nullptr;
    if (!icon) {
        SHFILEINFOW info{};
        if (SHGetFileInfoW(L".exe", FILE_ATTRIBUTE_NORMAL, &info, sizeof(info), SHGFI_USEFILEATTRIBUTES | SHGFI_ICON | SHGFI_LARGEICON))
            icon = info.hIcon;
    }
    QImage image;
    if (icon) {
        image = QImage::fromHICON(icon);
        DestroyIcon(icon);
    }
    if (SUCCEEDED(com)) CoUninitialize();
    if (!image.isNull() && image.width() != side) image = image.scaled(side, side, Qt::KeepAspectRatio, Qt::SmoothTransformation);
    if (size) *size = image.size();
    return image;
}

}  // namespace limcore
