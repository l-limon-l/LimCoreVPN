#include "core/LogArchive.h"
#include <QDir>
#include <QFile>
#include <QTemporaryDir>
#include <QtTest>
#include <QtCore/private/qzipreader_p.h>

using namespace limcore;

class LogArchiveTest : public QObject {
    Q_OBJECT
private slots:
    void werIncludesOnlyCrashSignature()
    {
        const QByteArray report = "EventType=APPCRASH\r\nSig[0].Value=LimCore.exe\r\nSig[1].Value=2.8.1.0\n"
                                  "Sig[3].Value=example.dll\nSig[6].Value=c0000005\nSig[7].Value=0123abcd\n"
                                  "AppPath=C:\\Users\\private\\LimCore.exe\nLoadedModule[1]=private.dll\n";
        const auto summary = summarizeWer(report);
        QVERIFY(summary.contains(QStringLiteral("example.dll")));
        QVERIFY(summary.contains(QStringLiteral("c0000005")));
        QVERIFY(!summary.contains(QStringLiteral("private")));
        QByteArray utf16("\xFF\xFE", 2);
        for (const auto c : report) { utf16.append(c); utf16.append(char(0)); }
        QCOMPARE(summarizeWer(utf16), summary);
        QVERIFY(summarizeWer(QByteArray(report).replace("LimCore.exe", "other.exe")).isEmpty());
        QVERIFY(summarizeWer(QByteArray(report).replace("APPCRASH", "BEX")).isEmpty());
    }

    void preservesCompleteFilesAndSeparateSources()
    {
        QTemporaryDir root;
        QVERIFY(root.isValid());
        QDir dir(root.path());
        QVERIFY(dir.mkpath(QStringLiteral("app")));
        QVERIFY(dir.mkpath(QStringLiteral("service/provider")));
        QMap<QString, QByteArray> files{
            {QStringLiteral("app/xray-error.log"), QByteArray("[Info] first\n[Debug] detail\n")},
            {QStringLiteral("service/xray-error.log"), QByteArray(9'000'123, 'x')},
            {QStringLiteral("service/xray-access.log"), QByteArray("dl.flathub.org\n")},
            {QStringLiteral("service/xray-error.log.1"), QByteArray("rotated\n")},
            {QStringLiteral("service/provider/console.log"), QByteArray("provider\n")},
            {QStringLiteral("app/empty.log"), QByteArray()}
        };
        for (auto it = files.cbegin(); it != files.cend(); ++it) {
            QFile f(dir.filePath(it.key()));
            QVERIFY(f.open(QIODevice::WriteOnly));
            QCOMPARE(f.write(it.value()), it.value().size());
        }
        const QString path = dir.filePath(QStringLiteral("report.zip"));
        QString error;
        QVERIFY2(writeLogArchive(path, QStringLiteral("summary"),
                                {{QStringLiteral("app"), dir.filePath(QStringLiteral("app"))},
                                 {QStringLiteral("service"), dir.filePath(QStringLiteral("service"))}}, &error), qPrintable(error));
        QZipReader zip(path);
        QCOMPARE(zip.fileData(QStringLiteral("summary.txt")), QByteArray("summary"));
        QCOMPARE(zip.fileInfoList().size(), files.size() + 1);
        for (auto it = files.cbegin(); it != files.cend(); ++it) QCOMPARE(zip.fileData(it.key()), it.value());
    }
};
QTEST_GUILESS_MAIN(LogArchiveTest)
#include "tst_logarchive.moc"
