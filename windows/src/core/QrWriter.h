#pragma once

#include <QImage>
#include <QString>

namespace limcore::QrWriter {

/**
 * A QR code of [text] (B8 «Поделиться QR-кодом»; qrcodegen, MIT): black modules on white with
 * a quiet zone, [scale] pixels per module. A null image when the text is too long for a QR code.
 */
QImage render(const QString &text, int scale = 8);
/** The same as a PNG data URL for QML's Image; empty when too long. */
QString dataUrl(const QString &text, int scale = 8);

}  // namespace limcore::QrWriter
