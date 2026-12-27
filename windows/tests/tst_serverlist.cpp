#include "app/ServerListModel.h"
#include "data/ProviderHeaders.h"

#include <QFile>
#include <QJsonDocument>
#include <QTemporaryDir>
#include <QtTest>

using namespace limcore;

class ServerListTest : public QObject {
    Q_OBJECT

    QTemporaryDir m_temp;
    std::unique_ptr<ProfileRepository> repository;
    std::unique_ptr<Settings> settings;
    std::unique_ptr<ServerListModel> model;

    void load(const StoredData &data)
    {
        model.reset();
        repository.reset();
        settings.reset();
        const auto path = m_temp.filePath(QStringLiteral("settings.json"));
        QFile::remove(path);
        QFile file(m_temp.filePath(QStringLiteral("list.json")));
        QVERIFY(file.open(QIODevice::WriteOnly));
        QVERIFY(file.write(QJsonDocument(data.toJson()).toJson(QJsonDocument::Compact)) > 0);
        file.close();
        settings = std::make_unique<Settings>(path);
        repository = std::make_unique<ProfileRepository>(file.fileName(), DeviceIdentity{});
        model = std::make_unique<ServerListModel>(*repository, *settings);
    }

    static Profile server(QString id, QString name, QString group = {})
    {
        Profile p;
        p.id = id;
        p.name = name;
        p.address = QStringLiteral("server-") + id + QStringLiteral(".example");
        p.description = QStringLiteral("Note ") + id;
        p.xrayJson = QStringLiteral(R"({"outbounds":[{"protocol":"freedom"}]})");
        p.subscriptionId = group;
        return p;
    }

    QString id(int index) const { return model->data(model->index(index), ServerListModel::ProfileIdRole).toString(); }

private slots:
    void validatesSettingsBeforeSaving()
    {
        load({});
        auto valid = [&](const char *key, const char *text) {
            return settings->validText(QString::fromLatin1(key), QString::fromLatin1(text));
        };
        QVERIFY(valid("ping_url", "http://[::1]:8080/ok"));
        QVERIFY(valid("ping_url", "https://local.example/test?q=1"));
        for (const auto *url : {"http", "http://", "ftp://example.com", "https://local:0", "http://bad host"})
            QVERIFY(!valid("ping_url", url));
        QVERIFY(!valid("resolve_dns_domain", "http://host/example"));
        QVERIFY(valid("resolve_dns_domain", "https://host/dns-query"));
        QVERIFY(valid("vpn_dns", "192.168.10.1"));
        for (const auto *ip : {"127.1", "255.255.256.0", "8.8.8.8/8", "", "::1", "1.1.1.1."})
            QVERIFY(!valid("resolve_dns_ip", ip));
        QVERIFY(valid("fragment_length", "50-100"));
        QVERIFY(valid("fragment_interval", "0"));
        QVERIFY(valid("noise_delay", "1-1"));
        QVERIFY(valid("noise_range", "0-255"));
        QVERIFY(!valid("noise_range", "256"));
        for (const auto *range : {"10-9", "-1", "10-", "3-4-5", "100000", ""})
            QVERIFY(!valid("fragment_max_split", range));

        const auto before = settings->connectionSnapshot();
        auto invalid = before;
        invalid.insert(QStringLiteral("vpn_dns"), QStringLiteral("127.1"));
        QVERIFY(!settings->restoreConnectionSnapshot(invalid));
        QCOMPARE(settings->connectionSnapshot(), before);

        const auto url = settings->text(QStringLiteral("ping_url"));
        const auto ip = settings->text(QStringLiteral("resolve_dns_ip"));
        QVERIFY(!ProviderHeaders::applyAppSettings(*settings, {
            {QStringLiteral("check-url-via-proxy"), QStringLiteral("http")},
            {QStringLiteral("server-address-resolve-dns-ip"), QStringLiteral("1.2")},
            {QStringLiteral("fragmentation-length"), QStringLiteral("5-2")}}));
        QCOMPARE(settings->text(QStringLiteral("ping_url")), url);
        QCOMPARE(settings->text(QStringLiteral("resolve_dns_ip")), ip);
        QCOMPARE(settings->connectionSnapshot(), before);
        settings->set(QStringLiteral("ping_url"), QStringLiteral("http"));
        Settings reopened(m_temp.filePath(QStringLiteral("settings.json")));
        QCOMPARE(reopened.text(QStringLiteral("ping_url")), Settings::DefaultPingUrl);
    }

    void delaySortIsStableAndSamplesOnce()
    {
        StoredData data;
        QHash<QString, qint64> delays;
        constexpr int count = 10'000;
        for (int i = 0; i < count; ++i) {
            const QString key = QString::number(i);
            data.profiles << server(key, QStringLiteral("🇫🇮 Helsinki ") + key);
            delays.insert(key, (i * 331) % 521 - 2);
        }
        load(data);
        int reads = 0;
        model->ping = [&](const QString &key) { ++reads; return delays.value(key); };
        settings->set(QStringLiteral("sub_sort"), QStringLiteral("PING"));
        QCOMPARE(model->rowCount(), count + 1);
        qint64 previous = -1;
        int previousId = -1;
        for (int i = 1; i <= count; ++i) {
            const auto key = id(i);
            auto value = delays.value(key);
            if (value < 0) value = std::numeric_limits<qint64>::max();
            QVERIFY(value >= previous);
            if (value == previous) QVERIFY(key.toInt() > previousId);
            previous = value;
            previousId = key.toInt();
        }
        if (qEnvironmentVariableIsSet("LIMCORE_TEST_LIST_TIMES")) {
            QList<qint64> us;
            for (int i = 0; i < 38; ++i) {
                QElapsedTimer timer;
                timer.start();
                model->rebuild();
                if (i >= 7) us << timer.nsecsElapsed() / 1000;
            }
            std::sort(us.begin(), us.end());
            qInfo() << "10000 sorted rows, microseconds median/p90, reads per rebuild:" << us[15] << us[27] << reads / 39;
        }
        QCOMPARE(reads, count * (qEnvironmentVariableIsSet("LIMCORE_TEST_LIST_TIMES") ? 39 : 1));
    }

    void searchesNameAddressDescriptionAndFlag()
    {
        StoredData data;
        data.profiles << server(QStringLiteral("blue"), QStringLiteral("Helsinki 🇫🇮 42"))
                      << server(QStringLiteral("red"), QStringLiteral("Stockholm 🇸🇪"))
                      << server(QStringLiteral("black"), QStringLiteral("🇩🇪 Berlin"));
        load(data);
        for (const auto &term : {" HELSINKI ", "server-blue", "note BLUE", "Финляндия", "finland", "FI"}) {
            model->setFilter(QString::fromUtf8(term));
            QCOMPARE(model->rowCount(), 2);
            QCOMPARE(id(1), QStringLiteral("blue"));
        }
        QCOMPARE(model->data(model->index(1), ServerListModel::NameRole).toString(), QStringLiteral("Helsinki 42"));
        QCOMPARE(model->data(model->index(1), ServerListModel::FlagRole).toString(), QStringLiteral("fi"));
        model->setFilter(QStringLiteral("missing"));
        QCOMPARE(model->rowCount(), 0);
        QVERIFY(!model->empty());
        model->setFilter(QString());
        QCOMPARE(model->rowCount(), 4);
    }

    void collapseRespectsSearchSettingsAndDeletion()
    {
        StoredData data;
        Subscription sub;
        sub.id = QStringLiteral("one");
        sub.name = QStringLiteral("One");
        data.subscriptions << sub;
        data.profiles << server(QStringLiteral("one"), QStringLiteral("Berlin"), sub.id);
        load(data);
        settings->set(QStringLiteral("subscriptions_collapse"), true);
        model->setFilter(QStringLiteral("Berlin"));
        model->toggleAll();
        QVERIFY(settings->list(QStringLiteral("collapsed_groups")).isEmpty());
        model->setFilter({});
        model->toggleAll();
        QTRY_COMPARE_WITH_TIMEOUT(model->rowCount(), 1, 1500);
        QCOMPARE(settings->list(QStringLiteral("collapsed_groups")), QStringList{sub.id});
        settings->set(QStringLiteral("subscriptions_collapse"), false);
        model->toggleAll();
        QCOMPARE(model->rowCount(), 2);
        QCOMPARE(settings->list(QStringLiteral("collapsed_groups")), QStringList{sub.id});
        settings->set(QStringLiteral("subscriptions_collapse"), true);
        QCOMPARE(model->rowCount(), 1);
        repository->deleteSubscription(sub.id);
        QCOMPARE(model->rowCount(), 0);
        QVERIFY(settings->list(QStringLiteral("collapsed_groups")).isEmpty());
    }

    void liveDelaysReorderWithoutResettingTheView()
    {
        StoredData data;
        for (const auto &id : {QStringLiteral("one"), QStringLiteral("two"), QStringLiteral("three")}) data.profiles << server(id, id);
        load(data);
        QHash<QString, qint64> delays;
        model->ping = [&](const QString &key) { return delays.value(key, -2); };
        settings->set(QStringLiteral("sub_sort"), QStringLiteral("PING"));
        QSignalSpy changed(model.get(), &ServerListModel::dataChanged);
        QSignalSpy reset(model.get(), &ServerListModel::modelReset);
        delays.insert(QStringLiteral("three"), 90);
        model->updatePings();
        QCOMPARE(id(1), QStringLiteral("three"));
        QCOMPARE(changed.count(), 1);
        model->updatePings();
        QCOMPARE(changed.count(), 1);
        delays.insert(QStringLiteral("two"), 90);
        model->updatePings();
        QCOMPARE(id(1), QStringLiteral("two"));
        QCOMPARE(id(2), QStringLiteral("three"));
        QCOMPARE(id(3), QStringLiteral("one"));
        QCOMPARE(reset.count(), 0);
        model->setFilter(QStringLiteral("three"));
        model->updatePings();
        QCOMPARE(model->rowCount(), 2);
        QCOMPARE(id(1), QStringLiteral("three"));
    }

    void bulkDeleteWritesOneConsistentSnapshot()
    {
        StoredData data;
        Subscription sub;
        sub.id = QStringLiteral("provider");
        data.subscriptions << sub;
        for (int i = 0; i < 1000; ++i) data.profiles << server(QString::number(i), QString::number(i));
        data.profiles << server(QStringLiteral("keep"), QStringLiteral("Only provider"), sub.id);
        data.selectedProfileId = QStringLiteral("3");
        load(data);
        QSignalSpy changed(repository.get(), &ProfileRepository::dataChanged);
        QString previous;
        connect(model.get(), &ServerListModel::modelAboutToBeReset, this, [&] { previous = id(3); });
        repository->deleteManualServers();
        QCOMPARE(previous, QStringLiteral("0"));
        QCOMPARE(changed.count(), 1);
        QCOMPARE(model->rowCount(), 2);
        QCOMPARE(repository->data().selectedProfileId, QStringLiteral("keep"));
        repository->clearProfiles();
        QCOMPARE(model->rowCount(), 0);
        QCOMPARE(changed.count(), 2);
        ProfileRepository reread(m_temp.filePath(QStringLiteral("list.json")), {});
        QVERIFY(reread.data().profiles.isEmpty());
        QVERIFY(reread.data().subscriptions.isEmpty());
        QVERIFY(reread.data().selectedProfileId.isEmpty());
    }

    void menusUseTheSameGroupOrderAndSortingWithoutSearchOrCollapse()
    {
        StoredData data;
        Subscription byName;
        byName.id = QStringLiteral("first");
        byName.name = QStringLiteral("Personal");
        byName.sort = ServerSort::Name;
        Subscription byPing;
        byPing.id = QStringLiteral("favorite");
        byPing.pinned = true;
        byPing.sort = ServerSort::Ping;
        Subscription empty;
        empty.id = QStringLiteral("empty");
        data.subscriptions = {byName, byPing, empty};
        data.profiles = {server(QStringLiteral("b"), QStringLiteral("Beta"), byName.id),
                         server(QStringLiteral("slow"), QStringLiteral("Slow"), byPing.id),
                         server(QStringLiteral("manual-id"), QStringLiteral("Local")),
                         server(QStringLiteral("fast"), QStringLiteral("Fast"), byPing.id),
                         server(QStringLiteral("a"), QStringLiteral("Alpha"), byName.id)};
        load(data);
        model->ping = [](const QString &id) { return id == QLatin1String("fast") ? qint64(10) : qint64(30); };
        settings->set(QStringLiteral("desktop_reduce_motion"), true);
        model->toggleGroup(byPing.id);
        model->setFilter(QStringLiteral("Alpha"));
        QCOMPARE(model->rowCount(), 2);
        auto summaries = model->serverGroups();
        auto groups = model->serverGroups(true);
        QCOMPARE(groups.size(), 4);
        QCOMPARE(summaries.size(), groups.size());
        for (int i = 0; i < groups.size(); ++i) {
            auto summary = groups.at(i).toMap();
            auto list = summary.take(QStringLiteral("servers")).toList();
            QCOMPARE(summary, summaries.at(i).toMap());
            QCOMPARE(summary.value(QStringLiteral("count")).toInt(), list.size());
            QCOMPARE(list, model->serverEntries(summary.value(QStringLiteral("id")).toString()));
        }
        QCOMPARE(groups.at(0).toMap().value(QStringLiteral("id")).toString(), byPing.id);
        QCOMPARE(groups.at(3).toMap().value(QStringLiteral("id")).toString(), ServerListModel::ManualGroup);
        auto firstId = [&](const QString &group) { return model->serverEntries(group).value(0).toMap().value(QStringLiteral("id")).toString(); };
        QCOMPARE(firstId(byPing.id), QStringLiteral("fast"));
        QCOMPARE(firstId(byName.id), QStringLiteral("a"));
        QCOMPARE(firstId(QString()), QStringLiteral("b"));
        QCOMPARE(model->serverEntries({}).size(), data.profiles.size());
    }

    void intervalChangesWhileTheListIsOpen()
    {
        StoredData data;
        Subscription sub;
        sub.id = QStringLiteral("one");
        sub.name = QStringLiteral("One");
        sub.autoUpdate = true;
        sub.updateIntervalHours = 9;
        data.subscriptions << sub;
        load(data);
        settings->set(QStringLiteral("sub_interval_hours"), 0);
        QSignalSpy changed(model.get(), &ServerListModel::dataChanged);
        QVERIFY(changed.isValid());
        QCOMPARE(model->data(model->index(0), ServerListModel::AutoUpdateHoursRole).toInt(), 9);
        settings->set(QStringLiteral("sub_interval_hours"), 3);
        QVERIFY(!changed.isEmpty());
        QCOMPARE(model->data(model->index(0), ServerListModel::AutoUpdateHoursRole).toInt(), 3);
        settings->set(QStringLiteral("sub_auto_update"), false);
        QCOMPARE(model->data(model->index(0), ServerListModel::AutoUpdateHoursRole).toInt(), 0);
        settings->set(QStringLiteral("sub_interval_hours"), 0);
        settings->set(QStringLiteral("sub_auto_update"), true);
        repository->updateSubscription(sub.id, [](Subscription &s) { s.updateIntervalHours = 0; });
        QCOMPARE(model->data(model->index(0), ServerListModel::AutoUpdateHoursRole).toInt(), 24);
    }
};

QTEST_GUILESS_MAIN(ServerListTest)
#include "tst_serverlist.moc"
