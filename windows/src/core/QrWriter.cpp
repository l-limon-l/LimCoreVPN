#include "core/QrWriter.h"

#include <QBuffer>

#include <qrcodegen.hpp>

namespace limcore::QrWriter {

QImage render(const QString &text, int scale)
{
    const QByteArray utf8 = text.toUtf8();
    try {
        // Medium error correction: phone cameras read it off a screen; longer links still fit.
        const auto qr = qrcodegen::QrCode::encodeText(utf8.constData(), qrcodegen::QrCode::Ecc::MEDIUM);
        const int border = 4;
        const int size = qr.getSize();
        QImage image((size + 2 * border) * scale, (size + 2 * border) * scale, QImage::Format_RGB32);
        image.fill(Qt::white);
        for (int y = 0; y < size; ++y)
            for (int x = 0; x < size; ++x)
                if (qr.getModule(x, y))
                    for (int dy = 0; dy < scale; ++dy) {
                        QRgb *line = reinterpret_cast<QRgb *>(image.scanLine((y + border) * scale + dy));
                        for (int dx = 0; dx < scale; ++dx) line[(x + border) * scale + dx] = qRgb(0, 0, 0);
                    }
        return image;
    } catch (const qrcodegen::data_too_long &) {
        return {};
    }
}

QString dataUrl(const QString &text, int scale)
{
    const QImage image = render(text, scale);
    if (image.isNull()) return {};
    QByteArray png;
    QBuffer buffer(&png);
    buffer.open(QIODevice::WriteOnly);
    image.save(&buffer, "PNG");
    return QStringLiteral("data:image/png;base64,") + QString::fromLatin1(png.toBase64());
}

}  // namespace limcore::QrWriter
