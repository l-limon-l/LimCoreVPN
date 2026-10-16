#include "core/QrReader.h"

#include <QImageReader>

#include <cstring>
#include <memory>

extern "C" {
#include <quirc.h>
}

namespace limcore::QrReader {

namespace {

/** The codes quirc finds in an 8-bit grayscale picture. */
QStringList decode(const QImage &gray)
{
    std::unique_ptr<quirc, decltype(&quirc_destroy)> q(quirc_new(), quirc_destroy);
    if (!q || quirc_resize(q.get(), gray.width(), gray.height()) < 0) return {};
    int w = 0, h = 0;
    uint8_t *buffer = quirc_begin(q.get(), &w, &h);
    for (int y = 0; y < h; ++y) std::memcpy(buffer + qsizetype(y) * w, gray.constScanLine(y), size_t(w));
    quirc_end(q.get());

    QStringList texts;
    for (int i = 0; i < quirc_count(q.get()); ++i) {
        quirc_code code;
        quirc_data data;
        quirc_extract(q.get(), i, &code);
        quirc_decode_error_t error = quirc_decode(&code, &data);
        if (error == QUIRC_ERROR_DATA_ECC) {
            // A mirrored code (a selfie camera, a flipped picture) reads after flipping.
            quirc_flip(&code);
            error = quirc_decode(&code, &data);
        }
        if (error != QUIRC_SUCCESS) continue;
        const QString text = QString::fromUtf8(reinterpret_cast<const char *>(data.payload), data.payload_len).trimmed();
        if (!text.isEmpty() && !texts.contains(text)) texts << text;
    }
    return texts;
}

}  // namespace

QStringList read(const QImage &image)
{
    if (image.isNull()) return {};
    // Transparency over white, as the picture looks on a page.
    QImage flat(image.size(), QImage::Format_RGB32);
    flat.fill(Qt::white);
    {
        QImage source = image.convertToFormat(QImage::Format_ARGB32_Premultiplied);
        for (int y = 0; y < flat.height(); ++y) {
            auto *out = reinterpret_cast<QRgb *>(flat.scanLine(y));
            const auto *in = reinterpret_cast<const QRgb *>(source.constScanLine(y));
            for (int x = 0; x < flat.width(); ++x) {
                const int a = qAlpha(in[x]);
                out[x] = qRgb(qRed(in[x]) + 255 - a, qGreen(in[x]) + 255 - a, qBlue(in[x]) + 255 - a);
            }
        }
    }
    QList<QImage> tries{flat};
    // quirc looks for finder patterns of a few pixels; a 4K screenshot of a small code is fine, a huge photo is slow.
    if (qMax(flat.width(), flat.height()) > 2400) tries << flat.scaled(flat.size().scaled(1600, 1600, Qt::KeepAspectRatio), Qt::IgnoreAspectRatio, Qt::SmoothTransformation);
    for (const QImage &candidate : std::as_const(tries)) {
        QImage gray = candidate.convertToFormat(QImage::Format_Grayscale8);
        QStringList texts = decode(gray);
        if (!texts.isEmpty()) return texts;
        gray.invertPixels();
        texts = decode(gray);
        if (!texts.isEmpty()) return texts;
    }
    return {};
}

QStringList readFile(const QString &path)
{
    QImageReader reader(path);
    reader.setAutoTransform(true);
    return read(reader.read());
}

}  // namespace limcore::QrReader
