#include "core/Updater.h"

#include "core/AppLog.h"
#include "system/WindowsSystem.h"

#include <QCryptographicHash>
#include <QDateTime>
#include <QDir>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkReply>
#include <QProcess>
#include <QSaveFile>
#include <QFile>
#include <QFileInfo>

namespace limcore {

namespace {

/** raw.githubusercontent.com is blocked by some providers; github.com/…/raw redirects to it. */
const QStringList Bases{
    QStringLiteral("https://raw.githubusercontent.com/") + Updater::Repository + QStringLiteral("/main/"),
    QStringLiteral("https://github.com/") + Updater::Repository + QStringLiteral("/raw/main/"),
};

}  // namespace

Updater::Updater(QObject *parent) : QObject(parent) {}

bool Updater::newer(const QString &candidate, const QString &current)
{
    const QStringList a = candidate.split(QLatin1Char('.')), b = current.split(QLatin1Char('.'));
    for (qsizetype i = 0; i < qMax(a.size(), b.size()); ++i) {
        const int x = i < a.size() ? a[i].toInt() : 0, y = i < b.size() ? b[i].toInt() : 0;
        if (x != y) return x > y;
    }
    return false;
}

void Updater::setState(const QString &state, const QString &error)
{
    m_state = state;
    m_error = error;
    emit changed();
}

void Updater::fetch(const QString &name, int base, std::function<void(const QByteArray &, const QString &)> done)
{
    // GitHub's raw files are cached for 5 minutes: a fresh query asks past the cache, so a release
    // shows up as soon as it's pushed.
    QUrl url(Bases[base] + name);
    if (name == QLatin1String("update.json")) url.setQuery(QStringLiteral("t=") + QString::number(QDateTime::currentSecsSinceEpoch()));
    QNetworkRequest request(url);
    request.setAttribute(QNetworkRequest::CacheLoadControlAttribute, QNetworkRequest::AlwaysNetwork);
    request.setHeader(QNetworkRequest::UserAgentHeader, QStringLiteral("LimCore/") + QStringLiteral(LIMCORE_VERSION));
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::NoLessSafeRedirectPolicy);
    request.setTransferTimeout(60'000);
    QNetworkReply *reply = m_network.get(request);
    connect(reply, &QNetworkReply::downloadProgress, this, [this, name](qint64 received, qint64) {
        const qint64 size = m_release.value(QStringLiteral("size")).toLongLong();
        if (name != QLatin1String("update.json") && size > 0) {
            m_progress = qreal(received) / size;
            emit changed();
        }
    });
    connect(reply, &QNetworkReply::finished, this, [this, reply, name, base, done] {
        reply->deleteLater();
        if (reply->error() == QNetworkReply::NoError) return done(reply->readAll(), {});
        if (base + 1 < Bases.size()) return fetch(name, base + 1, done);
        done({}, reply->errorString());
    });
}

void Updater::check()
{
    if (m_state == QLatin1String("checking") || m_state == QLatin1String("downloading")) return;
    setState(QStringLiteral("checking"));
    fetch(QStringLiteral("update.json"), 0, [this](const QByteArray &body, const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("update check: ") + error, AppLog::Tag::Init);
            return setState(QStringLiteral("failed"), error);
        }
        m_release = QJsonDocument::fromJson(body).object().toVariantMap();
        if (version().isEmpty()) return setState(QStringLiteral("failed"), QStringLiteral("bad update.json"));
        setState(newer(version(), QStringLiteral(LIMCORE_VERSION)) ? QStringLiteral("available") : QStringLiteral("upToDate"));
    });
}

void Updater::install()
{
    if (m_state != QLatin1String("available") && m_state != QLatin1String("failed")) return;
    const QString file = m_release.value(QStringLiteral("file")).toString();
    if (file.isEmpty()) return;
    m_progress = 0;
    setState(QStringLiteral("downloading"));
    fetch(file, 0, [this, file](const QByteArray &bytes, const QString &error) {
        if (!error.isEmpty()) return setState(QStringLiteral("failed"), error);
        const QString actual = QString::fromLatin1(QCryptographicHash::hash(bytes, QCryptographicHash::Sha256).toHex());
        if (actual.compare(m_release.value(QStringLiteral("sha256")).toString(), Qt::CaseInsensitive) != 0)
            return setState(QStringLiteral("failed"), QStringLiteral("checksum mismatch"));
#ifndef Q_OS_WIN
        // The AppImage replaces the installed one; this app quits and the new one starts.
        if (!WindowsSystem::isPackaged()) return setState(QStringLiteral("failed"), QStringLiteral("not installed"));
        const QString target = WindowsSystem::installedAppImage();
        QFile part(target + QStringLiteral(".part"));
        if (!part.open(QIODevice::WriteOnly | QIODevice::Truncate) || part.write(bytes) != bytes.size())
            return setState(QStringLiteral("failed"), QStringLiteral("can't save ") + part.fileName());
        part.close();
        part.setPermissions(QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner | QFile::ReadGroup | QFile::ExeGroup | QFile::ReadOther | QFile::ExeOther);
        QFile::remove(target + QStringLiteral(".old"));
        if (!QFile::rename(target, target + QStringLiteral(".old")) || !part.rename(target))
            return setState(QStringLiteral("failed"), QStringLiteral("can't replace ") + target);
        QFile::remove(target + QStringLiteral(".old"));
        QFile versionFile(QFileInfo(target).absolutePath() + QStringLiteral("/version"));
        if (versionFile.open(QIODevice::WriteOnly | QIODevice::Truncate)) versionFile.write(version().toUtf8());
        AppLog::i(QStringLiteral("update %1 installed, restarting").arg(this->version()), AppLog::Tag::Init);
        // Started once this one has quit (it holds the single-instance socket), without the
        // AppImage's variables of this run.
        QProcess restart;
        QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
        for (const char *name : {"APPIMAGE", "APPDIR", "ARGV0", "OWD", "LD_LIBRARY_PATH", "QT_PLUGIN_PATH", "QML_IMPORT_PATH", "QML2_IMPORT_PATH"})
            env.remove(QLatin1String(name));
        restart.setProcessEnvironment(env);
        restart.setProgram(QStringLiteral("/bin/sh"));
        restart.setArguments({QStringLiteral("-c"), QStringLiteral("sleep 2; exec \"$1\""), QStringLiteral("sh"), target});
        restart.setWorkingDirectory(QDir::homePath());
        if (!restart.startDetached()) return setState(QStringLiteral("failed"), QStringLiteral("can't restart"));
        emit quitRequested();
        return;
#endif
        const QString path = QDir::tempPath() + QLatin1Char('/') + file.section(QLatin1Char('/'), -1);
        QSaveFile out(path);
        if (!out.open(QIODevice::WriteOnly) || out.write(bytes) != bytes.size() || !out.commit())
            return setState(QStringLiteral("failed"), QStringLiteral("can't save ") + path);
        AppLog::i(QStringLiteral("update %1 downloaded, starting the installer").arg(version()), AppLog::Tag::Init);
        // The installer asks for administrator rights once, closes this app, updates the service and starts LimCore again.
        if (!QProcess::startDetached(path, {QStringLiteral("/SILENT"), QStringLiteral("/SUPPRESSMSGBOXES"), QStringLiteral("/NORESTART"),
                                            QStringLiteral("/CLOSEAPPLICATIONS")}))
            return setState(QStringLiteral("failed"), QStringLiteral("the installer didn't start"));
        emit quitRequested();
    });
}

}  // namespace limcore
