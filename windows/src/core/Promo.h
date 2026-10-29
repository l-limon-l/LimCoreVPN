#pragma once

#include <QNetworkAccessManager>
#include <QObject>
#include <QVariantList>

namespace limcore {

/**
 * Promo cards above the server list, shared with the Android app: promo.json on
 * limcore.org/updates/promo, with the public repo github.com/l-limon-l/LimCore-Promo as the
 * fallback (format in its README, docs/promo-repo):
 *
 *     {"show": true, "cards": [{"url": "https://t.me/channel", "title": {"ru": "…", "en": "…"},
 *       "subtitle": "…", "icon": "icons/x.png" | "https://…" | "telegram", "color": "#229ED9",
 *       "platforms": ["android", "windows"], "show": true}]}
 *
 * The last fetched file and its pictures are kept in %APPDATA%\LimCore\promo, so the cards show
 * at once on the next start; nothing is shown before the first fetch.
 */
class Promo : public QObject {
    Q_OBJECT
    /**
     * The cards to show (empty while switched off): url, title and subtitle (maps by language,
     * "" for any), mark (a built-in badge: telegram, instagram, whatsapp, vk, youtube, globe, or ""),
     * image (a file:/// URL of the downloaded picture, or ""), colors (badge background).
     */
    Q_PROPERTY(QVariantList cards READ cards NOTIFY changed)

public:
    static inline const QString Repository = QStringLiteral("l-limon-l/LimCore-Promo");
    static inline const QString Platform = QStringLiteral("windows");
    /** The site first, then GitHub (raw.githubusercontent.com is blocked by some providers;
     * github.com/…/raw redirects to it). */
    static inline const QStringList Bases{
        QStringLiteral("https://limcore.org/updates/promo/"),
        QStringLiteral("https://raw.githubusercontent.com/") + Repository + QStringLiteral("/main/"),
        QStringLiteral("https://github.com/") + Repository + QStringLiteral("/raw/main/"),
    };

    /** [dir] keeps promo.json and the pictures. */
    explicit Promo(const QString &dir, QObject *parent = nullptr);

    QVariantList cards() const { return m_cards; }

    /** Fetches promo.json and the pictures it names. */
    Q_INVOKABLE void refresh();

    /** One card of promo.json as parsed, with where its picture comes from. */
    struct Card {
        QString url;
        QVariantMap title, subtitle;
        QString mark;
        /** A file of the repo or an https URL; empty without a picture. */
        QString iconSource;
        QStringList colors;
    };
    /** The cards of promo.json for [platform]; none when it is switched off or isn't valid. */
    static QList<Card> parse(const QByteArray &json, const QString &platform);
    /** Where [iconSource] is kept in [dir] (named by its hash, with its extension). */
    static QString iconPath(const QString &dir, const QString &iconSource);

signals:
    void changed();

private:
    void fetch(const QString &path, int base, std::function<void(const QByteArray &, const QString &)> done);
    void load();

    QString m_dir;
    QNetworkAccessManager m_network;
    QVariantList m_cards;
    bool m_busy = false;
};

}  // namespace limcore
