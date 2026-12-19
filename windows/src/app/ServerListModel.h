#pragma once

#include "data/ProfileRepository.h"
#include "data/Settings.h"

#include <QAbstractListModel>
#include <QSet>
#include <QTimer>
#include <QVariantAnimation>
#include <functional>

namespace limcore {

/**
 * The server list as QML shows it, as in Happ: a card per subscription (its header row, then
 * its servers) and "My servers" for the ones added by hand. One flat list of rows of two
 * kinds, "header" and "server", filtered by the search text and the collapsed groups, servers
 * sorted as their subscription (or Settings) asks.
 */
class ServerListModel : public QAbstractListModel {
    Q_OBJECT
    Q_PROPERTY(QString filter READ filter WRITE setFilter NOTIFY filterChanged)
    Q_PROPERTY(bool allCollapsed READ allCollapsed NOTIFY collapsedChanged)
    Q_PROPERTY(bool empty READ empty NOTIFY emptyChanged)

public:
    static inline const QString ManualGroup = QStringLiteral("manual");

    enum Role {
        KindRole = Qt::UserRole + 1,
        GroupIdRole,
        // Header rows
        TitleRole,
        PinnedRole,
        UpdatedAtRole,
        AutoUpdateHoursRole,
        UsedRole,
        TotalRole,
        ExpireRole,
        SupportUrlRole,
        AnnounceRole,
        CountRole,
        ShownRole,
        CollapsedRole,
        FoldedRole,
        ProgressRole,
        SettledRole,
        IsSubscriptionRole,
        UrlHiddenRole,
        HasRowsRole,
        ExpireAlertRole,
        RenewUrlRole,
        InfoTextRole,
        InfoColorRole,
        InfoButtonTextRole,
        InfoButtonUrlRole,
        // Server rows
        ProfileIdRole,
        NameRole,
        FlagRole,
        SummaryRole,
        LastRole,
        EditableRole,
    };

    ServerListModel(ProfileRepository &repository, Settings &settings, QObject *parent = nullptr);

    QString filter() const { return m_filter; }
    void setFilter(const QString &filter);
    bool allCollapsed() const { return !m_collapsed.isEmpty(); }
    bool empty() const;

    /** Pings for "sort by delay": absent = not measured, < 0 = failed or measuring. */
    std::function<qint64(const QString &profileId)> ping = [](const QString &) { return qint64(-1); };

    Q_INVOKABLE void toggleGroup(const QString &groupId);
    /** Collapses every group, or opens them all if any is collapsed. */
    Q_INVOKABLE void toggleAll();
    /** Rebuilds the rows (data, settings or pings changed). */
    Q_INVOKABLE void rebuild();
    bool sortedByPing() const { return m_sortedByPing; }

    int rowCount(const QModelIndex &parent = {}) const override;
    QVariant data(const QModelIndex &index, int role) const override;
    QHash<int, QByteArray> roleNames() const override;

    /** "🇫🇮 Finland" → ("fi", "Finland"); names without a flag emoji keep their text. */
    static QPair<QString, QString> splitFlag(const QString &name);

signals:
    void filterChanged();
    void collapsedChanged();
    void emptyChanged();

private:
    struct Row {
        bool header = false;
        QString groupId;
        const Subscription *subscription = nullptr;
        int count = 0;
        /** Headers: the servers listed when the group is open. */
        int shown = 0;
        bool collapsed = false;
        bool hasRows = false;
        const Profile *profile = nullptr;
        bool last = false;
    };

    ProfileRepository &m_repository;
    Settings &m_settings;
    QList<Row> m_rows;
    QString m_filter;
    QSet<QString> m_collapsed;
    /** The next rebuild opens or closes groups: rows are inserted and removed, not reset. */
    bool m_animate = false;
    bool m_sortedByPing = false;
    /** Groups closing: their rows are still listed, folding away. */
    QSet<QString> m_closing;
    /** How far a moving group is open (0..1); absent = at rest (open, or collapsed). The header's
     *  card and its rows all take their size from this one value, so they can't drift apart. */
    QHash<QString, double> m_progress;
    QHash<QString, QVariantAnimation *> m_animations;
    /** Closing waits for the chosen server's highlight to fade. */
    QHash<QString, QTimer *> m_pauses;

    bool moveTo(const QList<Row> &rows);
    /** Writes the folded groups (closed or closing) to the collapsed_groups setting. */
    void saveCollapsed();
    bool isClosed(const QString &groupId) const { return m_collapsed.contains(groupId) || m_closing.contains(groupId); }
    double progress(const Row &row) const { return m_progress.value(row.groupId, row.collapsed ? 0.0 : 1.0); }
    bool moving(const QString &groupId) const;
    /** Opens or closes a group: its rows arrive at no height and unfold, or fold away and leave. */
    void setOpen(const QString &groupId, bool open);
    void animate(const QString &groupId, double to);
    void foldDone(const QString &groupId);
    /** The group's header and rows changed their fold. */
    void groupChanged(const QString &groupId);
};

}  // namespace limcore
