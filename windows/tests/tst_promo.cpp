// promo.json as both apps read it (docs/promo-repo/README.md on the android branch).
#include "core/Promo.h"

#include <QTest>

using namespace limcore;

namespace {

/** JSON written with single quotes (moc can't read raw strings). */
QByteArray js(const char *text) { return QByteArray(text).replace('\'', '"'); }

}  // namespace

class PromoTest : public QObject {
    Q_OBJECT

private slots:
    void cardsForThisPlatform()
    {
        const QByteArray json = js(
            "{'show': true, 'cards': ["
            "{'url': 'https://t.me/channel', 'title': {'ru': 'Канал', 'EN': 'Channel'}, 'icon': 'Telegram', 'color': '#2ae'},"
            "{'url': 'https://example.com', 'title': 'Site', 'subtitle': 'example.com', 'icon': 'icons/site.svg',"
            "'color': ['#112233', '#80445566'], 'platforms': ['windows']},"
            "{'url': 'https://android.only', 'platforms': ['android']},"
            "{'url': 'https://hidden.one', 'show': false},"
            "{'url': 'http://plain.text'},"
            "{'title': 'no link'}"
            "]}");
        const QList<Promo::Card> cards = Promo::parse(json, Promo::Platform);
        QCOMPARE(cards.size(), 2);
        QCOMPARE(cards[0].url, QStringLiteral("https://t.me/channel"));
        QCOMPARE(cards[0].title.value(QStringLiteral("ru")).toString(), QStringLiteral("Канал"));
        QCOMPARE(cards[0].title.value(QStringLiteral("en")).toString(), QStringLiteral("Channel"));
        QCOMPARE(cards[0].mark, QStringLiteral("telegram"));
        QVERIFY(cards[0].iconSource.isEmpty());
        QCOMPARE(cards[0].colors, QStringList{QStringLiteral("#22AAEE")});
        QCOMPARE(cards[1].title.value(QString()).toString(), QStringLiteral("Site"));
        QCOMPARE(cards[1].subtitle.value(QString()).toString(), QStringLiteral("example.com"));
        QCOMPARE(cards[1].iconSource, QStringLiteral("icons/site.svg"));
        QCOMPARE(cards[1].colors, (QStringList{QStringLiteral("#112233"), QStringLiteral("#80445566")}));
    }

    void switchedOff()
    {
        QVERIFY(Promo::parse(js("{'show': 0, 'cards': [{'url': 'https://t.me/x'}]}"), Promo::Platform).isEmpty());
        QVERIFY(Promo::parse("not json", Promo::Platform).isEmpty());
    }

    void iconFiles()
    {
        const QString a = Promo::iconPath(QStringLiteral("/d"), QStringLiteral("icons/a.svg"));
        QVERIFY(a.startsWith(QStringLiteral("/d/icon-")));
        QVERIFY(a.endsWith(QStringLiteral(".svg")));
        QVERIFY(Promo::iconPath(QStringLiteral("/d"), QStringLiteral("https://x.org/pic?size=2")).endsWith(QStringLiteral(".png")));
        QVERIFY(a != Promo::iconPath(QStringLiteral("/d"), QStringLiteral("icons/b.svg")));
    }
};

QTEST_GUILESS_MAIN(PromoTest)
#include "tst_promo.moc"
