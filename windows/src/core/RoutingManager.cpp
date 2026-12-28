#include "core/RoutingManager.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"
#include "core/GeoData.h"
#include "core/Lang.h"
#include "data/ConnectionOptions.h"
#include "data/SubscriptionChoices.h"

#include <QFutureWatcher>
#include <QtConcurrent/QtConcurrentRun>

#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QRegularExpression>
#include <QSaveFile>
#include <QUuid>
#include <utility>

namespace limcore {

namespace {

QString newId() { return QUuid::createUuid().toString(QUuid::WithoutBraces); }

QString takenName() { return Lang::t(QStringLiteral("Имя профиля уже используется. Выберите другое"), QStringLiteral("This profile name is already used. Choose another one")); }
QString invalidName() { return Lang::t(QStringLiteral("Недопустимое имя профиля"), QStringLiteral("Invalid profile name")); }

QString geoAddressError(const QString &url, bool ip)
{
    if (url.trimmed().isEmpty() || isWebAddress(QUrl(url.trimmed(), QUrl::StrictMode))) return {};
    return ip ? Lang::t(QStringLiteral("Ссылка на geo ip неверная"), QStringLiteral("The geo ip link is invalid"))
              : Lang::t(QStringLiteral("Ссылка на geosite неверная"), QStringLiteral("The geosite link is invalid"));
}

QString folderId(const QString &id, bool alternate)
{
    return alternate ? id + QStringLiteral("-alt") : id;
}

constexpr qint64 Week = 7 * 24 * 3600;

}  // namespace

RoutingManager::RoutingManager(const QString &file, Settings &settings, ProfileRepository &repository, CoreClient &core, QObject *parent)
    : QObject(parent), m_file(file), m_settings(settings), m_repository(repository), m_core(core)
{
    m_progressTimer.setInterval(300);
    connect(&m_progressTimer, &QTimer::timeout, this, &RoutingManager::pollProgress);
}

void RoutingManager::load()
{
    QFile f(m_file);
    if (f.open(QIODevice::ReadOnly)) {
        m_store = RoutingStore::fromJson(QJsonDocument::fromJson(f.readAll()).object());
        return;
    }
    // The first start with per-owner profiles: today's global ones move into the owners.
    const RoutingState old = m_settings.routing();
    QMap<QString, QString> copies;
    m_store = RoutingStore::migrate(old, m_repository.data(), newId, &copies);
    // Copies get folders of their own: the files the original has are copied (the app's own
    // folder; the service's is downloaded again by checkGeoFiles).
    for (auto it = copies.cbegin(); it != copies.cend(); ++it) {
        const QString from = AppPaths::geoDir(it.value(), false), to = AppPaths::geoDir(it.key(), false);
        QDir().mkpath(to);
        for (const char *name : {"geoip.dat", "geosite.dat"}) QFile::copy(from + QLatin1Char('/') + QLatin1String(name), to + QLatin1Char('/') + QLatin1String(name));
    }
    if (!old.profiles.isEmpty()) AppLog::i(QStringLiteral("routing: %1 profiles moved to %2 owners").arg(old.profiles.size()).arg(m_store.owners.size()));
    save();
}

bool RoutingManager::save() const
{
    QSaveFile f(m_file);
    if (!f.open(QIODevice::WriteOnly)) return false;
    const QByteArray json = QJsonDocument(m_store.toJson()).toJson(QJsonDocument::Compact);
    return f.write(json) == json.size() && f.commit();
}

void RoutingManager::commit()
{
    save();
    emit changed();
}

void RoutingManager::checkGeoFiles()
{
    for (const auto &owner : m_store.owners)
        for (const auto &e : owner.profiles) {
            if (downloading(e.profile.id)) continue;
            // Never downloaded, or missing where the core reads them now (the service was installed since).
            if (e.notAvailable || e.pending || !filesComplete(e.profile.id)) startDownload(e.profile.id, false);
        }
}

// ---- Owners ----

QString RoutingManager::ownerName(const QString &ownerId) const
{
    if (ownerId == RoutingStore::ServerList) return Lang::t(QStringLiteral("Список серверов"), QStringLiteral("Server List"));
    const Subscription *s = m_repository.subscription(ownerId);
    return s ? s->title() : ownerId;
}

bool RoutingManager::isJsonOwner(const QString &ownerId) const
{
    if (ownerId == RoutingStore::ServerList) return false;
    bool any = false;
    for (const auto &p : m_repository.data().profiles)
        if (p.subscriptionId == ownerId) {
            if (!p.isJson()) return false;
            any = true;
        }
    return any;
}

QStringList RoutingManager::ownerChoices() const
{
    QStringList ids{RoutingStore::ServerList};
    for (const auto &s : m_repository.data().subscriptions)
        if (!isJsonOwner(s.id)) ids << s.id;
    return ids;
}

QStringList RoutingManager::ownersWithProfiles() const
{
    QStringList ids;
    auto add = [&](const QString &id) {
        const RoutingOwner *o = m_store.owner(id);
        if (o && !o->profiles.isEmpty()) ids << id;
    };
    add(RoutingStore::ServerList);
    for (const auto &s : m_repository.data().subscriptions) add(s.id);
    return ids;
}

const RoutingEntry *RoutingManager::entry(const QString &ownerId, const QString &name) const
{
    const RoutingOwner *o = m_store.owner(ownerId);
    return o ? o->find(name) : nullptr;
}

RoutingEntry *RoutingManager::find(const QString &ownerId, const QString &name)
{
    RoutingOwner *o = m_store.owner(ownerId);
    return o ? o->find(name) : nullptr;
}

std::pair<RoutingOwner *, RoutingEntry *> RoutingManager::findById(const QString &profileId)
{
    for (auto &o : m_store.owners)
        for (auto &e : o.profiles)
            if (e.profile.id == profileId) return {&o, &e};
    return {nullptr, nullptr};
}

QString RoutingManager::create(const QString &ownerId, const QString &name)
{
    const QString trimmed = name.trimmed();
    if (trimmed.isEmpty() || trimmed.size() > RoutingProfile::MaxNameLength) return invalidName();
    RoutingOwner &owner = m_store.ensure(ownerId);
    if (owner.find(trimmed)) return takenName();
    RoutingEntry e;
    e.profile = RoutingProfile::create(trimmed);
    e.notAvailable = true;
    owner.profiles << e;
    // The first profile of an owner is its selected one, and routing turns on.
    if (owner.profiles.size() == 1) {
        owner.selected = trimmed;
        owner.enabled = true;
    }
    commit();
    startDownload(e.profile.id, false);
    return {};
}

void RoutingManager::remove(const QString &ownerId, const QString &name)
{
    RoutingOwner *owner = m_store.owner(ownerId);
    const RoutingEntry *e = owner ? owner->find(name) : nullptr;
    if (!e) return;
    const QString id = e->profile.id;
    owner->profiles.removeIf([&](const RoutingEntry &x) { return x.profile.name == name; });
    if (owner->selected == name) owner->selected = owner->profiles.isEmpty() ? QString() : owner->profiles.first().profile.name;
    if (owner->profiles.isEmpty()) owner->enabled = false;
    removeFolder(id);
    commit();
}

void RoutingManager::removeOwner(const QString &ownerId)
{
    const RoutingOwner *owner = m_store.owner(ownerId);
    if (!owner) return;
    for (const auto &e : owner->profiles) removeFolder(e.profile.id);
    m_store.owners.removeIf([&](const RoutingOwner &o) { return o.id == ownerId; });
    commit();
}

void RoutingManager::prune()
{
    QStringList gone;
    for (const auto &o : m_store.owners)
        if (o.id != RoutingStore::ServerList && !m_repository.subscription(o.id)) gone << o.id;
    for (const QString &id : gone) removeOwner(id);
}

void RoutingManager::select(const QString &ownerId, const QString &name)
{
    RoutingOwner &owner = m_store.ensure(ownerId);
    if (!owner.find(name) || owner.selected == name) return;
    owner.selected = name;
    commit();
}

bool RoutingManager::setEnabled(const QString &ownerId, bool enabled)
{
    RoutingOwner &owner = m_store.ensure(ownerId);
    if (isJsonOwner(ownerId)) return false;
    if (enabled && owner.profiles.isEmpty()) return false;
    owner.enabled = enabled;
    // The user's switch overrides what the provider said.
    if (enabled) owner.providerDisabled = false;
    if (enabled && !owner.find(owner.selected)) owner.selected = owner.profiles.first().profile.name;
    commit();
    return true;
}

void RoutingManager::setIgnore(const QString &ownerId, bool ignore)
{
    RoutingOwner &owner = m_store.ensure(ownerId);
    owner.ignoreProfile = ignore;
    commit();
}

QString RoutingManager::setField(const QString &ownerId, const QString &name, const QString &key, const QVariant &value)
{
    RoutingEntry *e = find(ownerId, name);
    if (!e) return {};
    RoutingProfile &p = e->profile;
    const QString text = value.toString().trimmed();
    if (key == QLatin1String("geoipUrl") || key == QLatin1String("geositeUrl")) {
        // Restricted (JSON subscription) profiles keep the provider's files.
        if (isJsonOwner(ownerId)) return {};
        const auto error = geoAddressError(text, key == QLatin1String("geoipUrl"));
        if (!error.isEmpty()) return error;
        QString &url = key == QLatin1String("geoipUrl") ? p.geoipUrl : p.geositeUrl;
        if (url != text) e->pending.reset();
        url = text;
    } else if (key == QLatin1String("globalProxy")) p.globalProxy = value.toBool();
    else if (key == QLatin1String("fakeDns")) p.fakeDns = value.toBool();
    else if (key == QLatin1String("routeOrder")) { if (RoutingProfile::RouteOrders.contains(text)) p.routeOrder = text; }
    else if (key == QLatin1String("domainStrategy")) { if (RoutingProfile::DomainStrategies.contains(text)) p.domainStrategy = text; }
    else if (key == QLatin1String("remoteDnsType")) p.remoteDnsType = text == RoutingProfile::DnsDou ? RoutingProfile::DnsDou : RoutingProfile::DnsDoh;
    else if (key == QLatin1String("remoteDnsDomain")) p.remoteDnsDomain = text;
    else if (key == QLatin1String("remoteDnsIp")) p.remoteDnsIp = text;
    else if (key == QLatin1String("domesticDnsType")) p.domesticDnsType = text == RoutingProfile::DnsDou ? RoutingProfile::DnsDou : RoutingProfile::DnsDoh;
    else if (key == QLatin1String("domesticDnsDomain")) p.domesticDnsDomain = text;
    else if (key == QLatin1String("domesticDnsIp")) p.domesticDnsIp = text;
    else return {};
    commit();
    return {};
}

QString RoutingManager::rulesText(const QString &ownerId, const QString &name, const QString &outbound) const
{
    const RoutingEntry *e = entry(ownerId, name);
    if (!e) return {};
    return (e->profile.sites(outbound) + e->profile.ips(outbound)).join(QLatin1Char('\n'));
}

void RoutingManager::setRulesText(const QString &ownerId, const QString &name, const QString &outbound, const QString &text)
{
    RoutingEntry *e = find(ownerId, name);
    if (!e) return;
    const auto [sites, ips] = RoutingProfile::classify(text);
    if (sites == e->profile.sites(outbound) && ips == e->profile.ips(outbound)) return;
    e->profile.setRules(outbound, sites, ips);
    commit();
}

std::optional<QString> RoutingManager::defaultRulesText(const QString &ownerId, const QString &name, const QString &outbound) const
{
    const RoutingEntry *e = entry(ownerId, name);
    if (!e || !e->snapshot) return std::nullopt;
    return (e->snapshot->sites(outbound) + e->snapshot->ips(outbound)).join(QLatin1Char('\n'));
}

void RoutingManager::toggleTag(const QString &ownerId, const QString &name, const QString &outbound, const QString &tag)
{
    const QString wanted = tag.trimmed().toLower();
    QStringList lines;
    bool removed = false;
    for (const QString &line : rulesText(ownerId, name, outbound).split(QLatin1Char('\n'))) {
        QStringList kept;
        for (const QString &piece : line.split(QLatin1Char(',')))
            if (piece.trimmed().toLower() == wanted) removed = true;
            else if (!piece.trimmed().isEmpty()) kept << piece.trimmed();
        if (!kept.isEmpty()) lines << kept.join(QStringLiteral(", "));
    }
    if (!removed) lines << tag.trimmed();
    setRulesText(ownerId, name, outbound, lines.join(QLatin1Char('\n')));
}

// ---- Import ----

RoutingManager::Outcome RoutingManager::import(const RoutingImport &payload, const QString &ownerId, Source source, bool replace)
{
    Outcome out;
    out.ownerId = ownerId;
    if (!payload.profile) {
        out.error = payload.error.isEmpty() ? Lang::t(QStringLiteral("Неверные данные для импорта профиля маршрутизации"), QStringLiteral("Invalid routing profile data"))
                                            : payload.error;
        return out;
    }
    RoutingProfile incoming = *payload.profile;
    out.name = incoming.name;
    out.error = geoAddressError(incoming.geoipUrl, true);
    if (out.error.isEmpty()) out.error = geoAddressError(incoming.geositeUrl, false);
    if (!out.error.isEmpty()) return out;
    RoutingOwner &owner = m_store.ensure(ownerId);
    const bool onAdd = payload.action == RoutingImport::Action::OnAdd;
    RoutingEntry *existing = owner.find(incoming.name);
    if (existing && source == Source::User && !replace) {
        out.needsConfirm = true;
        return out;
    }
    if (!existing) {
        RoutingEntry e;
        incoming.id = newId();
        e.profile = incoming;
        e.snapshot = incoming;
        e.notAvailable = true;
        owner.profiles << e;
        if (owner.profiles.size() == 1 || onAdd) {
            owner.selected = incoming.name;
            owner.enabled = true;
        }
        if (onAdd) owner.providerDisabled = false;
        commit();
        startDownload(incoming.id, source == Source::Provider);
        out.added = true;
        return out;
    }
    // An update of the profile with this name (5.3).
    incoming.id = existing->profile.id;
    const bool complete = filesComplete(incoming.id) && !existing->geoError && !existing->notAvailable;
    // Providers send the same profile with every update: an unchanged one changes nothing.
    if (source == Source::Provider && complete && existing->profile.sameContent(incoming)
        && (!payload.hasLastUpdated || incoming.lastUpdated <= existing->profile.lastUpdated)) {
        // An unchanged import can also cancel a pending replacement.
        const bool changed = existing->pending.has_value();
        existing->pending.reset();
        if (onAdd && (owner.selected != incoming.name || !owner.enabled || owner.providerDisabled)) {
            owner.selected = incoming.name;
            owner.enabled = true;
            owner.providerDisabled = false;
            commit();
        } else if (changed) commit();
        return out;
    }
    const bool urlChanged = incoming.geoipUrl != existing->profile.geoipUrl || incoming.geositeUrl != existing->profile.geositeUrl;
    const qint64 filesTime = qMin(existing->geoip.time, existing->geosite.time);
    bool newer = payload.hasLastUpdated && incoming.lastUpdated > filesTime;
    // A provider's LastUpdated may move every hour: its files are refreshed at most once a week.
    if (source == Source::Provider && newer && QDateTime::currentSecsSinceEpoch() - existing->providerGeoAt < Week) newer = false;
    if (urlChanged || newer || !complete) {
        // The old rules and files keep working until the new files are in.
        existing->pending = incoming;
        if (onAdd) {
            owner.selected = incoming.name;
            owner.enabled = true;
            owner.providerDisabled = false;
        }
        commit();
        startDownload(incoming.id, source == Source::Provider);
    } else {
        existing->profile = incoming;
        existing->snapshot = incoming;
        existing->pending.reset();
        if (onAdd) {
            owner.selected = incoming.name;
            owner.enabled = true;
            owner.providerDisabled = false;
        }
        commit();
    }
    out.updated = true;
    return out;
}

RoutingManager::Outcome RoutingManager::copy(const QString &fromOwner, const QString &fromName, const QString &toOwner, bool replace)
{
    const RoutingEntry *from = entry(fromOwner, fromName);
    RoutingImport payload;
    if (from) payload.profile = from->profile;
    payload.hasLastUpdated = true;
    return import(payload, toOwner, Source::User, replace);
}

void RoutingManager::routingOff(const QString &ownerId, Source source)
{
    RoutingOwner &owner = m_store.ensure(ownerId);
    if (source == Source::Provider) owner.providerDisabled = true;
    else owner.enabled = false;
    commit();
}

void RoutingManager::applyProvider(const QString &subscriptionId, const QStringList &links, std::optional<bool> routingEnabled)
{
    const RoutingOwner *current = m_store.owner(subscriptionId);
    // «Игнорировать импорт роутинга»: nothing the provider sends about routing counts.
    if (current && current->ignoreProfile) return;
    if (routingEnabled) {
        RoutingOwner &owner = m_store.ensure(subscriptionId);
        if (owner.providerDisabled == *routingEnabled) {
            owner.providerDisabled = !*routingEnabled;
            commit();
        }
    }
    for (const QString &link : links) {
        const RoutingImport payload = RoutingImport::parse(link);
        if (payload.action == RoutingImport::Action::Off) {
            routingOff(subscriptionId, Source::Provider);
            continue;
        }
        if (!payload.profile) {
            AppLog::e(QStringLiteral("invalid routing profile"), AppLog::Tag::Subscription);
            continue;
        }
        const Outcome out = import(payload, subscriptionId, Source::Provider, true);
        if (out.added || out.updated)
            AppLog::i(out.added ? QStringLiteral("routing profile added") : QStringLiteral("routing profile updated"),
                      AppLog::Tag::Subscription);
    }
}

// ---- Geo files ----

QString RoutingManager::geoDir(const QString &profileId) const
{
    // The self-test has no core: the files go into the app's own (scratch) folder.
    const auto *entry = m_store.byId(profileId);
    return AppPaths::geoDir(folderId(profileId, entry && entry->geoAlternate), !m_testMode && m_core.viaService());
}

bool RoutingManager::filesComplete(const QString &profileId) const
{
    const QString dir = geoDir(profileId);
    for (const char *name : {"geoip.dat", "geosite.dat"})
        if (QFileInfo(dir + QLatin1Char('/') + QLatin1String(name)).size() <= 0) return false;
    return true;
}

void RoutingManager::download(const QString &ownerId, const QString &name)
{
    if (const RoutingEntry *e = entry(ownerId, name)) startDownload(e->profile.id, false);
}

void RoutingManager::ensureFiles(const QString &profileId, std::function<void(bool)> done)
{
    // Old files that are there serve the connection; an update in progress replaces them later.
    if (filesComplete(profileId)) return done(true);
    if (!downloading(profileId)) startDownload(profileId, false);
    if (m_downloads.contains(profileId)) m_downloads[profileId].waiting << done;
    else done(false);
}

int RoutingManager::progress(const QString &profileId) const { return m_downloads.value(profileId).progress; }

void RoutingManager::startDownload(const QString &profileId, bool provider)
{
    if (auto active = m_downloads.find(profileId); active != m_downloads.end()) {
        if (provider) active->provider = true;
        return;
    }
    const auto [owner, e] = findById(profileId);
    if (!e) return;
    const RoutingProfile &from = e->pending ? *e->pending : e->profile;
    // Keep the live pair readable. Only the routing.json commit changes the active folder.
    const QString target = folderId(profileId, !e->geoAlternate);
    const QString dir = AppPaths::geoDir(target, !m_testMode && m_core.viaService());
    Download d;
    d.provider = provider;
    d.dir = dir;
    d.geoipUrl = from.geoipUrl;
    d.geositeUrl = from.geositeUrl;
    d.lastUpdated = from.lastUpdated;
    d.file = QStringLiteral("geoip.dat");
    d.total = e->geoip.size;
    d.startedAt = QDateTime::currentMSecsSinceEpoch();
    m_downloads.insert(profileId, d);
    m_finished.remove(profileId);
    m_progressTimer.start();
    emit geoChanged();
    if (m_testMode) {
        // Small files with the usual tags, so the tag picker and tag dropping have something to read.
        QTimer::singleShot(300, this, [this, profileId, dir] {
            QDir().mkpath(dir);
            const QList<QPair<const char *, QStringList>> files{
                {"geoip.dat", {QStringLiteral("CN"), QStringLiteral("PRIVATE"), QStringLiteral("RU"), QStringLiteral("TELEGRAM")}},
                {"geosite.dat", {QStringLiteral("CATEGORY-ADS-ALL"), QStringLiteral("CATEGORY-RU"), QStringLiteral("GOOGLE"), QStringLiteral("PRIVATE"),
                                 QStringLiteral("RU-BLOCKED"), QStringLiteral("TELEGRAM"), QStringLiteral("YOUTUBE")}},
            };
            for (const auto &[name, codes] : files) {
                QFile f(dir + QLatin1Char('/') + QLatin1String(name));
                if (f.open(QIODevice::WriteOnly)) f.write(GeoData::make(codes));
            }
            checkDownload(profileId, {});
        });
        return;
    }
    AppLog::i(QStringLiteral("downloading geo files"), AppLog::Tag::Core);
    m_core.geo(target, d.geoipUrl, d.geositeUrl, ConnectionOptions::geoUserAgent(m_settings.text(QStringLiteral("geo_user_agent"))), dir,
               AppPaths::coreDir(), downloadProxy(), [this, profileId](const QString &, const QString &error) { checkDownload(profileId, error); });
}

void RoutingManager::checkDownload(const QString &profileId, const QString &error)
{
    if (!error.isEmpty() || !m_store.byId(profileId)) return finishDownload(profileId, error);
    const auto dir = m_downloads.value(profileId).dir;
    auto *watcher = new QFutureWatcher<QString>(this);
    connect(watcher, &QFutureWatcher<QString>::finished, this, [this, watcher, profileId] {
        watcher->deleteLater();
        finishDownload(profileId, watcher->result());
    });
    // Never parse large lists on the GUI thread.
    watcher->setFuture(QtConcurrent::run([dir]() -> QString {
        for (const char *name : {"geoip.dat", "geosite.dat"}) {
            QString why;
            if (!GeoData::readFile(dir + QLatin1Char('/') + QLatin1String(name), &why))
                return QLatin1String(name) + QStringLiteral(": ") + why;
        }
        return {};
    }));
}

void RoutingManager::finishDownload(const QString &profileId, const QString &coreError)
{
    const Download d = m_downloads.take(profileId);
    if (m_downloads.isEmpty()) m_progressTimer.stop();
    const auto [owner, e] = findById(profileId);
    if (!e) {
        // The profile may have been deleted while the core was writing the second file.
        removeFolder(profileId);
        for (const auto &waiting : d.waiting) waiting(false);
        emit geoChanged();
        return;
    }
    const auto &latest = e->pending ? *e->pending : e->profile;
    if (latest.geoipUrl != d.geoipUrl || latest.geositeUrl != d.geositeUrl || latest.lastUpdated != d.lastUpdated) {
        // Ignore both the result and any error for an obsolete request.
        if (e->pending) startDownload(profileId, d.provider);
        if (auto active = m_downloads.find(profileId); active != m_downloads.end()) {
            active->waiting.append(d.waiting);
        } else {
            const bool available = filesComplete(profileId);
            for (const auto &waiting : d.waiting) waiting(available);
            emit geoChanged();
        }
        return;
    }

    QString error = coreError;
    if (error.isEmpty()) {
        const auto previous = *e;
        const qint64 now = QDateTime::currentSecsSinceEpoch();
        e->geoip = {now, QFileInfo(d.dir + QStringLiteral("/geoip.dat")).size()};
        e->geosite = {now, QFileInfo(d.dir + QStringLiteral("/geosite.dat")).size()};
        e->geoError = false;
        e->notAvailable = false;
        e->geoAlternate = !previous.geoAlternate;
        if (d.provider) e->providerGeoAt = now;
        if (e->pending) {
            e->profile = *e->pending;
            e->snapshot = *e->pending;
            e->pending.reset();
        }
        if (save()) {
            AppLog::i(QStringLiteral("geo files downloaded"), AppLog::Tag::Core);
            emit changed();
        } else {
            *e = previous;
            error = QStringLiteral("routing.json");
        }
    }
    if (!error.isEmpty()) {
        e->geoError = true;
        const QString name = e->profile.name;
        AppLog::e(QStringLiteral("geo file update failed"), AppLog::Tag::Core);
        commit();
        emit message(Lang::t(QStringLiteral("Не удалось загрузить geo файлы для профиля: %1"), QStringLiteral("Couldn't download the geo files of the profile: %1"))
                         .arg(name));
    }
    m_finished.insert(profileId, {error, QDateTime::currentMSecsSinceEpoch()});
    // A finished card goes away after a moment; a failed one stays.
    if (error.isEmpty())
        QTimer::singleShot(DoneShownMs, this, [this, profileId] {
            if (m_finished.contains(profileId) && m_finished.value(profileId).error.isEmpty()) {
                m_finished.remove(profileId);
                emit geoChanged();
            }
        });
    emit geoChanged();
    emit geoFinished(profileId, error);
    for (const auto &waiting : d.waiting) waiting(error.isEmpty());
}

QString RoutingManager::errorText(const QString &error)
{
    static const QRegularExpression http(QStringLiteral("HTTP (\\d{3})"));
    if (const auto m = http.match(error); m.hasMatch()) {
        const int code = m.captured(1).toInt();
        return Lang::t(QStringLiteral("Сервер вернул ошибку: HTTP %1 %2"), QStringLiteral("The server returned an error: HTTP %1 %2")).arg(code).arg(SubscriptionErrors::statusName(code));
    }
    const QString lower = error.toLower();
    if (lower.contains(QLatin1String("not a geo file")) || lower.contains(QLatin1String("geo list")) || lower.contains(QLatin1String("wire-format")))
        return Lang::t(QStringLiteral("Скачанный файл не является geo-файлом"), QStringLiteral("The downloaded file isn't a geo file"));
    if (lower.contains(QLatin1String("timeout")) || lower.contains(QLatin1String("deadline exceeded")) || lower.contains(QLatin1String("didn't answer in time")))
        return Lang::t(QStringLiteral("Таймаут сети"), QStringLiteral("Network timeout"));
    if (lower.contains(QLatin1String("too large"))) {
        static const QRegularExpression limit(QStringLiteral(R"(^(geoip\.dat|geosite\.dat): too large \(limit (\d+) MiB\)$)"));
        if (const auto m = limit.match(error); m.hasMatch())
            return Lang::t(QStringLiteral("%1 превышает лимит в %2 МиБ"), QStringLiteral("%1 exceeds the %2 MiB limit")).arg(m.captured(1), m.captured(2));
        // An older service does not report its limit.
        return Lang::t(QStringLiteral("Файл слишком большой"), QStringLiteral("The file is too large"));
    }
    if (lower.contains(QLatin1String("empty"))) return Lang::t(QStringLiteral("Сервер прислал пустой файл"), QStringLiteral("The server sent an empty file"));
    if (lower.contains(QLatin1String("no such host")) || lower.contains(QLatin1String("connection refused")) || lower.contains(QLatin1String("dial tcp"))
        || lower.contains(QLatin1String("reset")))
        return Lang::t(QStringLiteral("Ошибка сети: %1"), QStringLiteral("Network error: %1")).arg(error);
    return error;
}

QVariantList RoutingManager::downloadList() const
{
    struct Item {
        qint64 at;
        QVariantMap map;
    };
    QList<Item> items;
    auto describe = [this](const QString &profileId) {
        QVariantMap m{{QStringLiteral("profileId"), profileId}};
        for (const RoutingOwner &o : m_store.owners)
            for (const RoutingEntry &e : o.profiles)
                if (e.profile.id == profileId) {
                    m.insert(QStringLiteral("profile"), e.profile.name);
                    const Subscription *s = o.id == RoutingStore::ServerList ? nullptr : m_repository.subscription(o.id);
                    m.insert(QStringLiteral("owner"), s ? s->title() : Lang::t(QStringLiteral("Список серверов"), QStringLiteral("Server list")));
                }
        return m;
    };
    for (auto it = m_downloads.cbegin(); it != m_downloads.cend(); ++it) {
        QVariantMap m = describe(it.key());
        m.insert(QStringLiteral("state"), QStringLiteral("downloading"));
        m.insert(QStringLiteral("file"), it->file);
        m.insert(QStringLiteral("progress"), it->total > 0 || it->progress > 0 ? it->progress : -1);
        m.insert(QStringLiteral("done"), it->done);
        m.insert(QStringLiteral("total"), it->total);
        items << Item{it->startedAt, m};
    }
    for (auto it = m_finished.cbegin(); it != m_finished.cend(); ++it) {
        if (m_downloads.contains(it.key())) continue;
        QVariantMap m = describe(it.key());
        m.insert(QStringLiteral("state"), it->error.isEmpty() ? QStringLiteral("done") : QStringLiteral("error"));
        m.insert(QStringLiteral("file"), QStringLiteral("geoip.dat, geosite.dat"));
        m.insert(QStringLiteral("progress"), 100);
        m.insert(QStringLiteral("error"), errorText(it->error));
        items << Item{it->at, m};
    }
    std::sort(items.begin(), items.end(), [](const Item &a, const Item &b) { return a.at > b.at; });
    QVariantList list;
    for (const Item &i : items) list << i.map;
    return list;
}

void RoutingManager::dismiss(const QString &profileId)
{
    if (m_finished.remove(profileId)) emit geoChanged();
}

std::optional<QPair<QString, QString>> RoutingManager::ownerAndName(const QString &profileId)
{
    const auto [owner, e] = findById(profileId);
    if (!owner || !e) return std::nullopt;
    return QPair<QString, QString>{owner->id, e->profile.name};
}

void RoutingManager::pollProgress()
{
    for (auto it = m_downloads.begin(); it != m_downloads.end(); ++it) {
        const auto [owner, e] = findById(it.key());
        if (!e) continue;
        // The core downloads geoip.dat, then geosite.dat, each into a .part file first; the sizes
        // of the last download stand in for the total.
        const QString dir = it->dir;
        const QFileInfo ip(dir + QStringLiteral("/geoip.dat.part")), site(dir + QStringLiteral("/geosite.dat.part"));
        int value = it->progress;
        if (site.exists()) {
            value = 50 + (e->geosite.size > 0 ? int(qMin<qint64>(49, 50 * site.size() / e->geosite.size)) : 0);
            it->file = QStringLiteral("geosite.dat");
            it->done = site.size();
            it->total = e->geosite.size;
        } else if (ip.exists()) {
            value = e->geoip.size > 0 ? int(qMin<qint64>(49, 50 * ip.size() / e->geoip.size)) : 0;
            it->file = QStringLiteral("geoip.dat");
            it->done = ip.size();
            it->total = e->geoip.size;
        }
        it->progress = qMax(it->progress, value);
    }
    emit geoChanged();
}

void RoutingManager::removeFolder(const QString &profileId)
{
    m_finished.remove(profileId);
    if (auto active = m_downloads.find(profileId); active != m_downloads.end()) {
        // Avoid re-entering the model in the middle of removing an owner.
        const auto waiting = std::exchange(active->waiting, {});
        QTimer::singleShot(0, this, [waiting] {
            for (const auto &notify : waiting) notify(false);
        });
    }
    for (const bool alternate : {false, true}) {
        const QString id = folderId(profileId, alternate);
        QDir(AppPaths::geoDir(id, false)).removeRecursively();
        if (!m_testMode && m_core.viaService())
            m_core.call(QStringLiteral("geoRemove"), {{QStringLiteral("profileId"), id}}, 10'000, [](const QJsonObject &, const QString &) {});
    }
}

}  // namespace limcore
