#pragma once

#include <QImage>
#include <QStringList>

namespace limcore::QrReader {

/**
 * The texts of the QR codes in [image] (a screenshot, a photo of a screen, a saved picture),
 * read with quirc. Each is tried as is, inverted (light code on a dark background) and, for
 * big pictures, scaled down. Empty if there's none.
 */
QStringList read(const QImage &image);

/** read() of an image file; empty if it isn't one. */
QStringList readFile(const QString &path);

}  // namespace limcore::QrReader
