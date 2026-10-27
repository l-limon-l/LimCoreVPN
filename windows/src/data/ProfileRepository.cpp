#include "data/ProfileRepository.h"

#include "data/ProviderHeaders.h"
#include "parser/ShareUrl.h"

#include <QCryptographicHash>
#include <QDateTime>
#include <QFile>
#include <QJsonDocument>
#include <QLocale>
#include <QNetworkReply>
#include <QSaveFile>
#include <QSslConfiguration>
#include <QTimeZone>
#include <QTimer>
#include <QUuid>

namespace limcore {

namespace {

QString newId() { return QUuid::createUuid().toString(QUuid::WithoutBraces); }

QString hostOf(const QString &url) { return before(before(after(url, QStringLiteral("://"), url), QStringLiteral("/")), QStringLiteral(":")); }

}  // namespace

QString ProfileRepository::userAgent()
{
    return QStringLiteral("Happ/") + HappCompatVersion + QStringLiteral(" LimCore/") + QStringLiteral(LIMCORE_VERSION);
}

QString ProfileRepository::hwidOf(const QString &deviceId)
{
    return QString::fromLatin1(QCryptographicHash::hash(deviceId.toUtf8(), QCryptographicHash::Sha256).toHex().left(16));
}

std::optional<qint64> ProfileRepository::clockSkewSeconds(const QByteArray &dateHeader, qint64 nowMs)
{
    // RFC 9110 IMF-fixdate: "Sun, 06 Nov 1994 08:49:37 GMT".
    const QString text = QString::fromLatin1(dateHeader).trimmed();
    if (text.isEmpty()) return std::nullopt;
    QDateTime server = QLocale::c().toDateTime(text, QStringLiteral("ddd, dd MMM yyyy HH:mm:ss 'GMT'"));
    if (server.isValid()) server.setTimeZone(QTimeZone::UTC);
    else server = QDateTime::fromString(text, Qt::RFC2822Date);
    if (!server.isValid()) return std::nullopt;
    return nowMs / 1000 - server.toSecsSinceEpoch();
}

ProfileRepository::ProfileRepository(const QString &file, const DeviceIdentity &realDevice, QObject *parent)
    : QObject(parent), m_file(file), m_realDevice(realDevice)
{
    QFile f(file);
    if (f.open(QIODevice::ReadOnly)) m_data = StoredData::fromJson(QJsonDocument::fromJson(f.readAll()).object());
}

const Subscription *ProfileRepository::subscription(const QString &id) const
{
    for (const auto &s : m_data.subscriptions)
        if (s.id == id) return &s;
    return nullptr;
}

void ProfileRepository::mutate(const std::function<void(StoredData &)> &change)
{
    change(m_data);
    save();
    emit dataChanged();
}

void ProfileRepository::save() const
{
    QSaveFile f(m_file);
    if (!f.open(QIODevice::WriteOnly)) return;
    f.write(QJsonDocument(m_data.toJson()).toJson(QJsonDocument::Compact));
    f.commit();
}

void ProfileRepository::select(const QString &profileId)
{
    if (m_data.selectedProfileId == profileId) return;
    mutate([&](StoredData &d) { d.selectedProfileId = profileId; });
}

void ProfileRepository::fetch(const QString &url, const FetchOptions &options, Fetched done)
{
    QNetworkRequest request{QUrl(url)};
    request.setTransferTimeout(qBound(5, options.timeoutSeconds, 60) * 1000);
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::NoLessSafeRedirectPolicy);
    request.setRawHeader("User-Agent", (options.userAgent.trimmed().isEmpty() ? userAgent() : options.userAgent).toUtf8());
    request.setRawHeader("Accept", "*/*");
    if (options.sendHwid) {
        request.setRawHeader("x-hwid", options.device.hwid.toUtf8());
        if (options.hwidInCookie) request.setRawHeader("Cookie", "hwid=" + options.device.hwid.toUtf8());
    }
    request.setRawHeader("x-device-os", options.device.os.toUtf8());
    request.setRawHeader("x-ver-os", options.device.osVersion.toUtf8());
    request.setRawHeader("x-device-model", options.device.model.toUtf8());
    QNetworkReply *reply = m_network.get(request);
    // "Allow insecure": the user explicitly trusts this subscription's server whatever its certificate.
    if (options.allowInsecure) reply->ignoreSslErrors();
    connect(reply, &QNetworkReply::finished, this, [this, reply, done] {
        reply->deleteLater();
        const int code = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        // Any answer carries the server's time: a wrong system clock breaks VMess and REALITY.
        if (code > 0)
            if (const auto skew = clockSkewSeconds(reply->rawHeader("Date"), QDateTime::currentMSecsSinceEpoch())) emit serverClock(*skew);
        if (reply->error() != QNetworkReply::NoError && code == 0) {
            done({}, {}, reply->errorString());
            return;
        }
        if (code < 200 || code > 299) {
            // Remnawave says why it refused through its HWID headers.
            auto set = [reply](const char *name) { return reply->rawHeader(name).trimmed().toLower() == "true"; };
            if (set("x-hwid-max-devices-reached") || set("x-hwid-limit"))
                done({}, {}, QStringLiteral("Достигнут лимит устройств подписки: отвяжите лишнее устройство у провайдера"));
            else if (set("x-hwid-not-supported"))
                done({}, {}, QStringLiteral("Провайдер требует HWID: включите «Передавать HWID» в настройках подписки"));
            else
                done({}, {}, QStringLiteral("HTTP %1").arg(code));
            return;
        }
        QMap<QString, QString> headers;
        for (const auto &[name, value] : reply->rawHeaderPairs()) {
            const QString key = QString::fromLatin1(name);
            headers.insert(key, headers.contains(key) ? headers.value(key) + QLatin1Char(',') + QString::fromUtf8(value) : QString::fromUtf8(value));
        }
        done(QString::fromUtf8(reply->readAll()), headers, {});
    });
}

void ProfileRepository::addSubscription(const QString &url, Subscription options, Done done)
{
    // "Prohibit duplicates": the same URL updates the subscription that's already there.
    if (defaults().rejectDuplicates) {
        for (const auto &s : m_data.subscriptions)
            if (s.url == url) {
                refresh(s.id, std::move(done));
                return;
            }
    }
    options.id = newId();
    options.url = url;
    options.name = hostOf(url);
    const QString id = options.id;
    mutate([&](StoredData &d) { d.subscriptions << options; });
    refresh(id, [this, id, done](const QString &error) {
        if (!error.isEmpty()) deleteSubscription(id);
        if (done) done(error);
    });
}

void ProfileRepository::refresh(const QString &subscriptionId, Done done)
{
    const Subscription *found = subscription(subscriptionId);
    if (!found) {
        if (done) done(QStringLiteral("no subscription"));
        return;
    }
    const Subscription s = *found;
    const SubscriptionDefaults d = defaults();
    FetchOptions options;
    options.sendHwid = s.hwidRequired || s.sendHwid.value_or(d.sendHwid);
    options.hwidInCookie = s.hwidInCookie;
    options.allowInsecure = s.allowInsecure;
    options.timeoutSeconds = s.requestTimeoutSeconds.value_or(d.timeoutSeconds);
    options.userAgent = s.userAgent;
    // The subscription's own values first, then the app-wide ones, then the real device.
    options.device = m_realDevice.overriddenBy(d.device).overriddenBy({s.deviceHwid, s.deviceOs, s.deviceOsVersion, s.deviceModel});
    m_refreshing.insert(subscriptionId);
    emit refreshingChanged();
    auto finish = [this, subscriptionId, done](const QString &error) {
        m_refreshing.remove(subscriptionId);
        emit refreshingChanged();
        if (done) done(error);
    };
    fetch(s.url, options, [this, s, options, subscriptionId, finish](const QString &body, const QMap<QString, QString> &headers, const QString &error) {
        if (error.isEmpty()) {
            applyDownload(subscriptionId, body, headers, finish);
            return;
        }
        // The provider's fallback-url is tried when the main address is down or blocked.
        if (s.fallbackUrl.trimmed().isEmpty() || s.fallbackUrl == s.url) {
            finish(error);
            return;
        }
        fetch(s.fallbackUrl, options, [this, subscriptionId, finish](const QString &body2, const QMap<QString, QString> &headers2, const QString &error2) {
            if (!error2.isEmpty()) finish(error2);
            else applyDownload(subscriptionId, body2, headers2, finish);
        });
    });
}

void ProfileRepository::applyDownload(const QString &subscriptionId, const QString &body, const QMap<QString, QString> &headers, Done done)
{
    const Subscription *found = subscription(subscriptionId);
    if (!found) {
        done(QStringLiteral("no subscription"));
        return;
    }
    const Subscription before = *found;
    const auto servers = SubscriptionParser::parse(body);
    if (servers.isEmpty()) {
        done(QStringLiteral("В подписке нет поддерживаемых серверов"));
        return;
    }
    // "#name: value" lines of the body count as headers; real headers of the same name win.
    QMap<QString, QString> merged = SubscriptionParser::bodyParams(body);
    for (auto it = headers.cbegin(); it != headers.cend(); ++it) merged.insert(it.key().toLower(), it.value());
    SubscriptionMeta meta = SubscriptionParser::parseMeta(merged);
    meta.routingLinks = SubscriptionParser::routingLinks(body);
    if (meta.expandNow) emit expandRequested(subscriptionId);
    const Subscription updated = ProviderHeaders::apply(before, meta, QDateTime::currentMSecsSinceEpoch());
    mutate([&](StoredData &d) {
        QMap<QString, QStringList> oldIds;  // name → ids, in order
        QString selectedName;
        for (const auto &p : d.profiles)
            if (p.subscriptionId == subscriptionId) {
                oldIds[p.name] << p.id;
                if (p.id == d.selectedProfileId) selectedName = p.name;
            }
        QList<Profile> fresh;
        for (const auto &server : servers) {
            Profile p = toProfile(server, subscriptionId);
            if (!oldIds[p.name].isEmpty()) p.id = oldIds[p.name].takeFirst();
            fresh << p;
        }
        QList<Profile> kept;
        for (const auto &p : d.profiles)
            if (p.subscriptionId != subscriptionId) kept << p;
        if (selectedName.isEmpty()) {
            if (d.selectedProfileId.isEmpty() && !fresh.isEmpty()) d.selectedProfileId = fresh.first().id;
        } else {
            QString next = fresh.first().id;
            for (const auto &p : fresh)
                if (p.name == selectedName) {
                    next = p.id;
                    break;
                }
            d.selectedProfileId = next;
        }
        d.profiles = kept + fresh;
        for (auto &s : d.subscriptions)
            if (s.id == subscriptionId) s = updated;
    });
    if (onProviderHeaders) onProviderHeaders(updated, meta, before.updatedAt == 0);
    done({});
}

Profile ProfileRepository::toProfile(const ImportedServer &server, const QString &subscriptionId) const
{
    Profile p;
    p.id = newId();
    p.name = server.name;
    p.subscriptionId = subscriptionId;
    if (server.isJson()) {
        p.xrayJson = server.json;
        p.address = server.address;
        p.port = server.port;
        p.description = server.description;
        p.transport = server.transport;
    } else {
        p.outbound = server.outbound;
        p.address = server.outbound->address;
        p.port = server.outbound->port;
    }
    return p;
}

void ProfileRepository::updateSubscription(const QString &id, const std::function<void(Subscription &)> &change)
{
    mutate([&](StoredData &d) {
        for (auto &s : d.subscriptions)
            if (s.id == id) change(s);
    });
}

void ProfileRepository::deleteSubscription(const QString &id)
{
    mutate([&](StoredData &d) {
        d.subscriptions.removeIf([&](const Subscription &s) { return s.id == id; });
        d.profiles.removeIf([&](const Profile &p) { return p.subscriptionId == id; });
        if (!d.profile(d.selectedProfileId)) d.selectedProfileId = d.profiles.isEmpty() ? QString() : d.profiles.first().id;
    });
}

void ProfileRepository::deleteProfile(const QString &id)
{
    mutate([&](StoredData &d) {
        d.profiles.removeIf([&](const Profile &p) { return p.id == id; });
        if (d.selectedProfileId == id || !d.profile(d.selectedProfileId)) d.selectedProfileId = d.profiles.isEmpty() ? QString() : d.profiles.first().id;
    });
}

void ProfileRepository::import(const QString &text, std::function<void(int, const QString &)> done)
{
    const QString trimmed = text.trimmed();
    if (trimmed.startsWith(QLatin1String("http://")) || trimmed.startsWith(QLatin1String("https://"))) {
        const QString url = trimmed.split(QLatin1Char('\n')).first().trimmed();
        Subscription options;
        addSubscription(url, options, [this, url, done](const QString &error) {
            int count = 0;
            for (const auto &s : m_data.subscriptions)
                if (s.url == url)
                    for (const auto &p : m_data.profiles) count += p.subscriptionId == s.id;
            done(count, error);
        });
        return;
    }
    const auto servers = SubscriptionParser::parse(trimmed);
    if (servers.isEmpty()) {
        done(0, QStringLiteral("Не найдено поддерживаемых конфигураций"));
        return;
    }
    const bool rejectDuplicates = defaults().rejectDuplicates;
    QList<Profile> added;
    for (const auto &server : servers) {
        Profile p = toProfile(server, {});
        bool duplicate = false;
        if (rejectDuplicates)
            for (const auto &old : m_data.profiles)
                duplicate = duplicate || (old.subscriptionId.isEmpty() && old.outbound == p.outbound && old.xrayJson == p.xrayJson);
        if (!duplicate) added << p;
    }
    if (added.isEmpty()) {
        done(0, QStringLiteral("Эти серверы уже добавлены"));
        return;
    }
    mutate([&](StoredData &d) {
        d.profiles += added;
        d.selectedProfileId = added.first().id;
    });
    done(added.size(), {});
}

QString ProfileRepository::saveProfile(const QString &profileId, const QString &name, const QString &configJson)
{
    const auto servers = SubscriptionParser::parse(configJson);
    if (servers.size() != 1 || !servers.first().isJson()) return QStringLiteral("Нужна одна конфигурация Xray с разделом outbounds");
    const ImportedServer server = servers.first();
    mutate([&](StoredData &d) {
        for (auto &p : d.profiles) {
            if (p.id != profileId) continue;
            p.name = name.trimmed().isEmpty() ? server.name : name.trimmed();
            p.outbound.reset();
            p.xrayJson = server.json;
            p.address = server.address;
            p.port = server.port;
            if (!server.description.isEmpty()) p.description = server.description;
            p.transport = server.transport;
        }
    });
    return {};
}

}  // namespace limcore
