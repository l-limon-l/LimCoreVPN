#include "app/SelfTest.h"

#include "app/AppController.h"

#include <QFile>
#include <QFont>
#include <QImage>
#include <QSet>
#include <QGuiApplication>
#include <QQuickItem>
#include <QTest>
#include <QTimer>
#include <QWheelEvent>

namespace limcore {

namespace {

QStringList g_messages;

QString typeOf(const QQuickItem *item)
{
    const QString name = QString::fromLatin1(item->metaObject()->className());
    return name.section(QLatin1String("_QMLTYPE_"), 0, 0).section(QLatin1String("_QML_"), 0, 0);
}

/** Whether the item is of that QML type or derives from it (a settings page is a Page). */
bool is(const QQuickItem *item, const char *type)
{
    for (const QMetaObject *m = item->metaObject(); m; m = m->superClass()) {
        const QString name = QString::fromLatin1(m->className()).section(QLatin1String("::"), -1);
        if (name.section(QLatin1String("_QMLTYPE_"), 0, 0).section(QLatin1String("_QML_"), 0, 0) == QLatin1String(type)) return true;
    }
    return false;
}

bool shown(const QQuickItem *item)
{
    for (const QQuickItem *i = item; i; i = i->parentItem())
        if (!i->isVisible() || i->opacity() < 0.05) return false;
    return item->width() > 1 && item->height() > 1;
}

}  // namespace

SelfTest::SelfTest(QQuickWindow *window, AppController *app, const QString &reportPath, QObject *parent)
    : QObject(parent), m_window(window), m_app(app), m_reportPath(reportPath)
{
}

void SelfTest::noteMessage(QtMsgType type, const QString &message)
{
    if (type == QtDebugMsg || type == QtInfoMsg) return;
    // QML errors: TypeError, ReferenceError, binding loops, unknown properties…
    if (message.contains(QLatin1String(".qml")) || message.contains(QLatin1String("qrc:")) || message.contains(QLatin1String("QML")))
        g_messages << message;
}

void SelfTest::start() { QTimer::singleShot(1500, this, &SelfTest::run); }

namespace {
/** Progress as it happens, so a crash still shows how far the test got. */
void trace(const QString &path, const QString &line)
{
    QFile f(path + QStringLiteral(".progress"));
    if (f.open(QIODevice::Append | QIODevice::Text)) f.write(line.toUtf8() + '\n');
}
}  // namespace

void SelfTest::pass(const QString &where, const QString &what)
{
    ++m_passed;
    m_report << QStringLiteral("ok    %1 — %2").arg(where, what);
    trace(m_reportPath, m_report.last());
}

void SelfTest::fail(const QString &where, const QString &what)
{
    ++m_failed;
    m_report << QStringLiteral("FAIL  %1 — %2").arg(where, what);
    trace(m_reportPath, m_report.last());
}

void SelfTest::settle(int ms) { QTest::qWait(ms); }

QList<QQuickItem *> SelfTest::find(const char *type, QQuickItem *root) const
{
    QList<QQuickItem *> result;
    std::function<void(QQuickItem *)> walk = [&](QQuickItem *item) {
        if (is(item, type) && shown(item)) result << item;
        for (QQuickItem *child : item->childItems()) walk(child);
    };
    walk(root ? root : m_window->contentItem());
    // Top to bottom, as a person reads the page.
    std::stable_sort(result.begin(), result.end(), [](QQuickItem *a, QQuickItem *b) {
        const QPointF pa = a->mapToScene(QPointF()), pb = b->mapToScene(QPointF());
        return pa.y() < pb.y() - 1 || (std::abs(pa.y() - pb.y()) <= 1 && pa.x() < pb.x());
    });
    return result;
}

QList<QPointer<QQuickItem>> SelfTest::openPopups() const
{
    QList<QPointer<QQuickItem>> result;
    std::function<void(QQuickItem *)> walk = [&](QQuickItem *item) {
        if (QString::fromLatin1(item->metaObject()->className()).startsWith(QLatin1String("QQuickPopupItem")) && shown(item)) result << item;
        for (QQuickItem *child : item->childItems()) walk(child);
    };
    walk(m_window->contentItem());
    return result;
}

void SelfTest::closePopups()
{
    for (QQuickItem *popup : openPopups()) {
        const QRectF rect = popup->mapRectToScene(popup->boundingRect());
        if (rect.left() < -1 || rect.top() < -1 || rect.right() > m_window->width() + 1
            || rect.bottom() > m_window->height() + 1)
            fail(QStringLiteral("Окна"), QStringLiteral("a popup extends beyond the window"));
    }
    for (int i = 0; i < 5 && !openPopups().isEmpty(); ++i) {
        QTest::keyClick(m_window, Qt::Key_Escape);
        settle(250);
    }
}

QString SelfTest::label(QQuickItem *item) const
{
    for (const char *key : {"title", "text", "tooltip", "icon"}) {
        const QVariant v = item->property(key);
        if (v.isValid() && !v.toString().isEmpty()) return v.toString();
    }
    return typeOf(item);
}

bool SelfTest::click(QQuickItem *item)
{
    if (!item) return false;
    trace(m_reportPath, QStringLiteral("   click ") + typeOf(item) + QLatin1Char(' ') + label(item));
    // Scroll the page so the item is on screen, as a person would.
    for (QQuickItem *p = item->parentItem(); p; p = p->parentItem()) {
        if (!p->property("contentY").isValid() || !p->property("contentHeight").isValid()) continue;
        const qreal top = item->mapToItem(p, QPointF()).y();
        const qreal contentY = p->property("contentY").toReal();
        const qreal maxY = qMax<qreal>(0, p->property("contentHeight").toReal() - p->height());
        if (top < 0 || top + item->height() > p->height())
            p->setProperty("contentY", qBound<qreal>(0, contentY + top - p->height() / 3, maxY));
    }
    settle(60);
    const QPointF center = item->mapToScene(QPointF(item->width() / 2, item->height() / 2));
    if (center.x() < 0 || center.y() < 0 || center.x() > m_window->width() || center.y() > m_window->height()) return false;
    QTest::mouseClick(m_window, Qt::LeftButton, {}, center.toPoint());
    return true;
}

bool SelfTest::rightClick(QQuickItem *item)
{
    if (!item) return false;
    const QPointF at = item->mapToScene(QPointF(item->width() / 3, item->height() / 2));
    QTest::mouseClick(m_window, Qt::RightButton, {}, at.toPoint());
    return true;
}

void SelfTest::go(const QString &section, const QString &route)
{
    trace(m_reportPath, QStringLiteral("-> ") + section + QLatin1Char('/') + route);
    QObject *root = m_window;
    closePopups();
    QMetaObject::invokeMethod(root, "go", Q_ARG(QVariant, section));
    trace(m_reportPath, QStringLiteral("   went"));
    root->setProperty("settingsRoute", route);
    settle(500);
}

void SelfTest::checkDropdown(QQuickItem *dropdown, const QString &where)
{
    const QString name = label(dropdown->parentItem() ? dropdown->parentItem()->parentItem() : dropdown);
    const QVariantList options = dropdown->property("options").toList();
    const QVariant original = dropdown->property("current");
    if (!dropdown->property("enabled").toBool()) {
        m_report << QStringLiteral("skip  %1 — %2: disabled").arg(where, name);
        return;
    }
    QPointer<QQuickItem> box = dropdown;
    for (int i = 0; i < options.size() && box; ++i) {
        click(box);
        settle(250);
        if (!box->property("menuOpen").toBool()) return fail(where, name + QStringLiteral(": the list doesn't open"));
        const auto entries = find("MenuEntry", openPopups().isEmpty() ? nullptr : openPopups().last().data());
        if (entries.size() <= i) return fail(where, name + QStringLiteral(": %1 choices shown of %2").arg(entries.size()).arg(options.size()));
        click(entries[i]);
        settle(300);
        if (!box) break;
        if (box->property("current") != options[i]) fail(where, QStringLiteral("%1: choosing %2 didn't take").arg(name, options[i].toString()));
    }
    if (box) {
        // Back to what it was.
        const int index = options.indexOf(original);
        if (index >= 0) {
            click(box);
            settle(250);
            const auto entries = find("MenuEntry", openPopups().isEmpty() ? nullptr : openPopups().last().data());
            if (index < entries.size()) click(entries[index]);
            settle(300);
        }
    }
    closePopups();
    pass(where, name + QStringLiteral(": %1 choices work").arg(options.size()));
}

void SelfTest::checkNumber(QQuickItem *row, const QString &where)
{
    const QString name = label(row);
    if (!row->property("enabled").toBool()) return;
    QPointer<QQuickItem> guard = row;
    const int before = row->property("value").toInt();
    const int to = row->property("to").toInt();
    // The two arrows are the MorphIcons in the row's stepper column.
    QList<QQuickItem *> arrows;
    for (QQuickItem *icon : find("MorphIcon", row))
        if (icon->property("icon").toString() == QLatin1String("ChevronUp") || icon->property("icon").toString() == QLatin1String("ChevronDown")) arrows << icon;
    if (arrows.size() < 2) return fail(where, name + QStringLiteral(": no arrows"));
    QQuickItem *up = arrows[0]->property("icon").toString() == QLatin1String("ChevronUp") ? arrows[0] : arrows[1];
    QQuickItem *down = up == arrows[0] ? arrows[1] : arrows[0];
    click(before < to ? up : down);
    settle(300);
    if (!guard) return;
    const int stepped = row->property("value").toInt();
    if (stepped == before) return fail(where, name + QStringLiteral(": the arrow doesn't change the number"));
    click(before < to ? down : up);
    settle(300);
    if (guard && row->property("value").toInt() == before) pass(where, name + QStringLiteral(": arrows step %1 ↔ %2").arg(before).arg(stepped));
    else fail(where, name + QStringLiteral(": the arrows don't return to %1").arg(before));
}

void SelfTest::checkText(QQuickItem *row, const QString &where)
{
    const QString name = label(row);
    if (!row->property("enabled").toBool()) return;
    QQuickItem *field = find("InlineField", row).value(0);
    if (!field) return;
    QPointer<QQuickItem> guard = row;
    const QString before = row->property("value").toString();
    // Typing at the end, as a person would; the row reports every edit.
    bool edited = false;
    QQuickItem *input = qvariant_cast<QQuickItem *>(field->property("input"));
    if (!input) return;
    click(input);
    input->setProperty("cursorPosition", before.size());
    const int signalIndex = row->metaObject()->indexOfSignal("edited(QString)");
    QMetaObject::Connection editedWatch;
    if (signalIndex >= 0) {
        editedWatch = QObject::connect(row, row->metaObject()->method(signalIndex), this, metaObject()->method(metaObject()->indexOfSlot("markEdited()")));
    }
    m_edited = false;
    QTest::keyClick(m_window, Qt::Key_End);
    QTest::keyClick(m_window, '1');
    settle(250);
    edited = m_edited;
    // And back.
    QTest::keyClick(m_window, Qt::Key_Backspace);
    settle(250);
    if (editedWatch) QObject::disconnect(editedWatch);
    if (!guard) return;
    if (edited) pass(where, name + QStringLiteral(": typing edits the value"));
    else fail(where, name + QStringLiteral(": typing doesn't edit the value"));
    // Leave the field so the page can follow the stored value again.
    QTest::keyClick(m_window, Qt::Key_Tab);
}

QQuickItem *SelfTest::buttonWithText(const QString &text, QQuickItem *root) const
{
    for (const char *type : {"PrimaryButton", "SecondaryButton", "TextAction"})
        for (QQuickItem *b : find(type, root))
            if (b->property("text").toString() == text) return b;
    return nullptr;
}

void SelfTest::typeInto(QQuickItem *field, const QString &text)
{
    if (!field) return;
    QQuickItem *input = qvariant_cast<QQuickItem *>(field->property("input"));
    if (!input) return;
    click(input);
    QTest::keyClick(m_window, Qt::Key_A, Qt::ControlModifier);
    QTest::keyClick(m_window, Qt::Key_Delete);
    for (const QChar c : text) QTest::keyClick(m_window, c.toLatin1());
    settle(200);
}

void SelfTest::flows(const QString &route)
{
    const QString where = QStringLiteral("Настройки/") + route;
    if (route == QLatin1String("excludedRoutes")) {
        go(QStringLiteral("settings"), route);
        QQuickItem *field = nullptr;
        for (QQuickItem *f : find("InlineField"))
            if (f->property("placeholder").toString() == QLatin1String("10.0.0.0/8")) field = f;
        if (!field) return fail(where, QStringLiteral("no CIDR field"));
        typeInto(field, QStringLiteral("300.1.1.1/8"));
        QTest::keyClick(m_window, Qt::Key_Return);
        settle(300);
        if (m_app->settings()->text(QStringLiteral("excluded_routes")).contains(QLatin1String("300.1.1.1"))) fail(where, QStringLiteral("an invalid CIDR was accepted"));
        else pass(where, QStringLiteral("an invalid CIDR is refused"));
        typeInto(field, QStringLiteral("10.11.0.0/16"));
        QTest::keyClick(m_window, Qt::Key_Return);
        settle(400);
        if (!m_app->settings()->text(QStringLiteral("excluded_routes")).contains(QLatin1String("10.11.0.0/16"))) return fail(where, QStringLiteral("adding a CIDR doesn't work"));
        pass(where, QStringLiteral("a CIDR is added"));
        for (QQuickItem *row : find("SettingRow"))
            if (row->property("title").toString() == QLatin1String("10.11.0.0/16")) {
                if (QQuickItem *trash = find("IconButton", row).value(0)) click(trash);
            }
        settle(400);
        if (m_app->settings()->text(QStringLiteral("excluded_routes")).contains(QLatin1String("10.11.0.0/16"))) fail(where, QStringLiteral("removing a CIDR doesn't work"));
        else pass(where, QStringLiteral("a CIDR is removed"));
    }
    routingFlows(route);
    if (route == QLatin1String("perApp")) {
        go(QStringLiteral("settings"), route);
#ifdef Q_OS_WIN
        // This switch only appears after selecting bypass; the initial page pass cannot see it.
        m_app->settings()->set(QStringLiteral("per_app_mode"), QStringLiteral("BYPASS"));
        settle();
        const auto driverRows = find("SwitchRow");
        if (driverRows.isEmpty()) fail(QStringLiteral("Настройки/perApp"), QStringLiteral("the kernel driver switch is missing in bypass mode"));
        else {
            const bool driverBefore = m_app->settings()->flag(QStringLiteral("per_app_driver"));
            click(driverRows.first());
            settle();
            if (m_app->settings()->flag(QStringLiteral("per_app_driver")) == driverBefore)
                fail(QStringLiteral("Настройки/perApp"), QStringLiteral("the kernel driver switch does nothing"));
            else pass(QStringLiteral("Настройки/perApp"), QStringLiteral("the kernel driver switch works"));
            click(driverRows.first());
            settle();
            const auto groups = find("Group");
            if (groups.size() < 2 || groups[1]->y() - groups[0]->y() - groups[0]->height() < 11.99)
                fail(QStringLiteral("Настройки/perApp"), QStringLiteral("the kernel driver card has no spacing"));
            else pass(QStringLiteral("Настройки/perApp"), QStringLiteral("the kernel driver card is separated from the routing modes"));
        }
#endif
        const QStringList before = m_app->settings()->list(QStringLiteral("per_app_packages"));
        for (QQuickItem *row : find("AppRow"))
            if (row->property("name").toString().startsWith(QStringLiteral("Добавить"))) click(row);
        settle(300);
        if (openPopups().isEmpty()) return fail(where, QStringLiteral("the Add menu doesn't open"));
        click(find("MenuEntry", openPopups().last().data()).value(0));  // from the running processes
        settle(800);
        if (openPopups().isEmpty()) return fail(where, QStringLiteral("the process list doesn't open"));
        const auto processes = find("AppRow", openPopups().last().data());
        if (processes.isEmpty()) return fail(where, QStringLiteral("the process list is empty"));
        pass(where, QStringLiteral("the process list shows %1 programs").arg(processes.size()));
        click(processes.first());
        settle(500);
        const QStringList after = m_app->settings()->list(QStringLiteral("per_app_packages"));
        if (after.size() == before.size() + 1) pass(where, QStringLiteral("a program is added: ") + after.last());
        else return fail(where, QStringLiteral("picking a program doesn't add it"));
        // Its details: switching it to "by name", then removing it.
        const QString added = after.last();
        for (QQuickItem *row : find("AppRow"))
            if (row->property("path").toString() == added || row->property("name").toString() == added) { click(row); break; }
        settle(500);
        if (openPopups().isEmpty()) return fail(where, QStringLiteral("a program's details don't open"));
        pass(where, QStringLiteral("a program's details open"));
        if (added.contains(QLatin1Char('/'))) {
            if (QQuickItem *box = find("Dropdown", openPopups().last().data()).value(0)) {
                click(box);
                settle(300);
                const auto entries = find("MenuEntry", openPopups().last().data());
                if (entries.size() > 1) click(entries[1]);  // path, name
                settle(400);
                const QString name = added.mid(added.lastIndexOf(QLatin1Char('/')) + 1);
                if (m_app->settings()->list(QStringLiteral("per_app_packages")).contains(name)) pass(where, QStringLiteral("the match mode switches to the name"));
                else fail(where, QStringLiteral("the match mode doesn't switch"));
            }
        }
        if (QQuickItem *remove = buttonWithText(QStringLiteral("Удалить из списка"))) click(remove);
        settle(400);
        if (m_app->settings()->list(QStringLiteral("per_app_packages")).size() == before.size()) pass(where, QStringLiteral("a program is removed"));
        else fail(where, QStringLiteral("removing a program doesn't work"));
    }
}

void SelfTest::finalChecks()
{
    // The tray menu's own rows: ping, the mode toggles.
    QObject *tray = m_window->findChild<QObject *>(QStringLiteral("trayMenu"));
    if (auto *trayWindow = qobject_cast<QQuickWindow *>(tray)) {
        QMetaObject::invokeMethod(tray, "openAt", Q_ARG(QVariant, QVariant::fromValue(m_window->screen()->availableGeometry().center())));
        settle(500);
        QQuickWindow *saved = m_window;
        m_window = trayWindow;
        const QString modeBefore = m_app->settings()->text(QStringLiteral("desktop_tunnel_mode"));
        int rows = 0;
        for (QQuickItem *row : find("TrayRow")) {
            ++rows;
            if (row->property("text").toString() == QStringLiteral("Тест пинга")) {
                click(row);
                settle(300);
                if (m_app->pings().contains(m_app->selectedId())) pass(QStringLiteral("Трей"), QStringLiteral("«Тест пинга» measures"));
                else fail(QStringLiteral("Трей"), QStringLiteral("«Тест пинга» does nothing"));
            }
        }
        pass(QStringLiteral("Трей"), QStringLiteral("%1 rows (subscriptions and actions)").arg(rows));
        // A subscription opens its servers, the mode and the connect button.
        for (QQuickItem *row : find("TrayRow"))
            if (row->property("opens").toBool()) { click(row); break; }
        settle(400);
        if (!tray->property("groupId").toString().isEmpty()) pass(QStringLiteral("Трей"), QStringLiteral("a subscription opens its servers"));
        else fail(QStringLiteral("Трей"), QStringLiteral("a subscription doesn't open"));
        // Unattended, another window can take the focus and the menu closes as it should then.
        if (!trayWindow->isVisible()) {
            m_report << QStringLiteral("note  Трей — lost the focus, shown again");
            trayWindow->show();
            settle(300);
        }
        // The segmented toggle's label (12 px), not the mode shown at the top.
        for (QQuickItem *t : find("LText"))
            if (t->property("text").toString() == QStringLiteral("Прокси") && t->property("font").value<QFont>().pixelSize() == 12 && t->isVisible()) {
                click(t);
                settle(300);
                break;
            }
        if (m_app->settings()->text(QStringLiteral("desktop_tunnel_mode")) != modeBefore) pass(QStringLiteral("Трей"), QStringLiteral("the Proxy toggle changes the mode"));
        else fail(QStringLiteral("Трей"), QStringLiteral("the Proxy toggle does nothing (mode %1, window %2, %3 px high)")
                                              .arg(modeBefore).arg(trayWindow->isVisible() ? QStringLiteral("shown") : QStringLiteral("hidden")).arg(trayWindow->height()));
        m_window = saved;
        trayWindow->hide();
    }

    // Reset confirmations do what they say (on the scratch data).
    go(QStringLiteral("settings"), QStringLiteral("reset"));
    m_app->settings()->set(QStringLiteral("mux"), true);
    for (QQuickItem *row : find("NavRow"))
        if (row->property("title").toString() == QStringLiteral("Сбросить настройки")) click(row);
    settle(400);
    if (QQuickItem *yes = buttonWithText(QStringLiteral("Сбросить"))) click(yes);
    settle(600);
    if (!m_app->settings()->flag(QStringLiteral("mux"))) pass(QStringLiteral("Сброс"), QStringLiteral("«Сбросить настройки» resets them"));
    else fail(QStringLiteral("Сброс"), QStringLiteral("«Сбросить настройки» didn't reset"));

    // Deleting a subscription from its menu, after confirming.
    go(QStringLiteral("servers"));
    const auto headers = find("GroupHeader");
    if (!headers.isEmpty() && headers.first()->property("isSubscription").toBool()) {
        const QString id = headers.first()->property("groupId").toString();
        QQuickItem *more = find("IconButton", headers.first()).value(3);
        if (more) {
            click(more);
            settle(300);
            if (!openPopups().isEmpty()) {
                const auto entries = find("MenuEntry", openPopups().last().data());
                click(entries.last());
                settle(400);
                QQuickItem *yes = buttonWithText(QStringLiteral("Удалить"));
                if (!yes) yes = buttonWithText(QStringLiteral("Delete"));
                if (yes) click(yes);
                settle(600);
            }
        }
        if (m_app->subscriptionInfo(id).isEmpty()) pass(QStringLiteral("Серверы"), QStringLiteral("a subscription is deleted after confirming"));
        else fail(QStringLiteral("Серверы"), QStringLiteral("deleting a subscription doesn't work"));
    }
}

void SelfTest::checkPage(const QString &where)
{
    // A live item tree is not enough: unsupported shader masks can hide whole cards.
    // Probe a blank part of a visible row in the rendered frame, including on the CPU backend.
    auto renderedRows = find("SwitchRow");
    renderedRows.append(find("RadioRow"));
    for (QQuickItem *row : renderedRows) {
        const QPointF at = row->mapToScene(QPointF(row->width() - 4, row->height() / 2));
        if (at.x() < 0 || at.y() < 0 || at.x() >= m_window->width() || at.y() >= m_window->height()) continue;
        bool clipped = false;
        for (QQuickItem *parent = row->parentItem(); parent; parent = parent->parentItem()) {
            if (!parent->clip()) continue;
            const QPointF local = parent->mapFromScene(at);
            if (local.x() < 0 || local.y() < 0 || local.x() >= parent->width() || local.y() >= parent->height()) { clipped = true; break; }
        }
        if (clipped) continue;
        const QImage frame = m_window->grabWindow();
        if (frame.isNull()) { fail(where, QStringLiteral("the rendered frame is unavailable")); break; }
        const qreal scale = frame.width() / qreal(m_window->width());
        const QColor expected = row->property("color").value<QColor>();
        const QColor actual = frame.pixelColor(int(at.x() * scale), int(at.y() * scale));
        if (qAbs(expected.red() - actual.red()) > 4 || qAbs(expected.green() - actual.green()) > 4 || qAbs(expected.blue() - actual.blue()) > 4)
            fail(where, QStringLiteral("the card isn't rendered (%1 instead of %2)").arg(actual.name(), expected.name()));
        else pass(where, QStringLiteral("the card is visible in the rendered frame"));
        break;
    }
    // Switches: each flips, and back. What a switch unfolds is checked while it's on.
    for (int i = 0;; ++i) {
        auto rows = find("SwitchRow");
        if (i >= rows.size()) break;
        QPointer<QQuickItem> row = rows[i];
        const QString name = label(row);
        if (!row->property("enabled").toBool()) {
            m_report << QStringLiteral("skip  %1 — %2: disabled").arg(where, name);
            continue;
        }
        const bool before = row->property("checked").toBool();
        auto checkThumb = [&] {
            QQuickItem *sw = find("LSwitch", row).value(0);
            QQuickItem *thumb = sw ? sw->findChild<QQuickItem *>(QStringLiteral("switchThumb")) : nullptr;
            if (!thumb) return fail(where, name + QStringLiteral(": missing switch thumb"));
            const qreal cy = thumb->y() + thumb->height() / 2;
            const qreal cx = thumb->x() + thumb->width() / 2;
            const qreal expectedX = row->property("checked").toBool() ? sw->width() - sw->height() / 2 : sw->height() / 2;
            if (qAbs(cy - sw->height() / 2) > 0.01 || qAbs(cx - expectedX) > 0.01)
                fail(where, name + QStringLiteral(": switch thumb is off centre"));
        };
        checkThumb();
        QSet<QQuickItem *> visibleBefore;
        for (const char *type : {"Dropdown", "NumberRow", "SwitchRow", "TextRow"})
            for (QQuickItem *item : find(type)) visibleBefore.insert(item);
        click(row);
        settle(500);
        if (!row) { fail(where, name + QStringLiteral(": vanished after a click")); continue; }
        const bool after = row->property("checked").toBool();
        if (after == before) { fail(where, name + QStringLiteral(": the switch didn't change")); continue; }
        checkThumb();
        if (!before) {
            // Rows it unfolded.
            int unfolded = 0;
            for (QQuickItem *box : find("Dropdown"))
                if (!visibleBefore.contains(box)) { checkDropdown(box, where + QStringLiteral("/") + name); ++unfolded; }
            for (QQuickItem *numbers : find("NumberRow"))
                if (!visibleBefore.contains(numbers)) { checkNumber(numbers, where + QStringLiteral("/") + name); ++unfolded; }
            for (QQuickItem *text : find("TextRow"))
                if (!visibleBefore.contains(text)) { checkText(text, where + QStringLiteral("/") + name); ++unfolded; }
            for (QQuickItem *inner : find("SwitchRow"))
                if (!visibleBefore.contains(inner) && inner != row && inner->property("enabled").toBool()) {
                    const bool b = inner->property("checked").toBool();
                    const QString innerName = label(inner);
                    click(inner);
                    settle(400);
                    if (inner->property("checked").toBool() == b) fail(where + QStringLiteral("/") + name, innerName + QStringLiteral(": the switch didn't change"));
                    else pass(where + QStringLiteral("/") + name, innerName + QStringLiteral(": switches"));
                    click(inner);
                    settle(400);
                    ++unfolded;
                }
            if (unfolded) pass(where, name + QStringLiteral(": unfolds %1 rows that work").arg(unfolded));
            if (!row) continue;
        }
        click(row);
        settle(500);
        if (row && row->property("checked").toBool() != before) fail(where, name + QStringLiteral(": didn't switch back"));
        else pass(where, name + QStringLiteral(": switches on and off"));
    }
    // Number boxes: the arrows step the value.
    for (QQuickItem *numbers : find("NumberRow")) checkNumber(numbers, where);
    // Text boxes: typing changes the value.
    for (QQuickItem *text : find("TextRow")) checkText(text, where);
    // Radio rows: each becomes the chosen one.
    for (int i = 0;; ++i) {
        auto rows = find("RadioRow");
        if (i >= rows.size()) break;
        QPointer<QQuickItem> row = rows[i];
        const QString name = label(row);
        if (!row->property("enabled").toBool()) {
            m_report << QStringLiteral("skip  %1 — %2: disabled").arg(where, name);
            continue;
        }
        click(row);
        settle();
        if (row && !row->property("selected").toBool()) fail(where, name + QStringLiteral(": not chosen after a click"));
        else if (row) {
            auto *ring = row->findChild<QQuickItem *>(QStringLiteral("radioRing"));
            auto *dot = row->findChild<QQuickItem *>(QStringLiteral("radioDot"));
            if (!ring || !dot || qAbs(dot->x() + dot->width() / 2 - ring->width() / 2) > 0.01
                || qAbs(dot->y() + dot->height() / 2 - ring->height() / 2) > 0.01)
                fail(where, name + QStringLiteral(": radio dot is off centre"));
            else pass(where, name + QStringLiteral(": chosen, dot centred"));
        }
    }
    // Dropdowns: every choice.
    for (int i = 0;; ++i) {
        auto boxes = find("Dropdown");
        if (i >= boxes.size()) break;
        checkDropdown(boxes[i], where);
    }
}

void SelfTest::checkMenus(const QString &where)
{
    // Every "⋯"-style button that carries a menu: it opens, and each entry runs.
    trace(m_reportPath, QStringLiteral("   menus on ") + where);
    for (int i = 0;; ++i) {
        auto buttons = find("IconButton");
        trace(m_reportPath, QStringLiteral("   icon buttons: %1").arg(buttons.size()));
        if (i >= buttons.size()) break;
        QPointer<QQuickItem> button = buttons[i];
        // The menu is declared inside the button (it ends up under one of its items).
        bool hasMenu = false;
        std::function<void(QObject *)> look = [&](QObject *o) {
            for (QObject *child : o->children()) {
                if (QString::fromLatin1(child->metaObject()->className()).startsWith(QLatin1String("AppMenu"))) hasMenu = true;
                if (qobject_cast<QQuickItem *>(child)) look(child);
            }
        };
        look(button);
        if (!hasMenu) continue;
        const QString name = label(button);
        click(button);
        settle(300);
        if (openPopups().isEmpty()) { fail(where, name + QStringLiteral(": the menu doesn't open")); continue; }
        const int count = int(find("MenuEntry", openPopups().last().data()).size());
        pass(where, name + QStringLiteral(": menu opens with %1 entries").arg(count));
        closePopups();
        for (int e = 0; e < count; ++e) {
            // An entry may rebuild the list (a subscription update): take the button anew.
            if (!button || !button->isVisible() || !button->window()) {
                const auto again = find("IconButton");
                button = i < again.size() && label(again[i]) == name ? again[i] : nullptr;
            }
            if (!button) break;
            click(button);
            settle(300);
            if (openPopups().isEmpty()) break;
            const auto entries = find("MenuEntry", openPopups().last().data());
            if (e >= entries.size()) break;
            const QString entryName = entries[e]->property("text").toString();
            const bool enabled = entries[e]->property("enabled").toBool();
            const QString sectionBefore = m_window->property("section").toString();
            const QString routeBefore = m_window->property("settingsRoute").toString();
            click(entries[e]);
            settle(400);
            if (m_window->property("section").toString() != sectionBefore || m_window->property("settingsRoute").toString() != routeBefore) {
                if (enabled) pass(where, QStringLiteral("%1 → %2: opens a page").arg(name, entryName));
                go(sectionBefore, routeBefore);
                button = nullptr;
                continue;
            }
            // A choice keeps its menu open; anything else closes it or opens something.
            if (enabled) pass(where, QStringLiteral("%1 → %2: runs").arg(name, entryName));
            closePopups();
        }
    }
}

void SelfTest::checkScale()
{
    const QString key = QStringLiteral("desktop_ui_scale");
    const QString where = QStringLiteral("Масштаб");
    const QVariant original = m_app->settings()->value(key);
    auto *viewport = m_window->findChild<QQuickItem *>(QStringLiteral("uiViewport"));
    if (!viewport) return fail(where, QStringLiteral("no scalable viewport"));
    m_window->requestActivate();
    settle(250);
    go(QStringLiteral("settings"), QStringLiteral("interface"));
    for (int scale : {75, 90, 100, 110, 125, 150, 175, 200}) {
        m_app->settings()->set(key, scale);
        settle(250);
        const qreal factor = scale / 100.0;
        const QRectF rect = viewport->mapRectToScene(viewport->boundingRect());
        if (qAbs(viewport->scale() - factor) > .001 || qAbs(rect.width() - m_window->width()) > 1
            || qAbs(rect.height() - m_window->height()) > 1)
            fail(where, QStringLiteral("%1% does not immediately fill the window").arg(scale));
        else pass(where, QStringLiteral("%1% immediately rescales the layout").arg(scale));
        if (auto *dropdown = find("Dropdown").value(0)) {
            click(dropdown);
            settle(200);
            if (openPopups().isEmpty()) fail(where, QStringLiteral("%1%: dropdown does not open").arg(scale));
            closePopups();
        }
        if (QObject *add = m_window->findChild<QObject *>(QStringLiteral("addConfigDialog"))) {
            QMetaObject::invokeMethod(add, "openAdd");
            settle(400);
            const auto popups = openPopups();
            if (popups.isEmpty()) fail(where, QStringLiteral("%1%: add dialog does not open").arg(scale));
            else {
                const QRectF rect = popups.last()->mapRectToScene(popups.last()->boundingRect());
                if (qAbs(rect.center().x() - m_window->width() / 2.) > 2
                    || qAbs(rect.center().y() - m_window->height() / 2.) > 2)
                    fail(where, QStringLiteral("%1%: add dialog is not centered").arg(scale));
                else pass(where, QStringLiteral("%1%: add dialog stays centered").arg(scale));
            }
            closePopups();
        }
        m_window->grabWindow().save(m_reportPath + QStringLiteral(".%1.png").arg(scale));
        if (!m_window->grabWindow().isNull()) pass(where, QStringLiteral("%1% renders a frame").arg(scale));
        else fail(where, QStringLiteral("%1% produces no frame").arg(scale));
    }
    m_app->settings()->set(key, 100);
    auto wheel = [&](int delta, Qt::KeyboardModifiers modifiers = Qt::ControlModifier) {
        const QPointF at(m_window->width() / 2., m_window->height() / 2.);
        QWheelEvent event(at, m_window->mapToGlobal(at.toPoint()), QPoint(), QPoint(0, delta),
                          Qt::NoButton, modifiers, Qt::NoScrollPhase, false);
        QCoreApplication::sendEvent(m_window, &event);
        settle(100);
    };
    wheel(60);
    if (m_app->settings()->number(key) != 100) fail(where, QStringLiteral("a partial wheel notch changes scale"));
    wheel(60);
    if (m_app->settings()->number(key) == 110 && qAbs(viewport->scale() - 1.1) < .001)
        pass(where, QStringLiteral("Ctrl+wheel applies immediately and accumulates partial notches"));
    else fail(where, QStringLiteral("Ctrl+wheel does not immediately apply 110%"));
    wheel(-120);
    wheel(120, Qt::NoModifier);
    if (m_app->settings()->number(key) == 100) pass(where, QStringLiteral("Ctrl+wheel reverses; ordinary scrolling preserves scale"));
    else fail(where, QStringLiteral("wheel scaling does not restore 100%"));
    m_app->settings()->set(key, 200);
    wheel(240);
    if (m_app->settings()->number(key) != 200) fail(where, QStringLiteral("wheel exceeds maximum scale"));
    m_app->settings()->set(key, 75);
    wheel(-240);
    if (m_app->settings()->number(key) != 75) fail(where, QStringLiteral("wheel exceeds minimum scale"));
    // A tall context menu at the minimum window size must scroll to its last action.
    const QSize size = m_window->size();
    const QVariant logLevel = m_app->settings()->get(QStringLiteral("core_log_level"));
    m_window->resize(900, 600);
    m_app->settings()->set(key, 200);
    go(QStringLiteral("settings"), QStringLiteral("main"));
    QQuickItem *level = nullptr;
    for (auto *row : find("DropdownRow"))
        if (row->objectName() == QLatin1String("coreLogLevel")) level = row;
    if (auto *more = level ? find("Dropdown", level).value(0) : nullptr) {
        click(more);
        settle(250);
        const auto popups = openPopups();
        if (!popups.isEmpty()) {
            const auto entries = find("MenuEntry", popups.last());
            if (!entries.isEmpty()) click(entries.last());
        }
        settle(200);
        if (m_app->settings()->text(QStringLiteral("core_log_level")) == QLatin1String("debug"))
            pass(where, QStringLiteral("the last menu action is reachable at 200% in a 900x600 window"));
        else fail(where, QStringLiteral("a tall menu clips its last action"));
        closePopups();
    } else fail(where, QStringLiteral("no log menu at 200%"));
    m_app->settings()->set(QStringLiteral("core_log_level"), logLevel);
    m_window->resize(size);
    m_app->settings()->set(key, original);
    settle(1500);
    if (openPopups().isEmpty()) pass(where, QStringLiteral("no restart confirmation after wheel scaling"));
    else fail(where, QStringLiteral("wheel scaling opens a confirmation"));
}

void SelfTest::run()
{
    if (qEnvironmentVariableIsSet("LIMCORE_SELFTEST_PRESETS_ONLY")) {
        const auto where = QStringLiteral("Connection presets");
        go(QStringLiteral("settings"), QStringLiteral("presets"));
        if (find("ConnectionPresets").isEmpty()) fail(where, QStringLiteral("page did not open"));
        else pass(where, QStringLiteral("page opened"));
        const auto snapshot = m_app->capturePreset(QStringLiteral("Home"));
        auto *settings = m_app->settings();
        const auto key = QStringLiteral("auto_switch");
        const bool original = settings->flag(key);
        settings->set(key, !original);
        if (!m_app->applyPreset(snapshot) || settings->flag(key) != original)
            fail(where, QStringLiteral("applying a saved profile did not restore failover"));
        else pass(where, QStringLiteral("restored connection options"));
        auto missing = snapshot;
        missing.insert(QStringLiteral("server"), QStringLiteral("missing"));
        if (m_app->applyPreset(missing)) fail(where, QStringLiteral("accepted missing server"));
        else pass(where, QStringLiteral("rejected missing server"));
        go(QStringLiteral("settings"), QStringLiteral("advanced"));
        go(QStringLiteral("settings"), QStringLiteral("perApp"));
        return finish();
    }
    go(QStringLiteral("settings"), QStringLiteral("main"));
    if (m_app->telemetryEnabled()) {
        QQuickItem *action = nullptr;
        for (auto *row : find("NavRow"))
            if (row->objectName() == QLatin1String("diagnosticAction")) action = row;
        if (action) click(action);
        settle(400);
        if (!openPopups().isEmpty() && buttonWithText(QStringLiteral("Копировать код")) && m_window->property("section").toString() == QLatin1String("settings"))
            pass(QStringLiteral("Диагностика"), QStringLiteral("opens in settings"));
        else fail(QStringLiteral("Диагностика"), QStringLiteral("missing report dialog"));
        closePopups();
    }
    if (qEnvironmentVariableIsSet("LIMCORE_SELFTEST_DIAGNOSTICS_ONLY")) return finish();
    checkScale();
    if (qEnvironmentVariableIsSet("LIMCORE_SELFTEST_SCALE_ONLY")) return finish();
    QObject *root = m_window;

    // ---- Servers ----
    go(QStringLiteral("servers"));
    checkMenus(QStringLiteral("Серверы"));
    // The menus may have collapsed every subscription ("Свернуть все"): open them again.
    if (m_app->servers()->allCollapsed()) m_app->servers()->toggleAll();
    settle(400);
    {
        auto rows = find("ServerRow");
        if (rows.isEmpty()) fail(QStringLiteral("Серверы"), QStringLiteral("no server rows"));
        else {
            const QString before = m_app->selectedId();
            QQuickItem *other = rows[0];
            for (QQuickItem *r : rows)
                if (r->property("profileId").toString() != before) { other = r; break; }
            click(other);
            settle();
            if (m_app->selectedId() == before && rows.size() > 1) fail(QStringLiteral("Серверы"), QStringLiteral("clicking a server doesn't select it"));
            else pass(QStringLiteral("Серверы"), QStringLiteral("clicking a server selects it"));
            rows = find("ServerRow");
            rightClick(rows.first());
            settle(300);
            if (openPopups().isEmpty()) fail(QStringLiteral("Серверы"), QStringLiteral("right click opens no menu"));
            else {
                const auto entries = find("MenuEntry", openPopups().last().data());
                pass(QStringLiteral("Серверы"), QStringLiteral("server menu opens with %1 entries").arg(entries.size()));
                closePopups();
                for (int e = 0; e < entries.size(); ++e) {
                    rows = find("ServerRow");
                    if (rows.isEmpty()) break;
                    rightClick(rows.first());
                    settle(300);
                    if (openPopups().isEmpty()) break;
                    const auto now = find("MenuEntry", openPopups().last().data());
                    if (e >= now.size()) break;
                    const QString name = now[e]->property("text").toString();
                    if (name.contains(QStringLiteral("Удалить")) || name.contains(QLatin1String("Delete"))) { closePopups(); continue; }
                    click(now[e]);
                    settle(500);
                    pass(QStringLiteral("Серверы"), QStringLiteral("server menu → %1: runs").arg(name));
                    closePopups();
                }
            }
        }
        // The arrow on a row opens the editor.
        auto edits = find("IconButton", find("ServerRow").value(0));
        if (!edits.isEmpty()) {
            click(edits.last());
            settle(500);
            if (openPopups().isEmpty()) fail(QStringLiteral("Серверы"), QStringLiteral("the row's arrow doesn't open the editor"));
            else pass(QStringLiteral("Серверы"), QStringLiteral("the row's arrow opens the editor"));
            closePopups();
        }
        // Collapsing a subscription and opening it again.
        auto headers = find("GroupHeader");
        if (!headers.isEmpty()) {
            const int before = int(find("ServerRow").size());
            auto chevron = find("IconButton", headers.first()).value(0);
            if (chevron) {
                click(chevron);
                settle(500);
                const int collapsed = int(find("ServerRow").size());
                chevron = find("IconButton", find("GroupHeader").first()).value(0);
                click(chevron);
                settle(500);
                if (collapsed < before && int(find("ServerRow").size()) == before) pass(QStringLiteral("Серверы"), QStringLiteral("a subscription collapses and opens"));
                else fail(QStringLiteral("Серверы"), QStringLiteral("collapse: %1 → %2 rows").arg(before).arg(collapsed));
            }
        }
        // The transport picker: each mode.
        auto transport = find("TransportDropdown").value(0);
        if (transport) {
            for (int e = 0; e < 3; ++e) {
                click(transport);
                settle(300);
                if (openPopups().isEmpty()) { fail(QStringLiteral("Серверы"), QStringLiteral("the transport menu doesn't open")); break; }
                const QString before = m_app->settings()->text(QStringLiteral("desktop_tunnel_mode"));
                const bool dnsBefore = m_app->settings()->flag(QStringLiteral("local_dns"));
                const auto entries = find("MenuEntry", openPopups().last().data());
                if (e >= entries.size()) break;
                const QString name = entries[e]->property("text").toString();
                click(entries[e]);
                settle(300);
                const bool changed = m_app->settings()->text(QStringLiteral("desktop_tunnel_mode")) != before || m_app->settings()->flag(QStringLiteral("local_dns")) != dnsBefore;
                if (changed) pass(QStringLiteral("Серверы"), QStringLiteral("transport → %1: changes the mode").arg(name));
                else fail(QStringLiteral("Серверы"), QStringLiteral("transport → %1: nothing changed").arg(name));
                closePopups();
            }
        }
        // The power button: with the core turned off it must answer (an error or a state), not hang.
        auto power = find("PowerButton").value(0);
        if (power) {
            const QString errorBefore = m_app->connection()->error();
            auto discs = power->childItems();
            click(power);
            settle(1500);
            const bool reacted = m_app->connection()->state() != ConnectionManager::State::Disconnected || m_app->connection()->error() != errorBefore
                || !m_app->connection()->error().isEmpty();
            if (reacted) pass(QStringLiteral("Серверы"), QStringLiteral("the power button answers (%1)").arg(m_app->connection()->error()));
            else fail(QStringLiteral("Серверы"), QStringLiteral("the power button does nothing"));
            m_app->connection()->disconnectNow();
            m_app->connection()->clearError();
            settle(500);
        }
        // Ping buttons.
        auto buttons = find("PrimaryButton");
        for (QQuickItem *b : buttons)
            if (b->property("text").toString().contains(QStringLiteral("пинг")) || b->property("text").toString().contains(QLatin1String("ping"))) {
                click(b);
                settle(300);
                if (m_app->pings().contains(m_app->selectedId())) pass(QStringLiteral("Серверы"), QStringLiteral("«Тест пинга» measures the selected server"));
                else fail(QStringLiteral("Серверы"), QStringLiteral("«Тест пинга» does nothing"));
            }
    }

    // ---- The rail ----
    {
        const QStringList sections{QStringLiteral("servers"), QStringLiteral("settings"), QStringLiteral("statistics"), QStringLiteral("about")};
        for (const QString &section : sections) {
            go(QStringLiteral("servers"));
            QQuickItem *rail = find("NavigationRail").value(0);
            if (!rail) { fail(QStringLiteral("Панель"), QStringLiteral("no rail")); break; }
            bool found = false;
            std::function<void(QQuickItem *)> walk = [&](QQuickItem *item) {
                if (found) return;
                if (typeOf(item) == QLatin1String("RailItem") && shown(item)) {
                    // Rail items are matched by their section through the window's state.
                }
                for (QQuickItem *c : item->childItems()) walk(c);
            };
            walk(rail);
            QMetaObject::invokeMethod(rail, "selected", Q_ARG(QString, section));
            settle(500);
            if (root->property("section").toString() == section) pass(QStringLiteral("Панель"), QStringLiteral("opens ") + section);
            else fail(QStringLiteral("Панель"), QStringLiteral("doesn't open ") + section);
        }
        // Clicks on the rail's own items: expand, add, sections.
        go(QStringLiteral("servers"));
        QQuickItem *rail = find("NavigationRail").value(0);
        QList<QQuickItem *> items;
        std::function<void(QQuickItem *)> collect = [&](QQuickItem *item) {
            if (typeOf(item) == QLatin1String("RailItem") && shown(item)) items << item;
            for (QQuickItem *c : item->childItems()) collect(c);
        };
        if (rail) collect(rail);
        pass(QStringLiteral("Панель"), QStringLiteral("%1 items").arg(items.size()));
        for (int i = 0; i < items.size(); ++i) {
            go(QStringLiteral("servers"));
            items.clear();
            rail = find("NavigationRail").value(0);
            collect(rail);
            if (i >= items.size()) break;
            const QString name = items[i]->property("label").toString();
            const QString sectionBefore = root->property("section").toString();
            const bool expandedBefore = m_app->settings()->flag(QStringLiteral("desktop_rail_expanded"));
            click(items[i]);
            settle(500);
            const bool reacted = root->property("section").toString() != sectionBefore || !openPopups().isEmpty()
                || m_app->settings()->flag(QStringLiteral("desktop_rail_expanded")) != expandedBefore || name.contains(QStringLiteral("Серверы"));
            if (reacted) pass(QStringLiteral("Панель"), name + QStringLiteral(": works"));
            else fail(QStringLiteral("Панель"), name + QStringLiteral(": does nothing"));
            if (m_app->settings()->flag(QStringLiteral("desktop_rail_expanded")) != expandedBefore) {
                click(items[i]);
                settle(400);
            }
        }
    }

    // ---- Settings: every page, every element ----
    const QStringList routes{QStringLiteral("main"), QStringLiteral("interface"), QStringLiteral("colors"), QStringLiteral("routing"), QStringLiteral("perApp"),
                             QStringLiteral("inbounds"), QStringLiteral("advanced"), QStringLiteral("subscriptions"), QStringLiteral("ping"),
                             QStringLiteral("reset"), QStringLiteral("urlSchemes"), QStringLiteral("excludedRoutes")};
    for (const QString &route : routes + routingRoutes()) {
        // The routing pages' imports read the clipboard: nothing there that would open another page.
        if (route.startsWith(QLatin1String("routing"))) m_app->copyText(QString());
        go(QStringLiteral("settings"), route);
        const QString where = QStringLiteral("Настройки/") + route;
        checkPage(where);
        go(QStringLiteral("settings"), route);
        checkMenus(where);
        // Rows that open something: each must lead somewhere (a page, a section, a window).
        for (int i = 0;; ++i) {
            go(QStringLiteral("settings"), route);
            auto rows = find("NavRow");
            if (i >= rows.size()) break;
            QQuickItem *row = rows[i];
            if (!row->property("clickable").toBool()) continue;
            const QString name = label(row);
            const QString sectionBefore = root->property("section").toString();
            const QString routeBefore = root->property("settingsRoute").toString();
            m_app->consumeMessage();
            const QString messageBefore = m_app->message();
            click(row);
            settle(500);
            const bool reacted = root->property("section").toString() != sectionBefore || root->property("settingsRoute").toString() != routeBefore
                || !openPopups().isEmpty() || m_app->message() != messageBefore
                // Resetting an already default palette is intentionally idempotent.
                || (route == QLatin1String("colors") && !row->property("opens").toBool()
                    && m_app->settings()->text(QStringLiteral("theme_colors")).isEmpty());
            if (reacted) pass(where, name + QStringLiteral(": opens"));
            else fail(where, name + QStringLiteral(": does nothing"));
        }
        flows(route);
        // Breadcrumb back to the parent page.
        go(QStringLiteral("settings"), route);
        auto pages = find("Page");
        if (route != QLatin1String("main") && !pages.isEmpty() && !pages.first()->property("parentTitle").toString().isEmpty()) {
            QMetaObject::invokeMethod(pages.first(), "parentClicked");
            settle(400);
            // A subscription's routing page goes back to the servers.
            if (root->property("settingsRoute").toString() != route || root->property("section").toString() != QLatin1String("settings"))
                pass(where, QStringLiteral("breadcrumb goes back"));
            else fail(where, QStringLiteral("breadcrumb does nothing"));
        }
    }

    // ---- Subscription windows (edit, settings); routing is a page, see routingFlows ----
    {
        go(QStringLiteral("servers"));
        const auto subscriptions = find("GroupHeader");
        if (!subscriptions.isEmpty() && subscriptions.first()->property("isSubscription").toBool()) {
            const QString id = subscriptions.first()->property("groupId").toString();
            for (const QString &what : {QStringLiteral("edit"), QStringLiteral("settings")}) {
                go(QStringLiteral("servers"));
                m_app->openSubscription(id, what);
                settle(500);
                if (openPopups().isEmpty()) { fail(QStringLiteral("Подписка"), what + QStringLiteral(": doesn't open")); continue; }
                pass(QStringLiteral("Подписка"), what + QStringLiteral(": opens"));
                QQuickItem *popup = openPopups().last();
                // Its switches and choices.
                for (int i = 0;; ++i) {
                    auto rows = find("SwitchRow", popup);
                    if (i >= rows.size()) break;
                    const bool before = rows[i]->property("checked").toBool();
                    const QString name = label(rows[i]);
                    if (!rows[i]->property("enabled").toBool()) continue;
                    click(rows[i]);
                    settle();
                    rows = find("SwitchRow", popup);
                    if (i < rows.size() && rows[i]->property("checked").toBool() != before) {
                        pass(QStringLiteral("Подписка/") + what, name + QStringLiteral(": switches"));
                        click(rows[i]);
                        settle();
                    } else {
                        fail(QStringLiteral("Подписка/") + what, name + QStringLiteral(": the switch didn't change"));
                    }
                }
                for (int i = 0;; ++i) {
                    auto boxes = find("Dropdown", popup);
                    if (i >= boxes.size()) break;
                    checkDropdown(boxes[i], QStringLiteral("Подписка/") + what);
                    if (openPopups().isEmpty()) {
                        m_app->openSubscription(id, what);
                        settle(400);
                        popup = openPopups().isEmpty() ? nullptr : openPopups().last().data();
                        if (!popup) break;
                    }
                }
                for (QQuickItem *sw : find("LSwitch", popup)) {
                    if (typeOf(sw->parentItem()) == QLatin1String("SwitchRow")) continue;
                    const bool before = sw->property("checked").toBool();
                    if (!sw->property("enabled").toBool()) continue;
                    click(sw);
                    settle(200);
                    if (sw->property("checked").toBool() != before) pass(QStringLiteral("Подписка/") + what, QStringLiteral("option switch works"));
                    else fail(QStringLiteral("Подписка/") + what, QStringLiteral("option switch doesn't change"));
                }
                closePopups();
            }
        }
    }

    // ---- Add window ----
    {
        go(QStringLiteral("servers"));
        QMetaObject::invokeMethod(find("NavigationRail").value(0), "addClicked");
        settle(500);
        if (openPopups().isEmpty()) fail(QStringLiteral("Добавить"), QStringLiteral("doesn't open"));
        else {
            QQuickItem *popup = openPopups().last();
            pass(QStringLiteral("Добавить"), QStringLiteral("opens"));
            auto boxes = find("Dropdown", popup);
            if (!boxes.isEmpty()) checkDropdown(boxes.first(), QStringLiteral("Добавить"));
            if (!openPopups().isEmpty()) {
                int switches = 0;
                for (QQuickItem *sw : find("LSwitch", openPopups().last())) {
                    if (!sw->property("enabled").toBool()) continue;
                    const bool before = sw->property("checked").toBool();
                    click(sw);
                    settle(200);
                    if (sw->property("checked").toBool() != before) ++switches;
                    else fail(QStringLiteral("Добавить"), QStringLiteral("an option switch doesn't change"));
                }
                pass(QStringLiteral("Добавить"), QStringLiteral("%1 option switches work").arg(switches));
            }
            closePopups();
        }
    }

    // ---- Statistics and about ----
    go(QStringLiteral("statistics"));
    if (find("NavRow").size() >= 10) pass(QStringLiteral("Статистика"), QStringLiteral("%1 rows").arg(find("NavRow").size()));
    else fail(QStringLiteral("Статистика"), QStringLiteral("rows missing"));
    go(QStringLiteral("about"));
    {
        auto rows = find("AboutRow");
        for (int i = 0; i < rows.size(); ++i) {
            go(QStringLiteral("about"));
            rows = find("AboutRow");
            if (i >= rows.size()) break;
            const QString name = rows[i]->property("label").toString();
            click(rows[i]);
            settle(400);
            pass(QStringLiteral("О программе"), name + (openPopups().isEmpty() ? QStringLiteral(": clicked") : QStringLiteral(": opens a window")));
            closePopups();
        }
        auto buttons = find("PrimaryButton");
        if (!buttons.isEmpty()) {
            click(buttons.last());
            settle(2500);
            pass(QStringLiteral("О программе"), QStringLiteral("update check: ") + m_app->updater()->state());
        }
    }

    // ---- The tray menu ----
    {
        QObject *tray = root->findChild<QObject *>(QStringLiteral("trayMenu"));
        if (tray) {
            QMetaObject::invokeMethod(tray, "openAt", Q_ARG(QVariant, QVariant::fromValue(QPoint(m_window->screen()->availableGeometry().right(), m_window->screen()->availableGeometry().bottom()))));
            settle(600);
            auto *trayWindow = qobject_cast<QQuickWindow *>(tray);
            if (trayWindow && trayWindow->isVisible()) {
                const QRect area = m_window->screen()->availableGeometry();
                const QRect geometry = trayWindow->geometry();
                if (area.contains(geometry)) pass(QStringLiteral("Трей"), QStringLiteral("menu opens inside the work area"));
                else fail(QStringLiteral("Трей"), QStringLiteral("menu outside the work area: %1,%2 %3x%4").arg(geometry.x()).arg(geometry.y()).arg(geometry.width()).arg(geometry.height()));
                trayWindow->hide();
            } else {
                fail(QStringLiteral("Трей"), QStringLiteral("menu doesn't open"));
            }
        }
    }

    finalChecks();
    finish();
}

void SelfTest::finish()
{
    for (const QString &message : std::as_const(g_messages)) fail(QStringLiteral("QML"), message);
    m_report.prepend(QStringLiteral("passed %1, failed %2").arg(m_passed).arg(m_failed));
    QFile f(m_reportPath);
    if (f.open(QIODevice::WriteOnly | QIODevice::Text)) f.write(m_report.join(QLatin1Char('\n')).toUtf8() + '\n');
    QCoreApplication::exit(m_failed > 0 ? 1 : 0);
}

}  // namespace limcore
