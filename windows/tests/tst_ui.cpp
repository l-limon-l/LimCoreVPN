// DeepLinkTest of the Kotlin apps, and the icons the interface draws: every Lucide icon parses
// into strokes, and morph plans start and end at their icons.
#include "data/DeepLink.h"
#include "ui/Icons.h"

#include <QTest>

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
};

QTEST_GUILESS_MAIN(Ui)
#include "tst_ui.moc"
