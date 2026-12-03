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

    // C10: update.json's min_version and blocked list.
    void versionGate()
    {
        const QString v = QStringLiteral("2.7.16");
        QCOMPARE(Updater::gateFor({{QStringLiteral("version"), v}}, v), QString());
        QCOMPARE(Updater::gateFor({{QStringLiteral("min_version"), QStringLiteral("2.7.16")}}, v), QString());
        QCOMPARE(Updater::gateFor({{QStringLiteral("min_version"), QStringLiteral("2.7.17")}}, v), QStringLiteral("required"));
        QCOMPARE(Updater::gateFor({{QStringLiteral("min_version"), QStringLiteral("2.8")}}, v), QStringLiteral("required"));
        // Blocked wins over required; other versions in the list don't matter.
        const QVariantMap both{{QStringLiteral("min_version"), QStringLiteral("3.0")},
                               {QStringLiteral("blocked"), QVariantList{QStringLiteral("2.7.15"), QStringLiteral("2.7.16")}}};
        QCOMPARE(Updater::gateFor(both, v), QStringLiteral("blocked"));
        QCOMPARE(Updater::gateFor({{QStringLiteral("blocked"), QVariantList{QStringLiteral("2.7.15")}}}, v), QString());

        Updater updater;
        updater.restoreGate(QStringLiteral("nonsense"));
        QCOMPARE(updater.gate(), QString());
        updater.restoreGate(QStringLiteral("required"));
        QCOMPARE(updater.gate(), QStringLiteral("required"));
    }
};

QTEST_GUILESS_MAIN(UpdateSourcesTest)
#include "tst_updatesources.moc"
