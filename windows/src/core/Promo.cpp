#include "core/Promo.h"

#include "core/AppLog.h"

#include <QBuffer>
#include <QCryptographicHash>
#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QImageReader>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkReply>
#include <QPainter>
#include <QPainterPath>
#include <QSaveFile>
#include <QUrl>
#include <memory>

namespace limcore {

namespace {

const QStringList Marks{
    QStringLiteral("telegram"), QStringLiteral("instagram"), QStringLiteral("whatsapp"),
    QStringLiteral("vk"), QStringLiteral("youtube"), QStringLiteral("globe"),
};

/** A text or a map of texts by language → {language: text} ("" for any language). */
QVariantMap texts(const QJsonValue &value)
{
    QVariantMap out;
    if (value.isString()) {
        if (!value.toString().trimmed().isEmpty()) out.insert(QString(), value.toString());
    } else if (value.isObject()) {
        const QJsonObject o = value.toObject();
        for (auto it = o.begin(); it != o.end(); ++it)
            if (it.value().isString() && !it.value().toString().trimmed().isEmpty()) out.insert(it.key().toLower(), it.value().toString());
    }
    return out;
}

/** "#RGB", "#RRGGBB" or "#AARRGGBB" → "#RRGGBB"/"#AARRGGBB"; empty if it isn't a color. */
QString color(const QString &text)
{
    QString hex = text.trimmed();
    if (hex.startsWith(QLatin1Char('#'))) hex.remove(0, 1);
    bool ok = false;
    hex.toUInt(&ok, 16);
    if (!ok) return {};
    if (hex.size() == 3) {
        QString full;
        for (const QChar c : hex) full += QString(2, c);
        hex = full;
    }
    return hex.size() == 6 || hex.size() == 8 ? QLatin1Char('#') + hex.toUpper() : QString();
}

bool flag(const QJsonValue &value, bool fallback)
{
    if (value.isBool()) return value.toBool();
    if (value.isDouble()) return value.toDouble() != 0;
    return fallback;
}

/** Paint the circular icon before Qt Quick displays it, including on the software backend. */
QString roundIcon(const QString &path)
{
    if (path.isEmpty()) return {};
    QImageReader reader(path);
    reader.setAutoTransform(true);
    const QImage original = reader.read();
    if (original.isNull()) return {};
    const int crop = qMin(original.width(), original.height());
    const QRect source((original.width() - crop) / 2, (original.height() - crop) / 2, crop, crop);
    QImage icon(160, 160, QImage::Format_ARGB32_Premultiplied);
    icon.fill(Qt::transparent);
    {
        QPainter painter(&icon);
        painter.setRenderHints(QPainter::Antialiasing | QPainter::SmoothPixmapTransform);
        QPainterPath circle;
        circle.addEllipse(QRectF(icon.rect()));
        painter.setClipPath(circle);
        painter.drawImage(icon.rect(), original, source);
    }
    QBuffer png;
    png.open(QIODevice::WriteOnly);
    return icon.save(&png, "PNG")
        ? QStringLiteral("data:image/png;base64,") + QString::fromLatin1(png.data().toBase64())
        : QString();
}

}  // namespace

Promo::Promo(const QString &dir, QObject *parent) : QObject(parent), m_dir(dir)
{
    load();
}

QList<Promo::Card> Promo::parse(const QByteArray &json, const QString &platform)
{
    const QJsonObject root = QJsonDocument::fromJson(json).object();
    QList<Card> cards;
    if (root.isEmpty() || !flag(root.value(QStringLiteral("show")), true)) return cards;
    for (const QJsonValue &value : root.value(QStringLiteral("cards")).toArray()) {
        const QJsonObject o = value.toObject();
        if (!flag(o.value(QStringLiteral("show")), true)) continue;
        if (o.value(QStringLiteral("platforms")).isArray()) {
            bool here = false;
            for (const QJsonValue &p : o.value(QStringLiteral("platforms")).toArray()) here |= p.toString().toLower() == platform;
            if (!here) continue;
        }
        Card card;
        card.url = o.value(QStringLiteral("url")).toString().trimmed();
        if (!card.url.startsWith(QLatin1String("https://")) && !card.url.startsWith(QLatin1String("tg://"))) continue;
        card.title = texts(o.value(QStringLiteral("title")));
        card.subtitle = texts(o.value(QStringLiteral("subtitle")));
        const QString icon = o.value(QStringLiteral("icon")).toString().trimmed();
        if (Marks.contains(icon.toLower())) card.mark = icon.toLower();
        else card.iconSource = icon;
        const QJsonValue colors = o.value(QStringLiteral("color"));
        const QJsonArray list = colors.isArray() ? colors.toArray() : QJsonArray{colors};
        for (const QJsonValue &c : list)
            if (const QString parsed = color(c.toString()); !parsed.isEmpty()) card.colors << parsed;
        cards << card;
    }
    return cards;
}

QString Promo::iconPath(const QString &dir, const QString &iconSource)
{
    const QString hash = QString::fromLatin1(QCryptographicHash::hash(iconSource.toUtf8(), QCryptographicHash::Sha1).toHex().left(16));
    // Keep the format so Qt can load the original from the cache.
    QString suffix = QFileInfo(QUrl(iconSource).path()).suffix().toLower();
    if (suffix.isEmpty() || suffix.size() > 4) suffix = QStringLiteral("png");
    return dir + QStringLiteral("/icon-") + hash + QLatin1Char('.') + suffix;
}

void Promo::load()
{
    QFile file(m_dir + QStringLiteral("/promo.json"));
    QVariantList cards;
    if (file.open(QIODevice::ReadOnly)) {
        for (const Card &card : parse(file.readAll(), Platform)) {
            const QString icon = card.iconSource.isEmpty() ? QString() : iconPath(m_dir, card.iconSource);
            cards << QVariantMap{
                {QStringLiteral("url"), card.url},
                {QStringLiteral("title"), card.title},
                {QStringLiteral("subtitle"), card.subtitle},
                {QStringLiteral("mark"), card.mark},
                // An unavailable picture leaves the badge of the link's host.
                {QStringLiteral("image"), roundIcon(icon)},
                {QStringLiteral("colors"), card.colors},
            };
        }
    }
    m_cards = cards;
    emit changed();
}

void Promo::fetch(const QString &path, int base, std::function<void(const QByteArray &, const QString &)> done)
{
    const bool absolute = path.startsWith(QLatin1String("https://"));
    QUrl url(absolute ? path : Bases[base] + path);
    // GitHub's raw files are cached for 5 minutes: a fresh query asks past the cache.
    if (path == QLatin1String("promo.json")) url.setQuery(QStringLiteral("t=") + QString::number(QDateTime::currentSecsSinceEpoch()));
    QNetworkRequest request(url);
    request.setAttribute(QNetworkRequest::CacheLoadControlAttribute, QNetworkRequest::AlwaysNetwork);
    request.setHeader(QNetworkRequest::UserAgentHeader, QStringLiteral("LimCore/") + QStringLiteral(LIMCORE_VERSION));
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::NoLessSafeRedirectPolicy);
    request.setTransferTimeout(30'000);
    QNetworkReply *reply = m_network.get(request);
    connect(reply, &QNetworkReply::finished, this, [this, reply, path, base, absolute, done] {
        reply->deleteLater();
        if (reply->error() == QNetworkReply::NoError) return done(reply->readAll(), {});
        if (!absolute && base + 1 < Bases.size()) return fetch(path, base + 1, done);
        done({}, reply->errorString());
    });
}

void Promo::refresh()
{
    if (m_busy) return;
    m_busy = true;
    fetch(QStringLiteral("promo.json"), 0, [this](const QByteArray &body, const QString &error) {
        if (!error.isEmpty() || QJsonDocument::fromJson(body).isNull()) {
            m_busy = false;
            AppLog::e(QStringLiteral("promo not updated: ") + (error.isEmpty() ? QStringLiteral("bad promo.json") : error), AppLog::Tag::Init);
            return;
        }
        QDir().mkpath(m_dir);
        const QList<Card> cards = parse(body, Platform);
        QStringList keep{QStringLiteral("promo.json")};
        QStringList missing;
        for (const Card &card : cards) {
            if (card.iconSource.isEmpty()) continue;
            const QString icon = iconPath(m_dir, card.iconSource);
            keep << QFileInfo(icon).fileName();
            // Fetched again on every refresh, so a picture changed in the repo shows without renaming it.
            if (!missing.contains(card.iconSource)) missing << card.iconSource;
        }
        // Pictures first, so the cards don't show up without them.
        auto pending = std::make_shared<int>(int(missing.size()));
        auto finish = [this, body, keep] {
            QSaveFile out(m_dir + QStringLiteral("/promo.json"));
            if (out.open(QIODevice::WriteOnly)) {
                out.write(body);
                out.commit();
            }
            for (const QFileInfo &f : QDir(m_dir).entryInfoList(QDir::Files))
                if (!keep.contains(f.fileName())) QFile::remove(f.filePath());
            m_busy = false;
            load();
            AppLog::i(QStringLiteral("promo: %1 cards").arg(m_cards.size()), AppLog::Tag::Init);
        };
        if (missing.isEmpty()) return finish();
        for (const QString &source : missing) {
            fetch(source, 0, [this, source, pending, finish](const QByteArray &bytes, const QString &error) {
                if (error.isEmpty() && !bytes.isEmpty()) {
                    const QString path = iconPath(m_dir, source);
                    QFile old(path);
                    // Avoid replacing cached originals if the server sends the same picture.
                    const bool same = old.open(QIODevice::ReadOnly) && old.readAll() == bytes;
                    old.close();
                    QSaveFile out(path);
                    if (!same && out.open(QIODevice::WriteOnly)) {
                        out.write(bytes);
                        out.commit();
                    }
                } else {
                    AppLog::e(QStringLiteral("promo icon %1: %2").arg(source, error), AppLog::Tag::Init);
                }
                if (--*pending == 0) finish();
            });
        }
    });
}

}  // namespace limcore
