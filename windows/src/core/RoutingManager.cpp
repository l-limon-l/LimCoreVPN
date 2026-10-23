#include "core/RoutingManager.h"

#include "core/AppLog.h"
#include "core/AppPaths.h"
#include "core/GeoData.h"
#include "core/Lang.h"
#include "data/ConnectionOptions.h"

#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QSaveFile>
#include <QUuid>

namespace limcore {

namespace {

QString newId() { return QUuid::createUuid().toString(QUuid::WithoutBraces); }

QString takenName() { return Lang::t(QStringLiteral("Имя профиля уже используется. Выберите другое"), QStringLiteral("This profile name is already used. Choose another one")); }
QString invalidName() { return Lang::t(QStringLiteral("Недопустимое имя профиля"), QStringLiteral("Invalid profile name")); }

bool httpUrl(const QString &url)
{
    const QString t = url.trimmed().toLower();
    return t.startsWith(QLatin1String("https://")) || t.startsWith(QLatin1String("http://"));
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

void RoutingManager::save() const
{
    QSaveFile f(m_file);
    if (!f.open(QIODevice::WriteOnly)) return;
    f.write(QJsonDocument(m_store.toJson()).toJson(QJsonDocument::Compact));
    f.commit();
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
            if (e.notAvailable || !filesComplete(e.profile.id)) startDownload(e.profile.id, false);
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
        if (!text.isEmpty() && !httpUrl(text))
            return key == QLatin1String("geoipUrl") ? Lang::t(QStringLiteral("Ссылка на geo ip неверная"), QStringLiteral("The geo ip link is invalid"))
                                                     : Lang::t(QStringLiteral("Ссылка на geosite неверная"), QStringLiteral("The geosite link is invalid"));
        (key == QLatin1String("geoipUrl") ? p.geoipUrl : p.geositeUrl) = text;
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
        if (onAdd && (owner.selected != incoming.name || !owner.enabled || owner.providerDisabled)) {
            owner.selected = incoming.name;
            owner.enabled = true;
            owner.providerDisabled = false;
            commit();
        }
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
            AppLog::e(QStringLiteral("%1: routing profile: %2").arg(ownerName(subscriptionId), payload.error), AppLog::Tag::Subscription);
            continue;
        }
        const Outcome out = import(payload, subscriptionId, Source::Provider, true);
        if (out.added || out.updated)
            AppLog::i(QStringLiteral("%1: routing profile %2 %3").arg(ownerName(subscriptionId), out.name, out.added ? QStringLiteral("added") : QStringLiteral("updated")),
                      AppLog::Tag::Subscription);
    }
}

// ---- Geo files ----

QString RoutingManager::geoDir(const QString &profileId) const
{
    // The self-test has no core: the files go into the app's own (scratch) folder.
    return AppPaths::geoDir(profileId, !m_testMode && m_core.viaService());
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
    if (filesComplete(profileId) && !downloading(profileId)) return done(true);
    if (!downloading(profileId)) startDownload(profileId, false);
    if (m_downloads.contains(profileId)) m_downloads[profileId].waiting << done;
    else done(false);
}

int RoutingManager::progress(const QString &profileId) const { return m_downloads.value(profileId).progress; }

void RoutingManager::startDownload(const QString &profileId, bool provider)
{
    if (m_downloads.contains(profileId)) return;
    const auto [owner, e] = findById(profileId);
    if (!e) return;
    const RoutingProfile &from = e->pending ? *e->pending : e->profile;
    Download d;
    d.provider = provider;
    m_downloads.insert(profileId, d);
    m_progressTimer.start();
    emit geoChanged();
    const QString dir = geoDir(profileId);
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
            finishDownload(profileId, {});
        });
        return;
    }
    AppLog::i(QStringLiteral("downloading the geo files of ") + from.name, AppLog::Tag::Core);
    m_core.geo(profileId, from.geoipUrl, from.geositeUrl, ConnectionOptions::geoUserAgent(m_settings.text(QStringLiteral("geo_user_agent"))), dir,
               AppPaths::coreDir(), downloadProxy(), [this, profileId](const QString &, const QString &error) { finishDownload(profileId, error); });
}

void RoutingManager::finishDownload(const QString &profileId, const QString &coreError)
{
    const Download d = m_downloads.take(profileId);
    if (m_downloads.isEmpty()) m_progressTimer.stop();
    QString error = coreError;
    const QString dir = geoDir(profileId);
    // A download counts only when both files parse as geo lists.
    if (error.isEmpty())
        for (const char *name : {"geoip.dat", "geosite.dat"}) {
            QString why;
            if (!GeoData::readFile(dir + QLatin1Char('/') + QLatin1String(name), &why)) {
                error = QLatin1String(name) + QStringLiteral(": ") + why;
                break;
            }
        }
    const auto [owner, e] = findById(profileId);
    if (e) {
        if (error.isEmpty()) {
            const qint64 now = QDateTime::currentSecsSinceEpoch();
            e->geoip = {now, QFileInfo(dir + QStringLiteral("/geoip.dat")).size()};
            e->geosite = {now, QFileInfo(dir + QStringLiteral("/geosite.dat")).size()};
            e->geoError = false;
            e->notAvailable = false;
            if (d.provider) e->providerGeoAt = now;
            // The update's rules and its files replace the old ones together (5.3).
            if (e->pending) {
                e->profile = *e->pending;
                e->snapshot = *e->pending;
                e->pending.reset();
            }
            AppLog::i(QStringLiteral("geo files of %1 downloaded").arg(e->profile.name), AppLog::Tag::Core);
        } else {
            e->geoError = true;
            AppLog::e(QStringLiteral("geo files of %1: %2").arg(e->profile.name, error), AppLog::Tag::Core);
            emit message(Lang::t(QStringLiteral("Не удалось загрузить geo файлы для профиля: %1"), QStringLiteral("Couldn't download the geo files of the profile: %1"))
                             .arg(e->profile.name));
        }
        commit();
    }
    emit geoChanged();
    emit geoFinished(profileId, error);
    for (const auto &waiting : d.waiting) waiting(error.isEmpty());
}

void RoutingManager::pollProgress()
{
    for (auto it = m_downloads.begin(); it != m_downloads.end(); ++it) {
        const auto [owner, e] = findById(it.key());
        if (!e) continue;
        // The core downloads geoip.dat, then geosite.dat, each into a .part file first; the sizes
        // of the last download stand in for the total.
        const QString dir = geoDir(it.key());
        const QFileInfo ip(dir + QStringLiteral("/geoip.dat.part")), site(dir + QStringLiteral("/geosite.dat.part"));
        int value = it->progress;
        if (site.exists()) value = 50 + (e->geosite.size > 0 ? int(qMin<qint64>(49, 50 * site.size() / e->geosite.size)) : 0);
        else if (ip.exists()) value = e->geoip.size > 0 ? int(qMin<qint64>(49, 50 * ip.size() / e->geoip.size)) : 0;
        it->progress = qMax(it->progress, value);
    }
    emit geoChanged();
}

void RoutingManager::removeFolder(const QString &profileId)
{
    QDir(AppPaths::geoDir(profileId, false)).removeRecursively();
    if (!m_testMode && m_core.viaService())
        m_core.call(QStringLiteral("geoRemove"), {{QStringLiteral("profileId"), profileId}}, 10'000, [](const QJsonObject &, const QString &) {});
}

}  // namespace limcore
