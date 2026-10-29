// Where the updater and the promo cards fetch from: limcore.org first, GitHub as the fallback.
#include "core/Promo.h"
#include "core/Updater.h"

#include <QTest>

using namespace limcore;

class UpdateSourcesTest : public QObject {
    Q_OBJECT

private slots:
    void siteFirstThenGitHub()
    {
#ifdef Q_OS_WIN
        QCOMPARE(Updater::Bases.first(), QStringLiteral("https://limcore.org/updates/desktop/"));
#else
        QCOMPARE(Updater::Bases.first(), QStringLiteral("https://limcore.org/updates/linux/"));
#endif
        QCOMPARE(Promo::Bases.first(), QStringLiteral("https://limcore.org/updates/promo/"));
        for (const QString &base : Updater::Bases.mid(1)) QVERIFY(base.contains(Updater::Repository));
        for (const QString &base : Promo::Bases.mid(1)) QVERIFY(base.contains(Promo::Repository));
        // Paths are appended as they are.
        for (const QString &base : Updater::Bases + Promo::Bases) {
            QVERIFY(base.startsWith(QStringLiteral("https://")));
            QVERIFY(base.endsWith(QLatin1Char('/')));
        }
    }
};

QTEST_GUILESS_MAIN(UpdateSourcesTest)
#include "tst_updatesources.moc"
