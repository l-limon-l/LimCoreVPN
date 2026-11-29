// Where the updater and the promo cards fetch from: limcore.org only.
#include "core/Promo.h"
#include "core/Updater.h"

#include <QTest>

using namespace limcore;

class UpdateSourcesTest : public QObject {
    Q_OBJECT

private slots:
    void siteOnly()
    {
#ifdef Q_OS_WIN
        QCOMPARE(Updater::Bases, QStringList{QStringLiteral("https://limcore.org/updates/desktop/")});
        QCOMPARE(Updater::BetaSite, QStringLiteral("https://limcore.org/updates/desktop-beta/"));
#else
        QCOMPARE(Updater::Bases, QStringList{QStringLiteral("https://limcore.org/updates/linux/")});
        QCOMPARE(Updater::BetaSite, QStringLiteral("https://limcore.org/updates/linux-beta/"));
#endif
        QCOMPARE(Promo::Bases, QStringList{QStringLiteral("https://limcore.org/updates/promo/")});
    }
};

QTEST_GUILESS_MAIN(UpdateSourcesTest)
#include "tst_updatesources.moc"
