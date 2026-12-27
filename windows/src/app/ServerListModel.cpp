#include "app/ServerListModel.h"
#include "core/Lang.h"

#include <QScopeGuard>

#include <algorithm>
#include <limits>
#include <utility>

namespace limcore {

ServerListModel::ServerListModel(ProfileRepository &repository, Settings &settings, QObject *parent)
    : QAbstractListModel(parent), m_repository(repository), m_settings(settings)
{
    connect(&repository, &ProfileRepository::dataChanged, this, [this] {
        pruneGroups();
        updateMatches();
        rebuild();
    });
    connect(&repository, &ProfileRepository::expandRequested, this, [this](const QString &id) { if (isClosed(id)) setOpen(id, true); });
    connect(&settings, &Settings::changed, this, [this](const QString &key) {
        if (key == QLatin1String("sub_sort") || key == QLatin1String("subscriptions_collapse")) rebuild();
        if ((key == QLatin1String("sub_interval_hours") || key == QLatin1String("sub_auto_update")) && !m_rows.isEmpty()) {
            emit dataChanged(index(0), index(int(m_rows.size()) - 1), {AutoUpdateHoursRole});
        }
        if (key == QLatin1String("collapsed_groups") && !m_savingCollapse) {
            for (auto *pause : std::as_const(m_pauses)) pause->stop();
            for (auto *animation : std::as_const(m_animations)) animation->stop();
            m_progress.clear();
            m_closing.clear();
            const auto folded = m_settings.list(key);
            m_collapsed = QSet<QString>(folded.cbegin(), folded.cend());
            pruneGroups();
            rebuild();
            emit collapsedChanged();
        }
    });
    // Folded groups stay folded across runs (collapsed_groups: their ids).
    for (const QString &id : settings.list(QStringLiteral("collapsed_groups"))) m_collapsed.insert(id);
    pruneGroups();
    rebuild();
}

bool ServerListModel::empty() const { return m_repository.data().profiles.isEmpty() && m_repository.data().subscriptions.isEmpty(); }

void ServerListModel::setFilter(const QString &filter)
{
    if (filter == m_filter) return;
    m_filter = filter;
    updateMatches();
    emit filterChanged();
    rebuild();
}

void ServerListModel::toggleGroup(const QString &groupId)
{
    if (!m_settings.flag(QStringLiteral("subscriptions_collapse")) || !m_filter.trimmed().isEmpty() || !m_groupRanges.contains(groupId)) return;
    setOpen(groupId, isClosed(groupId));
}

void ServerListModel::toggleAll()
{
    if (!m_settings.flag(QStringLiteral("subscriptions_collapse")) || !m_filter.trimmed().isEmpty()) return;
    const bool open = anyCollapsed();
    const auto groups = m_groupRanges.keys();
    m_batchCollapse = true;
    for (const auto &id : groups) setOpen(id, open);
    m_batchCollapse = false;
    if (m_animate || m_settings.flag(QStringLiteral("desktop_reduce_motion"))) rebuild();
    saveCollapsed();
    emit collapsedChanged();
}

void ServerListModel::pruneGroups()
{
    const auto &data = m_repository.data();
    QSet<QString> live;
    for (const auto &sub : data.subscriptions) live.insert(sub.id);
    for (const auto &profile : data.profiles) {
        if (profile.subscriptionId.isEmpty()) { live.insert(ManualGroup); break; }
    }
    const auto count = m_collapsed.size() + m_closing.size();
    m_collapsed.intersect(live);
    m_closing.intersect(live);
    for (const auto &id : m_pauses.keys()) {
        if (live.contains(id)) continue;
        auto *pause = m_pauses.take(id);
        pause->stop();
        pause->deleteLater();
        if (auto *animation = m_animations.take(id)) {
            animation->stop();
            animation->deleteLater();
        }
        m_progress.remove(id);
    }
    if (m_collapsed.size() + m_closing.size() != count) {
        saveCollapsed();
        emit collapsedChanged();
    }
}

// How long a whole fold takes, and how long closing waits for the highlight to fade.
static constexpr int FoldMs = 300;
static constexpr int HighlightMs = 160;

bool ServerListModel::moving(const QString &groupId) const
{
    const QVariantAnimation *a = m_animations.value(groupId);
    const QTimer *pause = m_pauses.value(groupId);
    return (a && a->state() == QAbstractAnimation::Running) || (pause && pause->isActive());
}

void ServerListModel::saveCollapsed()
{
    QStringList ids = (m_collapsed + m_closing).values();
    m_savingCollapse = true;
    ids.sort();
    m_settings.set(QStringLiteral("collapsed_groups"), ids);
    m_savingCollapse = false;
}

void ServerListModel::setOpen(const QString &groupId, bool open)
{
    if (open != isClosed(groupId)) return;
    const auto save = qScopeGuard([this] {
        if (!m_batchCollapse) {
            saveCollapsed();
            emit collapsedChanged();
        }
    });
    if (m_settings.flag(QStringLiteral("desktop_reduce_motion"))) {
        if (auto *pause = m_pauses.value(groupId)) pause->stop();
        if (auto *animation = m_animations.value(groupId)) animation->stop();
        m_closing.remove(groupId);
        m_progress.remove(groupId);
        if (open) m_collapsed.remove(groupId);
        else m_collapsed.insert(groupId);
        if (!m_batchCollapse) rebuild();
        return;
    }
    QTimer *&pause = m_pauses[groupId];
    if (!pause) {
        pause = new QTimer(this);
        pause->setSingleShot(true);
        pause->setInterval(HighlightMs);
        connect(pause, &QTimer::timeout, this, [this, groupId] { animate(groupId, 0); });
    }
    if (!open) {
        // At rest the chosen server's highlight fades first; halfway through a move it's already gone.
        const bool atRest = !moving(groupId);
        m_closing.insert(groupId);
        if (atRest) {
            m_progress[groupId] = 1;
            groupChanged(groupId);
            pause->start();
        } else {
            groupChanged(groupId);
            animate(groupId, 0);
        }
        return;
    }
    pause->stop();
    if (m_closing.remove(groupId)) {
        // Its rows are still there: unfold them from wherever they are.
        groupChanged(groupId);
        animate(groupId, 1);
        return;
    }
    // Insert the rows at no height, then unfold them.
    m_collapsed.remove(groupId);
    m_progress[groupId] = 0;
    m_animate = true;
    if (!m_batchCollapse) rebuild();
    animate(groupId, 1);
}

void ServerListModel::animate(const QString &groupId, double to)
{
    QVariantAnimation *&a = m_animations[groupId];
    if (!a) {
        a = new QVariantAnimation(this);
        connect(a, &QVariantAnimation::valueChanged, this, [this, groupId](const QVariant &v) {
            m_progress[groupId] = v.toDouble();
            groupChanged(groupId);
        });
        connect(a, &QVariantAnimation::finished, this, [this, groupId] { foldDone(groupId); });
    }
    const double from = m_progress.value(groupId, to > 0.5 ? 0.0 : 1.0);
    a->stop();
    a->setStartValue(from);
    a->setEndValue(to);
    // A turn halfway carries on from there: shorter, and without easing in again.
    const bool fromRest = from <= 0.0 || from >= 1.0;
    a->setEasingCurve(fromRest ? QEasingCurve::InOutCubic : QEasingCurve::OutCubic);
    a->setDuration(std::max(1, int(FoldMs * std::abs(to - from))));
    a->start();
}

void ServerListModel::foldDone(const QString &groupId)
{
    const double to = m_animations.value(groupId)->endValue().toDouble();
    if (to <= 0.0) {
        if (!m_closing.remove(groupId)) return;
        m_progress.remove(groupId);
        m_collapsed.insert(groupId);
        // All groups finishing on the same frame can leave in one update.
        if (!m_foldQueued) {
            m_foldQueued = true;
            QTimer::singleShot(0, this, [this] {
                m_foldQueued = false;
                m_animate = true;
                rebuild();
            });
        }
        return;
    }
    m_progress.remove(groupId);
    groupChanged(groupId);
}

void ServerListModel::groupChanged(const QString &groupId)
{
    const auto range = m_groupRanges.constFind(groupId);
    if (range != m_groupRanges.cend()) {
        emit dataChanged(index(range->first), index(range->second), {FoldedRole, CollapsedRole, ProgressRole, SettledRole});
    }
}

namespace {
bool isRegionalIndicator(uint c) { return c >= 0x1F1E6 && c <= 0x1F1FF; }

// Spaces and invisible format characters: right-to-left names often carry direction marks
// (U+200E/F, U+202A–E, U+2066–9) or a BOM around the flag.
bool isInvisible(uint c) { return QChar::isSpace(c) || QChar::category(c) == QChar::Other_Format; }

QList<uint> trimInvisible(QList<uint> codes)
{
    while (!codes.isEmpty() && isInvisible(codes.first())) codes.removeFirst();
    while (!codes.isEmpty() && isInvisible(codes.last())) codes.removeLast();
    return codes;
}

QString fromCodes(const QList<uint> &codes)
{
    return QString::fromUcs4(reinterpret_cast<const char32_t *>(codes.constData()), codes.size());
}

QString flagCode(uint a, uint b) { return QString(QChar(u'a' + (a - 0x1F1E6))) + QChar(u'a' + (b - 0x1F1E6)); }
}

QPair<QString, QString> ServerListModel::splitFlag(const QString &name)
{
    const QList<uint> codes = trimInvisible(name.toUcs4());
    const QString trimmed = fromCodes(codes);
    // Two regional indicators make a country flag (🇫🇮 → "fi"), at the start of the name
    // or, as right-to-left names often have it, at the end ("هلند 🇳🇱").
    if (codes.size() > 2 && isRegionalIndicator(codes[0]) && isRegionalIndicator(codes[1])) {
        const QList<uint> rest = trimInvisible(codes.mid(2));
        if (!rest.isEmpty()) return {flagCode(codes[0], codes[1]), fromCodes(rest)};
    }
    const qsizetype n = codes.size();
    if (n > 2 && isRegionalIndicator(codes[n - 2]) && isRegionalIndicator(codes[n - 1])
        && !(n > 3 && isRegionalIndicator(codes[n - 3]))) {
        const QList<uint> rest = trimInvisible(codes.first(n - 2));
        if (!rest.isEmpty()) return {flagCode(codes[n - 2], codes[n - 1]), fromCodes(rest)};
    }
    // Some feeds put a region before a number, e.g. "Stockholm 🇸🇪 21".
    for (qsizetype i = 1; i + 2 < n; ++i) {
        if (isRegionalIndicator(codes[i]) && isRegionalIndicator(codes[i + 1])) {
            const QString left = fromCodes(trimInvisible(codes.first(i)));
            const QString right = fromCodes(trimInvisible(codes.mid(i + 2)));
            return {flagCode(codes[i], codes[i + 1]), (left + QLatin1Char(' ') + right).trimmed()};
        }
    }
    // Other flags (🏳️, 🏴…) are dropped with their variation selectors and shown as a globe.
    if (!codes.isEmpty() && (codes[0] == 0x1F3F3 || codes[0] == 0x1F3F4)) {
        qsizetype i = 1;
        while (i < codes.size() && (codes[i] == 0xFE0F || codes[i] == 0x200D || (codes[i] >= 0xE0000 && codes[i] <= 0xE007F) || codes[i] == 0x1F308 || codes[i] == 0x26A7))
            ++i;
        if (i < codes.size()) return {QString(), QString::fromUcs4(reinterpret_cast<const char32_t *>(codes.constData() + i), codes.size() - i).trimmed()};
    }
    return {QString(), trimmed};
}

void ServerListModel::updateMatches()
{
    m_matches.clear();
    const auto term = m_filter.trimmed();
    if (term.isEmpty()) return;
    struct Country { const char *code, *en, *ru; };
    static constexpr Country countries[] = {
#include "app/CountryNames.inc"
    };
    QSet<QString> matchingCountries;
    for (const auto &country : countries) {
        if (QLatin1String(country.code).contains(term, Qt::CaseInsensitive) ||
            QString::fromUtf8(country.en).contains(term, Qt::CaseInsensitive) ||
            QString::fromUtf8(country.ru).contains(term, Qt::CaseInsensitive))
            matchingCountries.insert(QString::fromLatin1(country.code));
    }
    for (const auto &profile : m_repository.data().profiles) {
        if (profile.name.contains(term, Qt::CaseInsensitive) || profile.address.contains(term, Qt::CaseInsensitive) ||
            profile.description.contains(term, Qt::CaseInsensitive) ||
            (profile.outbound && profile.outbound->address.contains(term, Qt::CaseInsensitive)) ||
            (!matchingCountries.isEmpty() && matchingCountries.contains(splitFlag(profile.name).first)))
            m_matches.insert(profile.id);
    }
}

namespace {

using Profiles = QList<const Profile *>;

// The list, tray and Linux control interface must agree even while the user
// is filtering or collapsing groups. Partition the profiles once per snapshot.
template<class Visit>
void forGroups(const StoredData &data, Visit visit)
{
    QHash<QString, Profiles> grouped;
    for (const auto &p : data.profiles) grouped[p.subscriptionId].append(&p);
    for (bool pinned : {true, false})
        for (const auto &s : data.subscriptions)
            if (s.pinned == pinned) visit(s.id, &s, grouped.value(s.id));
    const auto manual = grouped.value(QString());
    if (!manual.isEmpty()) visit(ServerListModel::ManualGroup, nullptr, manual);
}

QVariantList entries(const Profiles &profiles)
{
    QVariantList list;
    list.reserve(profiles.size());
    for (const auto *p : profiles) {
        const auto [flag, name] = ServerListModel::splitFlag(p->name);
        list << QVariantMap{{QStringLiteral("id"), p->id}, {QStringLiteral("name"), name}, {QStringLiteral("flag"), flag}};
    }
    return list;
}

}  // namespace

bool ServerListModel::sortProfiles(Profiles &visible, const Subscription *subscription, ServerSort defaultSort) const
{
    switch (subscription && subscription->sort ? *subscription->sort : defaultSort) {
    case ServerSort::Name:
        std::stable_sort(visible.begin(), visible.end(), [](const Profile *a, const Profile *b) { return a->name.compare(b->name, Qt::CaseInsensitive) < 0; });
        break;
    case ServerSort::Ping: {
        if (visible.size() < 2) break;
        // Each lookup crosses into the controller. Snapshot the delay once
        // and keep provider order for ties, errors and unfinished probes.
        struct Ranked { qint64 delay; const Profile *profile; };
        QList<Ranked> ranked;
        ranked.reserve(visible.size());
        for (const auto *profile : std::as_const(visible)) {
            const auto ms = ping(profile->id);
            ranked.append({ms >= 0 ? ms : std::numeric_limits<qint64>::max(), profile});
        }
        std::stable_sort(ranked.begin(), ranked.end(), [](const Ranked &a, const Ranked &b) { return a.delay < b.delay; });
        for (qsizetype i = 0; i < ranked.size(); ++i) visible[i] = ranked[i].profile;
        return true;
    }
    case ServerSort::None: break;
    }
    return false;
}

ServerSort ServerListModel::defaultSortOrder() const
{
    return serverSortFromName(m_settings.text(QStringLiteral("sub_sort"))).value_or(ServerSort::None);
}

QVariantList ServerListModel::serverGroups(bool includeEntries) const
{
    QVariantList groups;
    const auto order = defaultSortOrder();
    forGroups(m_repository.data(), [&](const QString &id, const Subscription *s, Profiles profiles) {
        const auto title = s ? s->title() : Lang::t(QStringLiteral("Мои серверы"), QStringLiteral("My servers"));
        QVariantMap group{{QStringLiteral("id"), id}, {QStringLiteral("title"), title}, {QStringLiteral("count"), int(profiles.size())}};
        if (includeEntries) {
            sortProfiles(profiles, s, order);
            group.insert(QStringLiteral("servers"), entries(profiles));
        }
        groups.append(group);
    });
    return groups;
}

QVariantList ServerListModel::serverEntries(const QString &groupId) const
{
    const auto &data = m_repository.data();
    Profiles profiles;
    if (groupId.isEmpty()) {
        profiles.reserve(data.profiles.size());
        for (const auto &profile : data.profiles) profiles.append(&profile);
    } else {
        const auto owner = groupId == ManualGroup ? QString() : groupId;
        for (const auto &profile : data.profiles)
            if (profile.subscriptionId == owner) profiles.append(&profile);
        const Subscription *subscription = nullptr;
        for (const auto &sub : data.subscriptions)
            if (sub.id == owner) { subscription = &sub; break; }
        sortProfiles(profiles, subscription, defaultSortOrder());
    }
    return entries(profiles);
}

void ServerListModel::rebuild() { rebuildRows(false); }
void ServerListModel::updatePings()
{
    if (m_sortedByPing) rebuildRows(true);
}

void ServerListModel::rebuildRows(bool pingsOnly)
{
    const StoredData previousSnapshot = std::exchange(m_snapshot, m_repository.data());
    QList<Row> previous = m_rows;
    const bool animate = std::exchange(m_animate, false);
    m_rows.clear();
    const StoredData &data = m_snapshot;
    const bool filtering = !m_filter.trimmed().isEmpty();
    m_groupRanges.clear();
    m_rows.reserve(data.subscriptions.size() + data.profiles.size() + 1);
    const bool canCollapse = m_settings.flag(QStringLiteral("subscriptions_collapse"));
    const ServerSort defaultSort = defaultSortOrder();

    m_sortedByPing = false;
    auto group = [&](const QString &id, const Subscription *subscription, const QList<const Profile *> &profiles) {
        const int first = int(m_rows.size());
        const bool open = !canCollapse || !m_collapsed.contains(id) || filtering;
        QList<const Profile *> visible;
        if (filtering) {
            visible.reserve(profiles.size());
            for (const Profile *p : profiles)
                if (m_matches.contains(p->id)) visible.append(p);
            if (visible.isEmpty()) return;
        } else if (open) visible = profiles;
        const int shown = int(filtering ? visible.size() : profiles.size());
        if (sortProfiles(visible, subscription, defaultSort)) m_sortedByPing = true;
        Row header;
        header.header = true;
        header.groupId = id;
        header.subscription = subscription;
        header.count = int(profiles.size());
        header.shown = shown;
        header.collapsed = !open;
        header.hasRows = !visible.isEmpty();
        m_rows << header;
        for (qsizetype i = 0; i < visible.size(); ++i) {
            Row row;
            row.groupId = id;
            row.subscription = subscription;
            row.profile = visible[i];
            row.last = i == visible.size() - 1;
            m_rows << row;
        }
        m_groupRanges.insert(id, {first, int(m_rows.size()) - 1});
    };

    forGroups(data, group);
    // Live sorting changes only the profiles occupying the visible slots.
    // Avoid destroying delegates and dropping the scroll position for each batch.
    if (pingsOnly && previous.size() == m_rows.size()) {
        bool compatible = true;
        int first = -1, last = -1;
        for (int i = 0; i < m_rows.size(); ++i) {
            const auto &before = previous.at(i);
            const auto &after = m_rows.at(i);
            if (before.groupId != after.groupId || before.header != after.header) { compatible = false; break; }
            if (before.profile != after.profile) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (compatible) {
            if (first >= 0) emit dataChanged(index(first), index(last), {ProfileIdRole, NameRole, FlagRole, SummaryRole, EditableRole});
            return;
        }
    }
    // The same rows in the same order (a ping came in, a subscription was refreshed): their data
    // changes in place, so the list keeps its scroll position. Anything else resets it.
    auto same = [](const Row &a, const Row &b) {
        return a.header == b.header && a.groupId == b.groupId && a.subscription == b.subscription && a.profile == b.profile
            && a.collapsed == b.collapsed && a.hasRows == b.hasRows && a.last == b.last && a.count == b.count && a.shown == b.shown;
    };
    bool unchanged = previous.size() == m_rows.size();
    for (qsizetype i = 0; unchanged && i < m_rows.size(); ++i) unchanged = same(previous[i], m_rows[i]);
    if (unchanged) {
        if (!m_rows.isEmpty()) emit dataChanged(index(0), index(int(m_rows.size()) - 1));
    } else {
        const QList<Row> rows = m_rows;
        m_rows = previous;
        if (!animate || !moveTo(rows)) {
            beginResetModel();
            m_rows = rows;
            endResetModel();
        }
    }
    emit emptyChanged();
}

bool ServerListModel::moveTo(const QList<Row> &rows)
{
    // Opening or closing groups only adds or drops server rows, everything else keeps its order:
    // those rows are inserted and removed one run at a time, so the list can animate them.
    using Key = QString;
    auto key = [](const Row &r) { return (r.header ? QStringLiteral("h|") : QStringLiteral("s|")) + r.groupId + QLatin1Char('|') + QString::number(quintptr(r.profile)); };
    QSet<Key> before, after;
    for (const Row &r : m_rows) before.insert(key(r));
    for (const Row &r : rows) after.insert(key(r));
    QList<Key> keptBefore, keptAfter;
    for (const Row &r : m_rows) if (after.contains(key(r))) keptBefore << key(r);
    for (const Row &r : rows) if (before.contains(key(r))) keptAfter << key(r);
    if (keptBefore != keptAfter) return false;

    int i = 0;
    qsizetype j = 0;
    while (j < rows.size()) {
        if (i < m_rows.size() && key(m_rows[i]) == key(rows[j])) {
            m_rows[i++] = rows[j++];
            continue;
        }
        if (i < m_rows.size() && !after.contains(key(m_rows[i]))) {
            int end = i;
            while (end + 1 < m_rows.size() && !after.contains(key(m_rows[end + 1]))) ++end;
            beginRemoveRows({}, i, end);
            m_rows.remove(i, end - i + 1);
            endRemoveRows();
            continue;
        }
        qsizetype end = j;
        while (end + 1 < rows.size() && !before.contains(key(rows[end + 1]))) ++end;
        beginInsertRows({}, i, i + int(end - j));
        for (qsizetype k = j; k <= end; ++k) m_rows.insert(i + int(k - j), rows[k]);
        endInsertRows();
        i += int(end - j + 1);
        j = end + 1;
    }
    if (i < m_rows.size()) {
        beginRemoveRows({}, i, int(m_rows.size()) - 1);
        m_rows.remove(i, m_rows.size() - i);
        endRemoveRows();
    }
    // Headers changed their arrow, rows their "last" corner.
    if (!m_rows.isEmpty()) emit dataChanged(index(0), index(int(m_rows.size()) - 1));
    return true;
}

int ServerListModel::rowCount(const QModelIndex &parent) const { return parent.isValid() ? 0 : int(m_rows.size()); }

QVariant ServerListModel::data(const QModelIndex &index, int role) const
{
    if (!index.isValid() || index.row() >= m_rows.size()) return {};
    const Row &row = m_rows[index.row()];
    const Subscription *s = row.subscription;
    switch (role) {
    case KindRole: return row.header ? QStringLiteral("header") : QStringLiteral("server");
    case GroupIdRole: return row.groupId;
    case TitleRole: return s ? s->title() : QString();
    case PinnedRole: return s && s->pinned;
    case UpdatedAtRole: return s ? s->updatedAt : 0;
    case AutoUpdateHoursRole: {
        if (!s || !s->autoUpdate || !m_settings.flag(QStringLiteral("sub_auto_update"))) return 0;
        return s->effectiveIntervalHours(m_settings.number(QStringLiteral("sub_interval_hours")));
    }
    case UsedRole: return s ? s->upload + s->download : 0;
    case TotalRole: return s ? s->total : 0;
    case ExpireRole: return s ? s->expire : 0;
    case SupportUrlRole: return s ? s->supportUrl : QString();
    case AnnounceRole: return s ? s->announce : QString();
    case CountRole: return row.count;
    case ShownRole: return row.shown;
    case CollapsedRole: return row.collapsed;
    // Closed or closing (the header's arrow).
    case FoldedRole: return row.collapsed || m_closing.contains(row.groupId);
    case ProgressRole: return progress(row);
    // Open and still: the rows show their own tile and the chosen server's highlight.
    case SettledRole: return !row.collapsed && !m_closing.contains(row.groupId) && !m_progress.contains(row.groupId);
    case IsSubscriptionRole: return s != nullptr;
    case UrlHiddenRole: return s && s->encrypted;
    case HasRowsRole: return row.hasRows;
    // The provider's expiry warning (sub-expire / notification-subs-expire) and its link.
    case ExpireAlertRole: return s && s->expire > 0 && (s->expireNotify || s->expireBanner);
    case RenewUrlRole: return !s ? QString() : !s->renewUrl.isEmpty() ? s->renewUrl : !s->webPageUrl.isEmpty() ? s->webPageUrl : s->supportUrl;
    // The provider's info block (sub-info-*).
    case InfoTextRole: return s && s->info ? s->info->text : QString();
    case InfoColorRole: return s && s->info ? s->info->color : QString();
    case InfoButtonTextRole: return s && s->info ? s->info->buttonText : QString();
    case InfoButtonUrlRole: return s && s->info ? s->info->buttonUrl : QString();
    case ProfileIdRole: return row.profile ? row.profile->id : QString();
    case NameRole: return row.profile ? splitFlag(row.profile->name).second : QString();
    case FlagRole: return row.profile ? splitFlag(row.profile->name).first : QString();
    case SummaryRole: {
        if (!row.profile) return QString();
        const QString summary = row.profile->summary();
        return summary.isEmpty() ? row.profile->description : summary;
    }
    case LastRole: return row.last;
    case EditableRole: return !s || !s->hideSettings;
    default: return {};
    }
}

QHash<int, QByteArray> ServerListModel::roleNames() const
{
    return {
        {KindRole, "kind"},
        {GroupIdRole, "groupId"},
        {TitleRole, "title"},
        {PinnedRole, "pinned"},
        {UpdatedAtRole, "updatedAt"},
        {AutoUpdateHoursRole, "autoUpdateHours"},
        {UsedRole, "used"},
        {TotalRole, "total"},
        {ExpireRole, "expire"},
        {SupportUrlRole, "supportUrl"},
        {AnnounceRole, "announce"},
        {CountRole, "count"},
        {ShownRole, "shown"},
        {CollapsedRole, "collapsed"},
        {FoldedRole, "folded"},
        {ProgressRole, "progress"},
        {SettledRole, "settled"},
        {IsSubscriptionRole, "isSubscription"},
        {UrlHiddenRole, "urlHidden"},
        {HasRowsRole, "hasRows"},
        {ExpireAlertRole, "expireAlert"},
        {RenewUrlRole, "renewUrl"},
        {InfoTextRole, "infoText"},
        {InfoColorRole, "infoColor"},
        {InfoButtonTextRole, "infoButtonText"},
        {InfoButtonUrlRole, "infoButtonUrl"},
        {ProfileIdRole, "profileId"},
        {NameRole, "name"},
        {FlagRole, "flag"},
        {SummaryRole, "summary"},
        {LastRole, "last"},
        {EditableRole, "editable"},
    };
}

}  // namespace limcore
