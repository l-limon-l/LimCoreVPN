// The self-test's routing part: profiles made through the owner picker and the name dialog,
// imported and replaced, copied, edited (geo URL, rules, tags), selected on their owner's page,
// the geo error dialog, and deleting them. Geo downloads write small generated files in test mode.
#include "app/SelfTest.h"

#include "app/AppController.h"

#include <QElapsedTimer>
#include <QQuickItem>
#include <QTest>
#include <QUrl>

namespace limcore {

namespace {

const QString TestOwner = RoutingStore::ServerList;
const QString TestSubscription = QStringLiteral("ui-subscription");
const QString TestProfile = QStringLiteral("SelfTest");

QString route(const QString &page, const QStringList &parts)
{
    QStringList encoded;
    for (const QString &p : parts) encoded << QString::fromLatin1(QUrl::toPercentEncoding(p));
    return page + QLatin1Char(':') + encoded.join(QLatin1Char('/'));
}

}  // namespace

QStringList SelfTest::routingRoutes() const
{
    return {
        route(QStringLiteral("routingOwner"), {TestOwner}),
        route(QStringLiteral("routingOwner"), {TestSubscription}),
        route(QStringLiteral("routingProfile"), {QStringLiteral("lib"), TestOwner, TestProfile}),
        route(QStringLiteral("routingRules"), {QStringLiteral("lib"), TestOwner, TestProfile}),
        route(QStringLiteral("routingList"), {QStringLiteral("lib"), TestOwner, TestProfile, QStringLiteral("proxy")}),
        route(QStringLiteral("routingTags"), {QStringLiteral("lib"), TestOwner, TestProfile, QStringLiteral("proxy"), QStringLiteral("geosite")}),
    };
}

bool SelfTest::waitFor(const std::function<bool()> &condition, int ms)
{
    QElapsedTimer timer;
    timer.start();
    while (!condition()) {
        if (timer.elapsed() > ms) return false;
        settle(100);
    }
    return true;
}

QObject *SelfTest::popupNamed(const char *objectName) const { return m_window->findChild<QObject *>(QLatin1String(objectName)); }

void SelfTest::routingFlows(const QString &page)
{
    if (page != QLatin1String("routing")) return;
    const QString where = QStringLiteral("Маршрутизация");
    RoutingManager *routing = m_app->routing();
    auto opened = [&](const char *name) {
        QObject *popup = popupNamed(name);
        return popup && popup->property("opened").toBool();
    };
    auto contentOf = [&](const char *name) -> QQuickItem * {
        QObject *popup = popupNamed(name);
        return popup ? qvariant_cast<QQuickItem *>(popup->property("contentItem")) : nullptr;
    };
    auto currentRoute = [&] { return m_window->property("settingsRoute").toString(); };
    auto rowNamed = [&](const QString &title) -> QQuickItem * {
        for (QQuickItem *row : find("RoutingProfileRow"))
            if (row->property("title").toString() == title) return row;
        return nullptr;
    };
    auto menuEntries = [&] {
        for (const auto &popup : openPopups())
            if (const auto entries = find("MenuEntry", popup.data()); !entries.isEmpty()) return entries;
        return QList<QQuickItem *>();
    };
    auto available = [&](const QString &owner, const QString &name) {
        const RoutingEntry *e = routing->entry(owner, name);
        return e && !e->notAvailable && !routing->downloading(e->profile.id);
    };

    // ---- The library's menu → owner picker → name dialog → the new profile's editor ----
    go(QStringLiteral("settings"), QStringLiteral("routing"));
    settle(400);
    if (QQuickItem *more = find("IconButton").value(0)) {
        click(more);
        settle(300);
        click(menuEntries().value(0));
        settle(400);
    }
    if (!opened("routingOwnerPicker")) return fail(where, QStringLiteral("«Добавить профиль маршрутизации» opens no owner picker"));
    const auto owners = find("NavRow", contentOf("routingOwnerPicker"));
    if (owners.size() < 2) fail(where, QStringLiteral("the owner picker lists %1 owners").arg(owners.size()));
    else pass(where, QStringLiteral("the owner picker lists the server list and the subscription"));
    click(owners.value(0));
    settle(400);
    if (!opened("routingNameDialog")) return fail(where, QStringLiteral("picking an owner opens no name dialog"));
    typeInto(find("InlineField", contentOf("routingNameDialog")).value(0), TestProfile);
    click(buttonWithText(QStringLiteral("Создать")));
    settle(600);
    if (routing->entry(TestOwner, TestProfile) && currentRoute().startsWith(QLatin1String("routingProfile:"))) pass(where, QStringLiteral("a profile is created and its editor opens"));
    else fail(where, QStringLiteral("creating a profile doesn't work (route %1)").arg(currentRoute()));
    if (waitFor([&] { return available(TestOwner, TestProfile); })) pass(where, QStringLiteral("the new profile's geo files arrive"));
    else fail(where, QStringLiteral("the new profile's geo files don't arrive"));

    // A taken name keeps the dialog open with the reason.
    m_app->askRouting(QStringLiteral("name"), {{QStringLiteral("ownerId"), TestOwner}});
    settle(400);
    typeInto(find("InlineField", contentOf("routingNameDialog")).value(0), TestProfile);
    click(buttonWithText(QStringLiteral("Создать")));
    settle(400);
    if (opened("routingNameDialog")) pass(where, QStringLiteral("a taken name keeps the name dialog"));
    else fail(where, QStringLiteral("a taken name closed the name dialog"));
    closePopups();

    // ---- A subscription without profiles: routing can't be switched on ----
    go(QStringLiteral("settings"), route(QStringLiteral("routingOwner"), {TestSubscription}));
    m_app->consumeMessage();
    for (QQuickItem *row : find("SwitchRow"))
        if (row->property("title").toString() == QStringLiteral("Включить маршрутизацию")) {
            click(row);
            settle(400);
            if (!row->property("checked").toBool() && !m_app->message().isEmpty()) pass(where, QStringLiteral("routing without profiles snaps back with a message"));
            else fail(where, QStringLiteral("routing turned on without profiles"));
        }

    // ---- Importing from the clipboard: owner picker, then replacing a profile of the same name ----
    m_app->copyText(m_app->exportRoutingProfile(TestOwner, TestProfile));
    m_app->importRouting(m_app->clipboardText());
    settle(400);
    if (!opened("routingOwnerPicker")) return fail(where, QStringLiteral("an import opens no owner picker"));
    click(find("NavRow", contentOf("routingOwnerPicker")).value(1));
    settle(600);
    if (routing->entry(TestSubscription, TestProfile) && currentRoute().contains(TestSubscription)) pass(where, QStringLiteral("an import goes into the chosen subscription and opens its editor"));
    else fail(where, QStringLiteral("the import didn't arrive"));
    waitFor([&] { return available(TestSubscription, TestProfile); });
    m_app->importRouting(m_app->clipboardText(), TestSubscription);
    settle(400);
    if (!opened("routingReplaceDialog")) fail(where, QStringLiteral("importing a taken name doesn't ask to replace it"));
    else {
        click(buttonWithText(QStringLiteral("Заменить")));
        settle(500);
        if (m_app->message().contains(QStringLiteral("обновлён"))) pass(where, QStringLiteral("«Заменить» updates the profile"));
        else fail(where, QStringLiteral("replacing says: ") + m_app->message());
    }
    waitFor([&] { return available(TestSubscription, TestProfile); });

    // ---- Copying from another subscription: the list, then the replace question (cancelled) ----
    m_app->askRouting(QStringLiteral("copy"), {{QStringLiteral("ownerId"), TestOwner}});
    settle(400);
    if (!opened("routingCopyDialog")) fail(where, QStringLiteral("the copy dialog doesn't open"));
    else {
        const auto choices = find("RadioRow", contentOf("routingCopyDialog"));
        if (choices.isEmpty()) fail(where, QStringLiteral("the copy dialog lists nothing"));
        else {
            click(choices.first());
            settle(300);
            click(buttonWithText(QStringLiteral("OK")));
            settle(400);
            if (opened("routingReplaceDialog")) pass(where, QStringLiteral("copying a taken name asks to replace it"));
            else fail(where, QStringLiteral("copying a taken name didn't ask"));
            if (QQuickItem *cancel = buttonWithText(QStringLiteral("Отмена"), contentOf("routingReplaceDialog"))) click(cancel);
            settle(400);
        }
        closePopups();
    }

    // ---- The library: rows open the editor; a right click offers «Удалить» ----
    go(QStringLiteral("settings"), QStringLiteral("routing"));
    const auto rows = find("RoutingProfileRow");
    if (rows.size() >= 2) pass(where, QStringLiteral("the library lists %1 profiles in their owners").arg(rows.size()));
    else fail(where, QStringLiteral("the library lists %1 profiles").arg(rows.size()));
    if (!rows.isEmpty()) {
        rightClick(rows.first());
        settle(300);
        const auto entries = menuEntries();
        if (entries.size() == 1 && entries.first()->property("text").toString() == QStringLiteral("Удалить")) pass(where, QStringLiteral("a right click offers «Удалить»"));
        else fail(where, QStringLiteral("the right-click menu has %1 entries").arg(entries.size()));
        closePopups();
        click(find("RoutingProfileRow").first());
        settle(500);
        if (currentRoute().startsWith(QLatin1String("routingProfile:lib/"))) pass(where, QStringLiteral("a library row opens the editor"));
        else fail(where, QStringLiteral("a library row doesn't open the editor"));
    }

    // ---- The server list's page: the radio selects, the row opens the editor ----
    m_app->createRoutingProfile(TestOwner, QStringLiteral("SelfTest 2"));
    waitFor([&] { return available(TestOwner, QStringLiteral("SelfTest 2")); });
    go(QStringLiteral("settings"), route(QStringLiteral("routingOwner"), {TestOwner}));
    if (QQuickItem *row = rowNamed(QStringLiteral("SelfTest 2"))) {
        click(row->findChild<QQuickItem *>(QStringLiteral("profileRadio")));
        settle(400);
        if (routing->store().owner(TestOwner)->selected == QStringLiteral("SelfTest 2")) pass(where, QStringLiteral("the radio selects a profile"));
        else fail(where, QStringLiteral("the radio doesn't select"));
        m_app->selectRoutingProfile(TestOwner, TestProfile);
        settle(300);
        if (QQuickItem *again = rowNamed(QStringLiteral("SelfTest 2"))) click(again);
        settle(500);
        if (currentRoute().startsWith(QLatin1String("routingProfile:owner/"))) pass(where, QStringLiteral("a row on the owner's page opens the editor"));
        else fail(where, QStringLiteral("the owner's row doesn't open the editor"));
    } else {
        fail(where, QStringLiteral("the owner's page doesn't list the new profile"));
    }

    // ---- The editor: an invalid geo URL is refused; the red row deletes ----
    go(QStringLiteral("settings"), route(QStringLiteral("routingProfile"), {QStringLiteral("owner"), TestOwner, QStringLiteral("SelfTest 2")}));
    QQuickItem *urlArea = nullptr;
    for (QQuickItem *item : find("QQuickMouseArea"))
        if (item->objectName() == QLatin1String("geoUrl")) { urlArea = item; break; }
    if (!urlArea) {
        // MouseAreas are found by their objectName, whatever their QML type name.
        std::function<void(QQuickItem *)> walk = [&](QQuickItem *item) {
            if (!urlArea && item->objectName() == QLatin1String("geoUrl") && item->isVisible()) urlArea = item;
            for (QQuickItem *child : item->childItems()) walk(child);
        };
        walk(m_window->contentItem());
    }
    if (!urlArea) fail(where, QStringLiteral("no geo URL to click"));
    else {
        click(urlArea);
        settle(300);
        QQuickItem *field = nullptr;
        for (QQuickItem *f : find("InlineField"))
            if (f->objectName() == QLatin1String("geoUrlField")) field = f;
        if (!field) fail(where, QStringLiteral("clicking the geo URL doesn't open a field"));
        else {
            typeInto(field, QStringLiteral("ftp.example"));
            m_app->consumeMessage();
            QTest::keyClick(m_window, Qt::Key_Return);
            settle(300);
            if (m_app->message() == QStringLiteral("Ссылка на geo ip неверная")) pass(where, QStringLiteral("an invalid geo URL is refused"));
            else fail(where, QStringLiteral("an invalid geo URL: ") + m_app->message());
            QTest::keyClick(m_window, Qt::Key_Escape);
        }
    }
    for (QQuickItem *row : find("SettingRow"))
        if (row->property("title").toString() == QStringLiteral("Удалить конфигурацию")) {
            // The toast of the refused URL sits over the page's bottom: let it go first.
            m_app->consumeMessage();
            settle(400);
            QPointer<QQuickItem> guard = row;
            click(row);
            settle(500);
            if (guard && routing->entry(TestOwner, QStringLiteral("SelfTest 2"))) QMetaObject::invokeMethod(row, "clicked");
            settle(500);
            break;
        }
    if (!routing->entry(TestOwner, QStringLiteral("SelfTest 2")) && currentRoute().startsWith(QLatin1String("routingOwner:"))) pass(where, QStringLiteral("«Удалить конфигурацию» deletes and goes back"));
    else fail(where, QStringLiteral("«Удалить конфигурацию» doesn't delete"));

    // ---- The list editor saves a second after typing ----
    go(QStringLiteral("settings"), route(QStringLiteral("routingList"), {QStringLiteral("lib"), TestOwner, TestProfile, QStringLiteral("direct")}));
    QQuickItem *area = nullptr;
    std::function<void(QQuickItem *)> findArea = [&](QQuickItem *item) {
        if (!area && item->objectName() == QLatin1String("rulesArea")) area = item;
        for (QQuickItem *child : item->childItems()) findArea(child);
    };
    findArea(m_window->contentItem());
    if (!area) fail(where, QStringLiteral("no rules text"));
    else {
        click(area);
        QTest::keyClick(m_window, Qt::Key_End, Qt::ControlModifier);
        QTest::keyClick(m_window, Qt::Key_Return);
        for (const QChar c : QStringLiteral("domain:selftest.example")) QTest::keyClick(m_window, c.toLatin1());
        settle(1500);
        if (m_app->routingRules(TestOwner, TestProfile, QStringLiteral("direct")).contains(QLatin1String("domain:selftest.example"))) pass(where, QStringLiteral("typed rules are saved"));
        else fail(where, QStringLiteral("typed rules aren't saved"));
    }

    if (area) {
        auto command = [&](int index) {
            for (auto *button : find("IconButton")) {
                if (button->objectName() != QLatin1String("rulesMore")) continue;
                if (!click(button)) return false;
                settle(320);
                auto items = menuEntries();
                if (items.size() <= index || !click(items[index])) return false;
                settle(400);
                return true;
            }
            return false;
        };
        const auto text = [area] { return area->property("text").toString(); };
        const auto original = text();
        const bool added = command(1);
        const auto once = text();
        if (added && command(1) && once.contains(QStringLiteral("10.0.0.0/8")) && once == text() && once.startsWith(original))
            pass(where, QStringLiteral("adding local networks twice keeps a single set"));
        else fail(where, QStringLiteral("local network menu duplicates entries or loses the draft"));
        if (command(0) && opened("replaceRuleList")) {
            QTest::keyClick(m_window, Qt::Key_Escape);
            settle(400);
            if (text() == once && !opened("replaceRuleList")) pass(where, QStringLiteral("cancelling clear keeps the list"));
            else fail(where, QStringLiteral("cancelling clear changes the list"));
        } else fail(where, QStringLiteral("clearing rules asks no question"));
        if (command(0) && opened("replaceRuleList")) {
            click(buttonWithText(QStringLiteral("Очистить")));
            settle(450);
            if (text().isEmpty() && m_app->routingRules(TestOwner, TestProfile, QStringLiteral("direct")).isEmpty())
                pass(where, QStringLiteral("confirmation clears only the selected list"));
            else fail(where, QStringLiteral("clear confirmation was ignored"));
        } else fail(where, QStringLiteral("clear confirmation did not reopen"));
        area->setProperty("text", original);
    }

    // ---- The tag picker: a click adds a tag (green), another takes it out; the search filters ----
    go(QStringLiteral("settings"), route(QStringLiteral("routingTags"), {QStringLiteral("lib"), TestOwner, TestProfile, QStringLiteral("proxy"), QStringLiteral("geosite")}));
    auto tagRows = [&] {
        QList<QQuickItem *> list;
        std::function<void(QQuickItem *)> walk = [&](QQuickItem *item) {
            if (item->objectName() == QLatin1String("tagRow") && item->isVisible() && item->width() > 1) list << item;
            for (QQuickItem *child : item->childItems()) walk(child);
        };
        walk(m_window->contentItem());
        return list;
    };
    waitFor([&] { return !tagRows().isEmpty(); });
    QList<QQuickItem *> tags = tagRows();
    if (tags.isEmpty()) fail(where, QStringLiteral("the tag picker lists no tags"));
    else {
        const QString tag = tags.first()->property("tag").toString();
        const bool before = tags.first()->property("chosen").toBool();
        click(tags.first());
        settle(400);
        tags = tagRows();
        const bool added = m_app->routingRules(TestOwner, TestProfile, QStringLiteral("proxy")).toLower().contains(tag.toLower());
        if (!tags.isEmpty() && tags.first()->property("chosen").toBool() != before && added != before) pass(where, QStringLiteral("a tag click adds %1 and marks it").arg(tag));
        else fail(where, QStringLiteral("a tag click doesn't toggle %1").arg(tag));
        if (!tags.isEmpty()) click(tags.first());
        settle(400);
        if (m_app->routingRules(TestOwner, TestProfile, QStringLiteral("proxy")).toLower().contains(tag.toLower()) == before) pass(where, QStringLiteral("a second click takes the tag out"));
        else fail(where, QStringLiteral("a second click doesn't take the tag out"));
        const int all = int(tagRows().size());
        for (QQuickItem *f : find("InlineField"))
            if (f->objectName() == QLatin1String("tagSearch")) typeInto(f, QStringLiteral("tele"));
        settle(300);
        const int filtered = int(tagRows().size());
        if (filtered > 0 && filtered < all) pass(where, QStringLiteral("the search filters the tags (%1 of %2)").arg(filtered).arg(all));
        else fail(where, QStringLiteral("the search shows %1 of %2 tags").arg(filtered).arg(all));
    }

    // A Loader can reuse the same tag picker. A stale geosite reply must not replace geoip.
    go(QStringLiteral("settings"), route(QStringLiteral("routingTags"), {QStringLiteral("lib"), TestOwner, TestProfile, QStringLiteral("proxy"), QStringLiteral("geoip")}));
    const auto firstHasPrefix = [&](const QString &prefix) {
        const auto rows = tagRows();
        return !rows.isEmpty() && rows.first()->property("tag").toString().startsWith(prefix);
    };
    if (waitFor([&] { return firstHasPrefix(QStringLiteral("geoip:")); })) {
        const auto tag = tagRows().first()->property("tag").toString();
        if (tag == QLatin1String("geoip:CN") && tagRows().size() == 4)
            pass(where, QStringLiteral("switching tag sources loads the IP list"));
        else fail(where, QStringLiteral("unexpected geoip result: ") + tag);
    } else fail(where, QStringLiteral("switching tag sources leaves an empty or stale list"));

    // ---- The geo error dialog: «Обновить» downloads and closes it; Esc cancels ----
    go(QStringLiteral("servers"));
    emit m_app->routingAsked(QStringLiteral("geoError"), {{QStringLiteral("text"), QStringLiteral("В geosite нет раздела для правила TYPO")}});
    settle(400);
    if (!opened("routingGeoDialog")) fail(where, QStringLiteral("the geo error dialog doesn't open"));
    else {
        pass(where, QStringLiteral("the geo error dialog opens"));
        closePopups();
        // «Запустить»: a connection without the profile (the self-test's core is missing, so it fails and says so).
        emit m_app->routingAsked(QStringLiteral("geoError"), {{QStringLiteral("text"), QStringLiteral("failed to load geosite.dat")}});
        settle(400);
        m_app->consumeMessage();
        m_app->connection()->clearError();
        click(buttonWithText(QStringLiteral("Запустить")));
        // Without a core (or the service TUN needs) the attempt ends early; it must answer either way.
        const bool answered = waitFor([&] {
            return m_app->message().contains(QStringLiteral("без маршрутизации")) || !m_app->connection()->error().isEmpty();
        }, 5000);
        if (answered && !opened("routingGeoDialog"))
            pass(where, QStringLiteral("«Запустить» connects without the profile: ") + (m_app->message().isEmpty() ? m_app->connection()->error() : m_app->message()));
        else fail(where, QStringLiteral("«Запустить» says: ") + m_app->message());
        m_app->connection()->disconnectNow();
        m_app->connection()->clearError();
        settle(500);
    }

    // ---- A right click deletes on the owner's page ----
    m_app->createRoutingProfile(TestOwner, QStringLiteral("SelfTest 3"));
    waitFor([&] { return available(TestOwner, QStringLiteral("SelfTest 3")); });
    go(QStringLiteral("settings"), route(QStringLiteral("routingOwner"), {TestOwner}));
    if (QQuickItem *row = rowNamed(QStringLiteral("SelfTest 3"))) {
        rightClick(row);
        settle(300);
        click(menuEntries().value(0));
        settle(400);
    }
    if (!routing->entry(TestOwner, QStringLiteral("SelfTest 3"))) pass(where, QStringLiteral("«Удалить» in the right-click menu deletes"));
    else fail(where, QStringLiteral("«Удалить» in the right-click menu doesn't delete"));
    m_app->copyText(QString());
}

}  // namespace limcore
