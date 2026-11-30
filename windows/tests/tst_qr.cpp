#include "core/QrWriter.h"
// core/QrReader: QR codes from pictures (Add → QR code, a screenshot pasted from the clipboard).
#include "core/QrReader.h"

#include <QPainter>
#include <QTest>

using namespace limcore;

class Qr : public QObject {
    Q_OBJECT

    const QString link = QStringLiteral(
        "vless://00000000-0000-4000-8000-000000000000@qr.example.com:443?security=reality&sni=example.com&fp=chrome&pbk=AAAA&type=tcp#QR%20test");

    static QString data(const char *name) { return QStringLiteral(LIMCORE_TEST_DATA "/") + QLatin1String(name); }

private slots:
    // B8: a QR code made for a share link reads back as the same link; a text too long gives none.
    void writtenQrCodesReadBack()
    {
        const QString link = QStringLiteral("vless://11111111-2222-3333-4444-555555555555@srv.example.com:443?type=tcp&security=reality&sni=www.example.com&fp=chrome&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=ab#Finland");
        const QImage image = limcore::QrWriter::render(link, 6);
        QVERIFY(!image.isNull());
        QCOMPARE(limcore::QrReader::read(image), QStringList{link});
        QVERIFY(limcore::QrWriter::dataUrl(link).startsWith(QStringLiteral("data:image/png;base64,")));
        QVERIFY(limcore::QrWriter::render(QString(5000, QLatin1Char('x'))).isNull());
        QVERIFY(limcore::QrWriter::dataUrl(QString(5000, QLatin1Char('x'))).isEmpty());
    }
    void readsAFile()
    {
        QCOMPARE(QrReader::readFile(data("qr-link.png")), QStringList{link});
    }

    void readsALightCodeOnADarkBackground()
    {
        QCOMPARE(QrReader::readFile(data("qr-inverted.png")), QStringList{link});
    }

    void findsASmallCodeInABigScreenshot()
    {
        QImage screen(3840, 2160, QImage::Format_ARGB32);
        screen.fill(QColor(32, 33, 36));
        QPainter p(&screen);
        p.fillRect(400, 300, 2000, 1200, QColor(240, 240, 240));
        p.drawImage(QRect(2900, 1500, 420, 420), QImage(data("qr-link.png")));
        p.end();
        QCOMPARE(QrReader::read(screen), QStringList{link});
    }

    void readsATransparentPicture()
    {
        QImage code(data("qr-link.png"));
        QImage transparent(code.size(), QImage::Format_ARGB32);
        for (int y = 0; y < code.height(); ++y)
            for (int x = 0; x < code.width(); ++x)
                transparent.setPixel(x, y, qGray(code.pixel(x, y)) < 128 ? qRgba(0, 0, 0, 255) : qRgba(0, 0, 0, 0));
        QCOMPARE(QrReader::read(transparent), QStringList{link});
    }

    void findsNothingWithoutACode()
    {
        QImage blank(640, 480, QImage::Format_RGB32);
        blank.fill(Qt::white);
        QVERIFY(QrReader::read(blank).isEmpty());
        QVERIFY(QrReader::read(QImage()).isEmpty());
        QVERIFY(QrReader::readFile(data("missing.png")).isEmpty());
    }
};

QTEST_GUILESS_MAIN(Qr)
#include "tst_qr.moc"
