// DeepLinkTest of the Kotlin apps, and the icons the interface draws: every Lucide icon parses
// into strokes, and morph plans start and end at their icons.
#include "app/BuildInfo.h"
#include "app/CommandLine.h"
#include "data/DeepLink.h"
#include "system/QpaChoice.h"
#include "ui/Icons.h"
#include "ui/MemeScene.h"

#include <QDir>
#include <QFile>
#include <QImage>
#include <QJSEngine>
#include <QPainter>
#include <QTest>
#include <algorithm>

using namespace limcore;

namespace {

bool same(const QList<QPointF> &a, const QList<QPointF> &b)
{
    if (a.size() != b.size()) return false;
    for (qsizetype i = 0; i < a.size(); ++i)
        if (std::abs(a[i].x() - b[i].x()) > 1e-6 || std::abs(a[i].y() - b[i].y()) > 1e-6) return false;
    return true;
}

}  // namespace

class Ui : public QObject {
    Q_OBJECT

private slots:
    // MemeSceneTest of the Kotlin apps.
    void memePathsFlattenIntoContours()
    {
        const auto box = meme::parsePath(QStringLiteral("M0 0h10v10H0z"));
        QCOMPARE(box.size(), 1);
        QVERIFY(same(box[0], {{0, 0}, {10, 0}, {10, 10}, {0, 10}}));
        // A relative moveto after z starts from the closed contour's start; implicit commands repeat.
        const auto two = meme::parsePath(QStringLiteral("M1 1l2 0 0 2zm5 0l1 1"));
        QCOMPARE(two.size(), 2);
        QVERIFY(same(two[1], {{6, 1}, {7, 2}}));
        const auto curve = meme::parsePath(QStringLiteral("M0 0C0 10 10 10 10 0s10-10 10 0"), 8)[0];
        QVERIFY(same({curve[8], curve.last()}, {{10, 0}, {20, 0}}));
    }

    void memeLoopsStayInTheirBoxAndAreSeamless()
    {
        for (int k = 0; k < 60; ++k)
            for (const auto &frame : {meme::thinkingFrame(k / 60.0), meme::coolFrame(k / 60.0)}) {
                const qreal margin = frame.box * 0.08;
                for (const auto &shape : frame.shapes)
                    for (const auto &c : shape.contours)
                        for (const QPointF &p : c)
                            QVERIFY(p.x() >= -margin && p.x() <= frame.box + margin && p.y() >= -margin && p.y() <= frame.box + margin);
            }
        const auto numbers = [](const meme::Frame &frame) {
            QList<qreal> out;
            for (const auto &shape : frame.shapes)
                for (const auto &c : shape.contours)
                    for (const QPointF &p : c) out << p.x() << p.y();
            std::sort(out.begin(), out.end());
            return out;
        };
        for (const auto &scene : {meme::thinkingFrame, meme::coolFrame}) {
            const auto a = numbers(scene(0)), b = numbers(scene(0.99999));
            QCOMPARE(a.size(), b.size());
            for (qsizetype i = 0; i < a.size(); ++i) QVERIFY(qAbs(a[i] - b[i]) < 0.01);
        }
    }

    void memeTonesMixTowardsBlackAndWhite()
    {
        QCOMPARE(meme::toned(QColor(255, 255, 255), -0.5), QColor(127, 127, 127));
        QCOMPARE(meme::toned(QColor(0x12, 0x34, 0x56), -1), QColor(0, 0, 0));
        QCOMPARE(meme::toned(QColor(0x12, 0x34, 0x56, 128), 1), QColor(255, 255, 255, 128));
    }

    /** LIMCORE_MEME_SHEETS=<folder>: contact sheets of both loops for checking them by eye. */
    void memeContactSheets()
    {
        const QString folder = qEnvironmentVariable("LIMCORE_MEME_SHEETS");
        if (folder.isEmpty()) QSKIP("LIMCORE_MEME_SHEETS isn't set");
        QDir().mkpath(folder);
        const auto sheet = [&](const QString &name, int frames, int columns, meme::Frame (*scene)(qreal)) {
            constexpr int cell = 192;
            QImage image(columns * cell, (frames + columns - 1) / columns * cell, QImage::Format_ARGB32_Premultiplied);
            image.fill(QColor(0x30, 0x30, 0x30));
            QPainter painter(&image);
            for (int k = 0; k < frames; ++k)
                meme::paint(&painter, scene(k / qreal(frames)), meme::originalColors(), QRectF(k % columns * cell, k / columns * cell, cell, cell));
            painter.end();
            QVERIFY(image.save(folder + name));
        };
        sheet(QStringLiteral("/think.png"), 12, 6, meme::thinkingFrame);
        sheet(QStringLiteral("/cool.png"), 12, 6, meme::coolFrame);
    }

    void addKeepsPlainUrlsAndDecodesEncodedOnes()
    {
        auto link = DeepLink::parse(QStringLiteral("happ://add/https://sub.example.com/s/abc?x=%2F"));
        QVERIFY(link && link->kind == DeepLink::Kind::Add);
        QCOMPARE(link->payload, QStringLiteral("https://sub.example.com/s/abc?x=%2F"));
        link = DeepLink::parse(QStringLiteral("limcore://add/https%3A%2F%2Fsub.example.com%2Fs%2Fabc"));
        QCOMPARE(link->payload, QStringLiteral("https://sub.example.com/s/abc"));
        link = DeepLink::parse(QStringLiteral("HAPP://add/vless://id@h:443#A"));
        QCOMPARE(link->payload, QStringLiteral("vless://id@h:443#A"));
        QVERIFY(!DeepLink::parse(QStringLiteral("happ://add/")));
    }

    void subscriptionAliasesDecodeOnce()
    {
        const QString url = QStringLiteral("https://sub.example.com/a+b%2Fc?sig=d+e%2Bf&k=v#name");
        const QString encoded = QStringLiteral("https%3a%2f%2fsub.example.com%2Fa+b%252Fc%3Fsig%3Dd%2Be%252Bf%26k%3Dv%23name");
        for (const QString &prefix : {QStringLiteral("happ://add/"), QStringLiteral("incy://add/"), QStringLiteral("INCY://import/")}) {
            for (const auto &payload : {url, encoded}) {
                const auto link = DeepLink::parse(prefix + payload);
                QVERIFY(link && link->kind == DeepLink::Kind::Add && link->withUi);
                QCOMPARE(link->payload, url);
            }
            QVERIFY(!DeepLink::parse(prefix));
        }
        QVERIFY(!DeepLink::parse(QStringLiteral("other://add/") + url));
        QVERIFY(!DeepLink::parse(QStringLiteral("happ://import/") + url));
        QVERIFY(!DeepLink::parse(QStringLiteral("incy://import?x=/") + url));
        QVERIFY(!DeepLink::parse(QStringLiteral("incy://import/happ://add/") + url));
        QVERIFY(!DeepLink::parse(QStringLiteral("incy://add/limcore%3A%2F%2Ftoggle")));
        QVERIFY(!DeepLink::parse(QStringLiteral("incy://disconnect_without_ui")));
        QVERIFY(!DeepLink::parse(QStringLiteral("incy://connect")));
        QVERIFY(!DeepLink::parse(QStringLiteral("incy://close")));
    }

    void vpnActionsWithAndWithoutUi()
    {
        auto link = DeepLink::parse(QStringLiteral("limcore://toggle"));
        QVERIFY(link->kind == DeepLink::Kind::Toggle && link->withUi);
        link = DeepLink::parse(QStringLiteral("happ://connect_without_ui"));
        QVERIFY(link->kind == DeepLink::Kind::Connect && !link->withUi);
        link = DeepLink::parse(QStringLiteral("happ://disconnect_without_ui/"));
        QVERIFY(link->kind == DeepLink::Kind::Disconnect && !link->withUi);
        link = DeepLink::parse(QStringLiteral("happ://close_without_ui"));
        QVERIFY(link->kind == DeepLink::Kind::Close && !link->withUi);
        QVERIFY(DeepLink::parse(QStringLiteral("happ://open"))->kind == DeepLink::Kind::Open);
        QVERIFY(DeepLink::parse(QStringLiteral("limcore://scan"))->kind == DeepLink::Kind::Scan);
    }

    void routingProfilesAndEncryptedLinks()
    {
        auto link = DeepLink::parse(QStringLiteral("happ://routing/add/eyJOYW1lIjoiQSJ9"));
        QVERIFY(link->kind == DeepLink::Kind::AddRouting && !link->activate);
        QCOMPARE(link->payload, QStringLiteral("eyJOYW1lIjoiQSJ9"));
        link = DeepLink::parse(QStringLiteral("happ://routing/onadd/eyJOYW1lIjoiQSJ9"));
        QVERIFY(link->kind == DeepLink::Kind::AddRouting && link->activate);
        QVERIFY(DeepLink::parse(QStringLiteral("happ://routing/off"))->kind == DeepLink::Kind::RoutingOff);
        QVERIFY(DeepLink::parse(QStringLiteral("happ://crypt3/abcdef"))->kind == DeepLink::Kind::Encrypted);
        QVERIFY(!DeepLink::parse(QStringLiteral("https://example.com")));
        QVERIFY(!DeepLink::parse(QStringLiteral("vless://id@h:443")));
    }

    void everyIconParsesIntoStrokesInsideItsViewport()
    {
        QVERIFY(Icons::paths().size() >= 61);
        for (auto it = Icons::paths().cbegin(); it != Icons::paths().cend(); ++it) {
            const auto &strokes = Icons::strokes(it.key());
            QVERIFY2(!strokes.isEmpty(), qPrintable(it.key()));
            for (const Stroke &s : strokes) {
                QCOMPARE(s.points.size(), MorphPlan::Points);
                for (const QPointF &p : s.points)
                    QVERIFY2(p.x() > -1 && p.x() < 25 && p.y() > -1 && p.y() < 25, qPrintable(it.key()));
            }
        }
    }

    void circlesAndArcsKeepTheirSize()
    {
        // "Circle" is r = 10 around the centre: every sampled point is 10 away from (12, 12).
        for (const QPointF &p : Icons::strokes(QStringLiteral("Circle")).first().points)
            QVERIFY(std::abs(std::hypot(p.x() - 12, p.y() - 12) - 10) < 0.05);
    }

    void morphPlansStartAndEndAtTheirIcons()
    {
        const auto &x = Icons::strokes(QStringLiteral("X"));
        const auto &check = Icons::strokes(QStringLiteral("Check"));
        const MorphPlan plan = MorphPlan::plan(x, check);
        // Check has one stroke, X two: one of X's strokes shrinks away.
        const auto start = plan.at(0), end = plan.at(1);
        QCOMPARE(start.size(), 2);
        int visibleAtEnd = 0;
        for (const auto &[points, alpha] : end)
            if (alpha > 0.5) {
                ++visibleAtEnd;
                QVERIFY(same(points, check.first().points) || same(QList<QPointF>(points.rbegin(), points.rend()), check.first().points));
            }
        QCOMPARE(visibleAtEnd, 1);
    }

    void aChevronTurnsInsteadOfMorphing()
    {
        // Down → up is the same stroke turned half round: the plan rotates it.
        const MorphPlan plan = MorphPlan::plan(Icons::strokes(QStringLiteral("ChevronDown")), Icons::strokes(QStringLiteral("ChevronUp")));
        const auto half = plan.at(0.5).first().first;
        // Mid-turn the chevron stands sideways: its points spread across x less than across y.
        qreal minX = 99, maxX = -99, minY = 99, maxY = -99;
        for (const QPointF &p : half) {
            minX = qMin(minX, p.x()); maxX = qMax(maxX, p.x());
            minY = qMin(minY, p.y()); maxY = qMax(maxY, p.y());
        }
        QVERIFY(maxY - minY > maxX - minX);
    }
    // B12: --connect / --disconnect / --toggle are the limcore:// links of the same name.
    void actionKeysBecomeDeepLinks()
    {
        const QStringList args = CommandLine::withActionLinks({QStringLiteral("--autostart"), QStringLiteral("--connect"), QStringLiteral("--toggle"), QStringLiteral("--disconnect")});
        QCOMPARE(args, (QStringList{QStringLiteral("--autostart"), QStringLiteral("limcore://connect"), QStringLiteral("limcore://toggle"), QStringLiteral("limcore://disconnect")}));
        QCOMPARE(DeepLink::parse(args[1])->kind, DeepLink::Kind::Connect);
        QCOMPARE(DeepLink::parse(args[2])->kind, DeepLink::Kind::Toggle);
        QCOMPARE(DeepLink::parse(args[3])->kind, DeepLink::Kind::Disconnect);
    }
    // C6: the Linux platform plugin chosen at start.
    void platformPluginFollowsTheSettingWhereTheSessionHasIt()
    {
        const QString none;
        // Default: XWayland where both exist, Qt's own choice otherwise.
        QCOMPARE(qpaPlatform(QStringLiteral("DEFAULT"), true, true, none), QStringLiteral("xcb"));
        QCOMPARE(qpaPlatform(QStringLiteral("DEFAULT"), false, true, none), QString());
        QCOMPARE(qpaPlatform(QString(), true, false, none), QString());
        QCOMPARE(qpaPlatform(QStringLiteral("WAYLAND"), true, true, none), QStringLiteral("wayland"));
        QCOMPARE(qpaPlatform(QStringLiteral("XCB"), true, false, none), QStringLiteral("xcb"));
        // A choice the session can't serve falls back to the default.
        QCOMPARE(qpaPlatform(QStringLiteral("WAYLAND"), true, false, none), QString());
        QCOMPARE(qpaPlatform(QStringLiteral("XCB"), false, true, none), QString());
        // QT_QPA_PLATFORM set by hand wins over everything.
        QCOMPARE(qpaPlatform(QStringLiteral("WAYLAND"), true, true, QStringLiteral("xcb")), QString());
    }
    // C13: the countdown on a subscription's card (qml/Format.js expiresIn).
    void subscriptionCountdownInDaysHoursMinutes()
    {
        QFile file(QStringLiteral(LIMCORE_QML_DIR "/Format.js"));
        QVERIFY(file.open(QIODevice::ReadOnly));
        QString code = QString::fromUtf8(file.readAll());
        code.remove(QStringLiteral(".pragma library"));
        QJSEngine engine;
        const QJSValue loaded = engine.evaluate(code);
        QVERIFY2(!loaded.isError(), qPrintable(loaded.toString()));
        const double now = 1'800'000'000'000.0;
        auto left = [&](double seconds, bool ru) {
            return engine.globalObject().property(QStringLiteral("expiresIn")).call({QJSValue(now / 1000 + seconds), QJSValue(now), QJSValue(ru)}).toString();
        };
        QCOMPARE(left(5 * 86400 + 7200, true), QStringLiteral("через 5 дн."));
        QCOMPARE(left(86400, false), QStringLiteral("in 1 day"));
        QCOMPARE(left(23 * 3600 + 3599, true), QStringLiteral("через 23 ч."));
        QCOMPARE(left(2 * 3600, false), QStringLiteral("in 2 hours"));
        QCOMPARE(left(59 * 60, true), QStringLiteral("через 59 мин."));
        QCOMPARE(left(20, false), QStringLiteral("in 1 minute"));  // under a minute still says one
        QCOMPARE(left(0, true), QString());
        QCOMPARE(left(-3600, true), QString());
    }
    // C11: About's «Сборка от»: a real date, no later than today and no earlier than this item.
    void buildDateIsTheCodesDate()
    {
        const QDate date = buildDate();
        QVERIFY(date.isValid());
        QVERIFY(date >= QDate(2026, 12, 3));
        QVERIFY(date <= QDate::currentDate().addDays(1));
    }
};

QTEST_GUILESS_MAIN(Ui)
#include "tst_ui.moc"
