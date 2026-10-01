#pragma once

#include <QAbstractListModel>
#include <QString>
#include <QStringList>

namespace limcore {

/**
 * The app's own log ("Основной лог"), kept in memory for the Logs screen and in app.log.
 * Every line carries a tag, as in Happ ("[30.09 13:02:14] [SUBSCRIPTION]: …"), so the Logs
 * screen can also show the lines of one area on their own. A list model for QML (roles
 * tag, error, text).
 */
class AppLog : public QAbstractListModel {
    Q_OBJECT

public:
    enum class Tag { Init, Core, Tun, Proxy, Subscription, Service, Ping, Ui };
    Q_ENUM(Tag)

    struct Line {
        Tag tag;
        bool error;
        QString text;
    };

    static AppLog &instance();

    static void i(const QString &message, Tag tag = Tag::Ui) { instance().add(tag, false, message); }
    static void e(const QString &message, Tag tag = Tag::Ui) { instance().add(tag, true, message); }

    /** Where the lines are also written; empty keeps them in memory only (tests). */
    void setFile(const QString &file) { m_file = file; }
    const QList<Line> &lines() const { return m_lines; }
    Q_INVOKABLE void clear();
    /** All lines as text, for copying and the report. */
    Q_INVOKABLE QString text() const;

    static QString tagName(Tag tag);

    int rowCount(const QModelIndex &parent = {}) const override;
    QVariant data(const QModelIndex &index, int role) const override;
    QHash<int, QByteArray> roleNames() const override;

signals:
    void added(const QString &text);

private:
    AppLog() = default;
    void add(Tag tag, bool error, const QString &message);

    enum Role { TagRole = Qt::UserRole + 1, ErrorRole, TextRole };
    static constexpr int MaxLines = 3000;
    QList<Line> m_lines;
    QString m_file;
};

}  // namespace limcore
