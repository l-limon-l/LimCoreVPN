#include "data/ProfileRepository.h"

#include "data/ProviderHeaders.h"
#include "core/AppLog.h"
#include "core/Lang.h"
#include "data/SubscriptionChoices.h"
#include "parser/ManualLinks.h"
#include "parser/ShareUrl.h"

#include <QCryptographicHash>
#include <QDateTime>
#include <QFile>
#include <QFutureWatcher>
#include <QtConcurrent/QtConcurrentRun>
#include <QJsonDocument>
#include <QLocale>
#include <QNetworkReply>
#include <QSaveFile>
#include <QSet>
#include <QSslConfiguration>
#include <QTimeZone>
#include <QTimer>
#include <QUuid>

namespace limcore {

namespace {

QString newId() { return QUuid::createUuid().toString(QUuid::WithoutBraces); }

// Full equality, including settings that are not shown in the server list.
// Prefixes distinguish a raw Xray document from a parsed outbound.
QByteArray configKey(const std::optional<Outbound> &outbound, const QString &json)
{
    if (outbound) return "L" + QJsonDocument(outbound->toJson()).toJson(QJsonDocument::Compact);
    return "J" + json.toUtf8();
}

QString superseded()
{
    return Lang::t(QStringLiteral("Подписка изменена или удалена"), QStringLiteral("Subscription changed or removed"));
}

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
    if (m_data.selectedProfileId == profileId || !m_data.profile(profileId)) return;
    mutate([&](StoredData &d) { d.selectedProfileId = profileId; });
}

namespace SubscriptionErrors {

QString badUrl(const QString &url)
{
    const QUrl parsed(url.trimmed(), QUrl::StrictMode);
    if (isWebAddress(parsed)) return {};
    return Lang::t(QStringLiteral("Неверный формат ссылки на подписку: %1"), QStringLiteral("Invalid subscription link: %1")).arg(url.trimmed());
}

QString statusName(int code)
{
    auto t = [](const char *ru, const char *en) { return Lang::t(QString::fromUtf8(ru), QString::fromUtf8(en)); };
    switch (code) {
    case 400: return t("некорректный запрос", "bad request");
    case 401: return t("требуется авторизация", "unauthorized");
    case 403: return t("доступ запрещён", "forbidden");
    case 404: return t("не найдено", "not found");
    case 405: return t("метод не разрешён", "method not allowed");
    case 406: return t("неприемлемый запрос", "not acceptable");
    case 408: return t("истекло время ожидания запроса", "request timeout");
    case 409: return t("конфликт", "conflict");
    case 410: return t("ресурс удалён", "gone");
    case 413: return t("слишком большой запрос", "payload too large");
    case 414: return t("слишком длинный адрес", "URI too long");
    case 415: return t("неподдерживаемый тип данных", "unsupported media type");
    case 429: return t("слишком много запросов", "too many requests");
    case 500: return t("внутренняя ошибка сервера", "internal server error");
    case 501: return t("не реализовано", "not implemented");
    case 502: return t("ошибка шлюза", "bad gateway");
    case 503: return t("сервис недоступен", "service unavailable");
    case 504: return t("шлюз не отвечает", "gateway timeout");
    }
    return t("неизвестная ошибка", "unknown error");
}

QString forStatus(int code, const QMap<QByteArray, QByteArray> &headers, const QByteArray &body)
{
    auto set = [&headers](const char *name) { return headers.value(name).trimmed().toLower() == "true"; };
    // Remnawave says why it refused through its HWID headers.
    if (set("x-hwid-max-devices-reached") || set("x-hwid-limit"))
        return Lang::t(QStringLiteral("Достигнут лимит устройств подписки: отвяжите лишнее устройство у провайдера"),
                       QStringLiteral("The subscription's device limit is reached: unlink a device at the provider"));
    if (set("x-hwid-not-supported"))
        return Lang::t(QStringLiteral("Провайдер требует HWID: включите «Передавать HWID» в настройках подписки"),
                       QStringLiteral("The provider requires a HWID: turn on «Send HWID» in the subscription's settings"));
    const QByteArray lower = body.left(4096).toLower();
    if (set("x-hwid-mismatch") || set("x-hwid-not-match") || ((code == 401 || code == 403) && lower.contains("hwid")
                                                                && (lower.contains("mismatch") || lower.contains("not match") || lower.contains("does not match"))))
        return Lang::t(QStringLiteral("Подписка заблокирована: HWID не совпадает"), QStringLiteral("The subscription is blocked: the HWID doesn't match"));
    if (code == 403)
        return Lang::t(QStringLiteral("Администратор подписки ограничил доступ. Обратитесь в поддержку"),
                       QStringLiteral("The subscription's administrator restricted access. Contact support"));
    return Lang::t(QStringLiteral("Сервер вернул ошибку: HTTP %1 %2"), QStringLiteral("The server returned an error: HTTP %1 %2")).arg(code).arg(statusName(code));
}

QString forNetwork(int qtError, const QString &detail)
{
    switch (QNetworkReply::NetworkError(qtError)) {
    case QNetworkReply::TooManyRedirectsError: return Lang::t(QStringLiteral("Слишком много перенаправлений"), QStringLiteral("Too many redirects"));
    case QNetworkReply::InsecureRedirectError: return Lang::t(QStringLiteral("Небезопасное перенаправление"), QStringLiteral("Insecure redirect"));
    // The transfer timeout ends the request as "cancelled": nothing else cancels a download here.
    case QNetworkReply::TimeoutError:
    case QNetworkReply::OperationCanceledError:
        return Lang::t(QStringLiteral("Ошибка обновления подписки: таймаут сети"), QStringLiteral("Subscription update failed: network timeout"));
    default: break;
    }
    return Lang::t(QStringLiteral("Ошибка сети: %1"), QStringLiteral("Network error: %1")).arg(detail);
}

}  // namespace SubscriptionErrors

namespace ImportErrors {

QString emptyClipboard() { return Lang::t(QStringLiteral("Буфер обмена пуст"), QStringLiteral("The clipboard is empty")); }

QString reason(const QString &text)
{
    const QString trimmed = text.trimmed();
    if (trimmed.isEmpty()) return emptyClipboard();
    const QString first = trimmed.section(QLatin1Char('\n'), 0, 0).trimmed();
    const QString lower = first.toLower();
    if (lower.startsWith(QLatin1String("http://")) || lower.startsWith(QLatin1String("https://")))
        return Lang::t(QStringLiteral("Неверная ссылка на подписку"), QStringLiteral("Invalid subscription link"));
    if (ManualLinks::isWireGuardConfig(trimmed))
        return Lang::t(QStringLiteral("Неверный файл .conf для AmneziaWG или WireGuard. Проверьте разделы [Interface] и [Peer], адреса, ключи и параметры протокола."),
                       QStringLiteral("Invalid AmneziaWG or WireGuard .conf file. Check the [Interface] and [Peer] sections, addresses, keys and protocol settings."));
    if (lower.startsWith(QLatin1String("vpn://")))
        return Lang::t(QStringLiteral("Проверьте ссылку vpn://. Поддерживаются конфигурации AmneziaWG из приложения AmneziaVPN."),
                       QStringLiteral("Check your vpn:// link. LimCore supports AmneziaWG profiles from AmneziaVPN."));
    for (const char *scheme : {"limcore://", "happ://", "incy://", "v2raytun://"}) {
        if (!lower.startsWith(QLatin1String(scheme))) continue;
        if (lower.contains(QLatin1String("routing")) || lower.contains(QLatin1String("import_route")))
            return Lang::t(QStringLiteral("Неверные данные профиля маршрутизации"), QStringLiteral("Invalid routing profile data"));
        return Lang::t(QStringLiteral("Неизвестное действие ссылки"), QStringLiteral("Unknown link action"));
    }
    static const QList<QPair<QString, QString>> protocols{
        {QStringLiteral("vless://"), QStringLiteral("VLESS")},   {QStringLiteral("vmess://"), QStringLiteral("VMess")},
        {QStringLiteral("ss://"), QStringLiteral("Shadowsocks")}, {QStringLiteral("socks://"), QStringLiteral("SOCKS")},
        {QStringLiteral("socks5://"), QStringLiteral("SOCKS")},  {QStringLiteral("trojan://"), QStringLiteral("Trojan")},
        {QStringLiteral("hysteria2://"), QStringLiteral("Hysteria2")}, {QStringLiteral("hy2://"), QStringLiteral("Hysteria2")},
        {QStringLiteral("wireguard://"), QStringLiteral("WireGuard")}, {QStringLiteral("wg://"), QStringLiteral("WireGuard")},
        {QStringLiteral("amneziawg://"), QStringLiteral("AmneziaWG")}, {QStringLiteral("awg://"), QStringLiteral("AmneziaWG")},
    };
    for (const auto &[scheme, name] : protocols)
        if (lower.startsWith(scheme)) return Lang::t(QStringLiteral("Неверная конфигурация %1"), QStringLiteral("Invalid %1 configuration")).arg(name);
    if (trimmed.startsWith(QLatin1Char('[')))
        return Lang::t(QStringLiteral("Неверный массив JSON-конфигураций"), QStringLiteral("Invalid array of JSON configurations"));
    if (trimmed.startsWith(QLatin1Char('{')))
        return Lang::t(QStringLiteral("Неверная JSON-конфигурация"), QStringLiteral("Invalid JSON configuration"));
    return Lang::t(QStringLiteral("Не удалось разобрать конфигурацию"), QStringLiteral("Couldn't read the configuration"));
}

}  // namespace ImportErrors

void ProfileRepository::fetch(const QString &url, const FetchOptions &options, Fetched done)
{
    if (const QString bad = SubscriptionErrors::badUrl(url); !bad.isEmpty()) {
        QMetaObject::invokeMethod(this, [done, bad] { done({}, {}, bad); }, Qt::QueuedConnection);
        return;
    }
    QNetworkRequest request{QUrl(url)};
    request.setTransferTimeout(qBound(5, options.timeoutSeconds, 60) * 1000);
    // B1: up to 5 redirects, never from https down to http.
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::NoLessSafeRedirectPolicy);
    request.setMaximumRedirectsAllowed(5);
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
        // No Range was requested. A prefix can contain valid profiles and must never replace the list.
        if (code == 206 || (code == 200 && reply->error() == QNetworkReply::RemoteHostClosedError)) {
            done({}, {}, Lang::t(QStringLiteral("Подписка загрузилась не полностью. Список серверов не изменён. Повторите попытку."),
                                 QStringLiteral("The subscription download was incomplete. Your servers are unchanged. Try again.")));
            return;
        }
        if (reply->error() != QNetworkReply::NoError && code < 400) {
            done({}, {}, SubscriptionErrors::forNetwork(int(reply->error()), reply->errorString()));
            return;
        }
        if (code < 200 || code > 299) {
            QMap<QByteArray, QByteArray> lower;
            for (const auto &[name, value] : reply->rawHeaderPairs()) lower.insert(name.toLower(), value);
            done({}, {}, SubscriptionErrors::forStatus(code, lower, reply->read(4096)));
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
    addIdentified(url, std::move(options), [done](const QString &, const QString &error) { if (done) done(error); });
}

void ProfileRepository::addIdentified(const QString &url, Subscription options, Added done)
{
    if (const auto error = SubscriptionErrors::badUrl(url); !error.isEmpty()) return done({}, error);
    const auto address = url.trimmed();
    if (defaults().rejectDuplicates) {
        for (const auto &s : m_data.subscriptions) {
            if (s.url != address) continue;
            return refresh(s.id, [id = s.id, done](const QString &error) { done(id, error); });
        }
    }
    options.id = newId();
    options.url = address;
    options.name = QUrl(address).host();
    mutate([&](StoredData &d) { d.subscriptions << options; });
    refresh(options.id, [this, options, done](const QString &error) {
        // Only roll back our own untouched placeholder. A move can fail *after*
        // the first successful download, and the user may have edited the URL.
        const auto *current = subscription(options.id);
        if (!error.isEmpty() && current && current->updatedAt == 0 && current->toJson() == options.toJson()
            && !m_downloads.contains(options.id))
            deleteSubscription(options.id);
        done(options.id, error);
    });
}

void ProfileRepository::refresh(const QString &subscriptionId, Done done, bool moved)
{
    const Subscription *found = subscription(subscriptionId);
    if (!found) {
        if (done) done(QStringLiteral("no subscription"));
        return;
    }
    const Subscription s = *found;
    if (auto active = m_downloads.value(subscriptionId); active && active->url == s.url) {
        if (done) active->waiting.append(std::move(done));
        return;
    }
    auto request = std::make_shared<Download>();
    request->url = s.url;
    if (done) request->waiting.append(std::move(done));
    m_downloads.insert(subscriptionId, request);
    const SubscriptionDefaults d = defaults();
    FetchOptions options;
    options.sendHwid = s.hwidRequired || s.sendHwid.value_or(d.sendHwid);
    options.hwidInCookie = s.hwidInCookie;
    options.allowInsecure = s.allowInsecure;
    options.timeoutSeconds = s.requestTimeoutSeconds.value_or(d.timeoutSeconds);
    options.userAgent = s.userAgent;
    // The subscription's own values first, then the app-wide ones, then the real device.
    options.device = m_realDevice.overriddenBy(d.device).overriddenBy({s.deviceHwid, s.deviceOs, s.deviceOsVersion, s.deviceModel});
    emit refreshingChanged();
    auto finish = [this, subscriptionId, request, moved](const QString &error) {
        const auto *now = subscription(subscriptionId);
        const bool current = m_downloads.value(subscriptionId) == request;
        if (current) m_downloads.remove(subscriptionId);
        auto notify = [request](const QString &result) {
            const auto callbacks = std::move(request->waiting);
            for (const auto &callback : callbacks) callback(result);
        };
        if (current && error.isEmpty() && !moved && now && now->url != request->url) {
            AppLog::i(QStringLiteral("subscription moved, downloading the new address"), AppLog::Tag::Subscription);
            return refresh(subscriptionId, notify, true);
        }
        if (current) emit refreshingChanged();
        notify(current ? error : superseded());
    };
    auto receive = [this, subscriptionId, request, finish](const QString &body, const QMap<QString, QString> &headers, const QString &error) {
        if (m_downloads.value(subscriptionId) != request) return finish(superseded());
        if (!error.isEmpty()) return finish(error);
        applyDownload(subscriptionId, request, body, headers, finish);
    };
    fetch(s.url, options, [this, s, options, request, receive](const QString &body, const QMap<QString, QString> &headers, const QString &error) {
        if (error.isEmpty() || m_downloads.value(s.id) != request || s.fallbackUrl.trimmed().isEmpty() || s.fallbackUrl == s.url)
            return receive(body, headers, error);
        fetch(s.fallbackUrl, options, receive);
    });
}

void ProfileRepository::applyDownload(const QString &subscriptionId, const std::shared_ptr<Download> &request,
                                      const QString &body, const QMap<QString, QString> &headers, Done done)
{
    // Do the expensive parsing and duplicate checks away from the render thread.
    using Parsed = QPair<SubscriptionParser::Body, int>;
    auto *watcher = new QFutureWatcher<Parsed>(this);
    connect(watcher, &QFutureWatcher<Parsed>::finished, this, [this, watcher, subscriptionId, request, headers, done] {
        watcher->deleteLater();
        const auto *found = subscription(subscriptionId);
        if (!found || found->url != request->url || m_downloads.value(subscriptionId) != request) return done(superseded());
        const Subscription before = *found;
        auto [parsed, dropped] = watcher->future().takeResult();
        if (parsed.servers.isEmpty())
            return done(Lang::t(QStringLiteral("В подписке нет поддерживаемых серверов"), QStringLiteral("The subscription has no supported servers")));
        if (dropped > 0) AppLog::i(QStringLiteral("%1 duplicate servers left out").arg(dropped), AppLog::Tag::Subscription);
        // Real headers take precedence over a #name: value line in the body.
        for (auto it = headers.cbegin(); it != headers.cend(); ++it) parsed.parameters.insert(it.key().toLower(), it.value());
        SubscriptionMeta meta = SubscriptionParser::parseMeta(parsed.parameters);
        meta.routingLinks = std::move(parsed.routingLinks);
        const Subscription updated = ProviderHeaders::apply(before, meta, QDateTime::currentMSecsSinceEpoch());
        mutate([&](StoredData &d) {
            using Key = QPair<QString, QByteArray>;
            QHash<Key, QString> exact;
            QHash<QString, QList<const Profile *>> byName;
            QHash<QString, int> incoming;
            for (const auto &server : std::as_const(parsed.servers)) ++incoming[server.name];
            std::optional<QString> selectedName;
            QList<Profile> kept, fresh;
            kept.reserve(d.profiles.size() + parsed.servers.size());
            fresh.reserve(parsed.servers.size());
            for (const auto &p : std::as_const(d.profiles)) {
                if (p.subscriptionId != subscriptionId) {
                    kept << p;
                    continue;
                }
                byName[p.name] << &p;
                if (p.id == d.selectedProfileId) selectedName = p.name;
            }
            // Only namesakes need full comparisons. Most large feeds have unique
            // names; encoding all those endpoints again stalls the UI thread.
            for (auto it = byName.cbegin(); it != byName.cend(); ++it) {
                if (it->size() == 1 && incoming.value(it.key()) <= 1) continue;
                for (const Profile *p : it.value()) exact.insert({p->name, configKey(p->outbound, p->xrayJson)}, p->id);
            }
            // Reserve exact matches before giving any remaining name to a new endpoint.
            QSet<QString> reserved;
            for (const auto &server : std::as_const(parsed.servers)) {
                Profile p = toProfile(server, subscriptionId);
                auto previous = byName.constFind(p.name);
                if (previous != byName.cend()) {
                    if (previous->size() == 1 && incoming.value(p.name) == 1) {
                        p.id = previous->first()->id;
                    } else {
                        p.id = exact.take({p.name, configKey(p.outbound, p.xrayJson)});
                        if (!p.id.isEmpty()) reserved.insert(p.id);
                    }
                }
                fresh << std::move(p);
            }
            QString sameName;
            bool retained = false;
            for (auto &p : fresh) {
                if (p.id.isEmpty()) {
                    auto candidates = byName.find(p.name);
                    if (candidates != byName.end()) {
                        while (!candidates->isEmpty() && reserved.contains(candidates->first()->id)) candidates->removeFirst();
                        if (!candidates->isEmpty()) p.id = candidates->takeFirst()->id;
                    }
                    if (p.id.isEmpty()) p.id = newId();
                }
                if (p.id == d.selectedProfileId) retained = true;
                if (selectedName && p.name == *selectedName && sameName.isEmpty()) sameName = p.id;
            }
            if (!retained && (selectedName || !d.profile(d.selectedProfileId)))
                d.selectedProfileId = sameName.isEmpty() ? fresh.first().id : sameName;
            kept += std::move(fresh);
            d.profiles = std::move(kept);
            for (auto &s : d.subscriptions)
                if (s.id == subscriptionId) s = updated;
        });
        if (meta.expandNow) emit expandRequested(subscriptionId);
        if (onProviderHeaders) onProviderHeaders(updated, meta, before.updatedAt == 0);
        done({});
    });
    watcher->setFuture(QtConcurrent::run([body] {
        auto parsed = SubscriptionParser::parseBody(body);
        const int dropped = dropDuplicates(parsed.servers);
        return Parsed(std::move(parsed), dropped);
    }));
}

int ProfileRepository::dropDuplicates(QList<ImportedServer> &servers)
{
    QHash<QString, int> frequency;
    for (const auto &server : std::as_const(servers)) ++frequency[server.name];
    QSet<QPair<QString, QByteArray>> seen;
    const qsizetype before = servers.size();
    servers.removeIf([&seen, &frequency](const ImportedServer &s) {
        if (frequency.value(s.name) < 2) return false;
        const auto key = qMakePair(s.name, configKey(s.outbound, s.json));
        if (seen.contains(key)) return true;
        seen.insert(key);
        return false;
    });
    return int(before - servers.size());
}

Profile ProfileRepository::toProfile(const ImportedServer &server, const QString &subscriptionId) const
{
    Profile p;
    if (subscriptionId.isEmpty()) p.id = newId();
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
    bool invalidated = false;
    mutate([&](StoredData &d) {
        for (auto &s : d.subscriptions) {
            if (s.id != id) continue;
            const auto oldUrl = s.url;
            change(s);
            if (s.url != oldUrl) invalidated = m_downloads.remove(id);
        }
    });
    if (invalidated) emit refreshingChanged();
}

void ProfileRepository::deleteSubscription(const QString &id)
{
    if (m_downloads.remove(id)) emit refreshingChanged();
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

void ProfileRepository::deleteManualServers()
{
    mutate([](StoredData &d) {
        d.profiles.removeIf([](const Profile &p) { return p.subscriptionId.isEmpty(); });
        if (!d.profile(d.selectedProfileId)) d.selectedProfileId = d.profiles.isEmpty() ? QString() : d.profiles.first().id;
    });
}

void ProfileRepository::clearProfiles()
{
    const bool downloading = !m_downloads.isEmpty();
    m_downloads.clear();
    mutate([](StoredData &d) { d = {}; });
    if (downloading) emit refreshingChanged();
}

void ProfileRepository::import(const QString &text, std::function<void(int, const QString &)> done,
                               std::function<void(const QString &)> onSubscription)
{
    const QString trimmed = decodedSubscriptionLink(text.trimmed());
    if (trimmed.startsWith(QLatin1String("http://")) || trimmed.startsWith(QLatin1String("https://"))) {
        if (trimmed.contains(QLatin1Char('\n')) || trimmed.contains(QLatin1Char('\r')))
            return done(0, Lang::t(QStringLiteral("Добавляйте адреса подписок по одному."), QStringLiteral("Add one subscription URL at a time.")));
        addIdentified(trimmed, {}, [this, done, onSubscription](const QString &id, const QString &error) {
            if (!error.isEmpty()) return done(0, error);
            int count = 0;
            for (const auto &p : std::as_const(m_data.profiles)) count += p.subscriptionId == id;
            done(count, {});
            if (onSubscription) onSubscription(id);
        });
        return;
    }
    const auto servers = SubscriptionParser::parse(trimmed);
    if (servers.isEmpty()) {
        done(0, ImportErrors::reason(trimmed));
        return;
    }
    const bool rejectDuplicates = defaults().rejectDuplicates;
    QSet<QByteArray> seen;
    if (rejectDuplicates) {
        for (const auto &old : std::as_const(m_data.profiles))
            if (old.subscriptionId.isEmpty()) seen.insert(configKey(old.outbound, old.xrayJson));
    }
    QList<Profile> added;
    for (const auto &server : servers) {
        if (rejectDuplicates) {
            const auto key = configKey(server.outbound, server.json);
            if (seen.contains(key)) continue;
            seen.insert(key);
        }
        added << toProfile(server, {});
    }
    if (added.isEmpty()) {
        done(0, Lang::t(QStringLiteral("Эти серверы уже добавлены"), QStringLiteral("These servers are already in your list.")));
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
    if (servers.size() != 1 || !servers.first().isJson()) return Lang::t(QStringLiteral("Нужна одна конфигурация Xray с разделом outbounds"),
                                                                    QStringLiteral("Enter one Xray configuration with an outbounds array."));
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
