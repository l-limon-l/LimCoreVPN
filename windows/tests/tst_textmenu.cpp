// happ-desktop.md B10: a right click on any text field asks for the edit menu; elsewhere the click
// goes on as before.
#include "ui/TextMenuFilter.h"

#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QQuickItem>
#include <QQuickWindow>
#include <QSignalSpy>
#include <QTest>

using namespace limcore;

class TextMenuTest : public QObject {
    Q_OBJECT

    QQmlApplicationEngine m_engine;
    QQuickWindow *m_window = nullptr;
    TextMenuFilter m_filter;

private slots:
    void initTestCase()
    {
        m_engine.loadData(R"(
            import QtQuick
            Window {
                width: 300; height: 200; visible: true
                property int rightClicks: 0
                TextInput { objectName: "field"; x: 10; y: 10; width: 120; height: 30; text: "abc" }
                Flickable {
                    x: 10; y: 60; width: 120; height: 60
                    TextEdit { objectName: "log"; width: 120; height: 60; readOnly: true; text: "line" }
                }
                TextInput { objectName: "off"; x: 10; y: 140; width: 120; height: 30; text: "x"; enabled: false }
                MouseArea {
                    x: 160; y: 10; width: 100; height: 100
                    acceptedButtons: Qt.RightButton
                    onPressed: rightClicks++
                }
            }
        )");
        QVERIFY(!m_engine.rootObjects().isEmpty());
        m_window = qobject_cast<QQuickWindow *>(m_engine.rootObjects().first());
        QVERIFY(m_window);
        QVERIFY(QTest::qWaitForWindowExposed(m_window));
        qApp->installEventFilter(&m_filter);
    }

    void rightClickOnAFieldAsksForTheMenu()
    {
        QSignalSpy spy(&m_filter, &TextMenuFilter::requested);
        QTest::mouseClick(m_window, Qt::RightButton, {}, QPoint(40, 20));
        QCOMPARE(spy.size(), 1);
        auto *target = spy.first().at(0).value<QQuickItem *>();
        QCOMPARE(target->objectName(), QStringLiteral("field"));
        QCOMPARE(spy.first().at(1).toReal(), 30.0);
        QCOMPARE(spy.first().at(2).toReal(), 10.0);
    }

    void readOnlyTextInsideAFlickableToo()
    {
        QSignalSpy spy(&m_filter, &TextMenuFilter::requested);
        QTest::mouseClick(m_window, Qt::RightButton, {}, QPoint(30, 80));
        QCOMPARE(spy.size(), 1);
        QCOMPARE(spy.first().at(0).value<QQuickItem *>()->objectName(), QStringLiteral("log"));
    }

    void otherClicksGoOn()
    {
        QSignalSpy spy(&m_filter, &TextMenuFilter::requested);
        QTest::mouseClick(m_window, Qt::LeftButton, {}, QPoint(40, 20));
        QTest::mouseClick(m_window, Qt::RightButton, {}, QPoint(40, 150));  // a disabled field
        QTest::mouseClick(m_window, Qt::RightButton, {}, QPoint(200, 50));
        QCOMPARE(spy.size(), 0);
        QCOMPARE(m_window->property("rightClicks").toInt(), 1);
    }
};

int main(int argc, char **argv)
{
    // No display needed: the clicks go to the window directly.
    if (!qEnvironmentVariableIsSet("QT_QPA_PLATFORM")) qputenv("QT_QPA_PLATFORM", "offscreen");
    QGuiApplication app(argc, argv);
    TextMenuTest test;
    return QTest::qExec(&test, argc, argv);
}

#include "tst_textmenu.moc"
