#pragma once

#include <QObject>
#include <QPointer>
#include <QQuickWindow>
#include <QStringList>
#include <functional>

class QQuickItem;

namespace limcore {

class AppController;

/**
 * LIMCORE_SELFTEST=<report file>: the app clicks through its own interface, the way a person
 * would — every section, every settings page, and on each page every switch, radio row,
 * dropdown (and each of its choices), row that opens something, button and menu entry — and
 * checks that each one did what it should (a switch flipped, a page or menu opened, a choice
 * was taken) without QML errors. Runs on a scratch copy of the data with side effects that
 * leave the app (UAC, browser, quitting, the core) turned off. The report lists every element
 * and its result; the app exits with the number of failures.
 */
class SelfTest : public QObject {
    Q_OBJECT

public:
    SelfTest(QQuickWindow *window, AppController *app, const QString &reportPath, QObject *parent = nullptr);
    void start();

    /** Call from the Qt message handler: QML warnings and errors count as failures. */
    static void noteMessage(QtMsgType type, const QString &message);

private slots:
    void markEdited() { m_edited = true; }

private:
    void run();
    void checkScale();
    void finish();
    void checkPage(const QString &where);
    void checkMenus(const QString &where);
    void checkDropdown(QQuickItem *dropdown, const QString &where);
    void checkNumber(QQuickItem *row, const QString &where);
    void checkText(QQuickItem *row, const QString &where);
    /** Whole tasks on a page: add and remove a CIDR, save a routing profile, pick a program… */
    void flows(const QString &route);
    /** The routing pages (SelfTestRouting.cpp): profiles made, imported, edited, copied and deleted through their dialogs. */
    void routingFlows(const QString &route);
    /** The routing pages with the profiles routingFlows("routing") makes, for the page-by-page checks. */
    QStringList routingRoutes() const;
    /** Waits up to [ms] for [condition]. */
    bool waitFor(const std::function<bool()> &condition, int ms = 3000);
    /** A Popup (dialog) of the window by its objectName. */
    QObject *popupNamed(const char *objectName) const;
    /** The tray menu, a reset and deleting a subscription, last as they change the most. */
    void finalChecks();
    QQuickItem *buttonWithText(const QString &text, QQuickItem *root = nullptr) const;
    void typeInto(QQuickItem *field, const QString &text);
    bool click(QQuickItem *item);
    bool rightClick(QQuickItem *item);
    void settle(int ms = 350);
    QList<QQuickItem *> find(const char *type, QQuickItem *root = nullptr) const;
    QList<QPointer<QQuickItem>> openPopups() const;
    void closePopups();
    void go(const QString &section, const QString &route = QStringLiteral("main"));
    QString label(QQuickItem *item) const;
    void pass(const QString &where, const QString &what);
    void fail(const QString &where, const QString &what);

    QQuickWindow *m_window;
    AppController *m_app;
    QString m_reportPath;
    QStringList m_report;
    int m_passed = 0;
    int m_failed = 0;
    bool m_edited = false;
};

}  // namespace limcore
