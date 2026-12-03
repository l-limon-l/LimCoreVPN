#include "core/Updater.h"

#include "core/AppLog.h"
#include "core/CoreClient.h"
#include "system/WindowsSystem.h"

#include <QCryptographicHash>
#include <QDateTime>
#include <QDir>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkProxy>
#include <QNetworkReply>
#include <QProcess>
#include <QSaveFile>
#include <QStandardPaths>
#include <QFile>
#include <QFileInfo>

namespace limcore {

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

QString Updater::gateFor(const QVariantMap &release, const QString &current)
{
    for (const QVariant &v : release.value(QStringLiteral("blocked")).toList())
        if (v.toString().trimmed() == current) return QStringLiteral("blocked");
    const QString minimum = release.value(QStringLiteral("min_version")).toString().trimmed();
    if (!minimum.isEmpty() && newer(minimum, current)) return QStringLiteral("required");
    return {};
}

void Updater::restoreGate(const QString &gate)
{
    if (gate == m_gate || (gate != QLatin1String("required") && gate != QLatin1String("blocked"))) return;
    m_gate = gate;
    emit changed();
}

QVariantMap Updater::asset() const
{
#ifndef Q_OS_WIN
    if (const QString package = WindowsSystem::systemPackage(); !package.isEmpty())
        return m_release.value(QStringLiteral("packages")).toMap().value(package).toMap();
#endif
    return m_release;
}

bool Updater::installsByItself() const
{
#ifndef Q_OS_WIN
    if (!WindowsSystem::systemPackage().isEmpty()) return !WindowsSystem::gameMode() && m_refused != version();
#endif
    return true;
}

void Updater::setBeta(bool beta)
{
    if (m_beta == beta) return;
    m_beta = beta;
    AppLog::i(QStringLiteral("update channel: ") + (beta ? QStringLiteral("beta") : QStringLiteral("stable")), AppLog::Tag::Init);
    if (m_state == QLatin1String("downloading") || m_state == QLatin1String("checking")) return;
    m_release.clear();
    setState(QStringLiteral("idle"));
}

void Updater::setState(const QString &state, const QString &error)
{
    m_state = state;
    m_error = error;
    emit changed();
}

QNetworkRequest Updater::request(const QString &name, int base) const
{
    // A fresh query asks past any cache on the way, so a release
    // shows up as soon as it's pushed.
    // The stable channel's Bases, or the beta folder.
    QUrl url((m_beta ? BetaSite : Bases[base]) + name);
    if (name == QLatin1String("update.json")) url.setQuery(QStringLiteral("t=") + QString::number(QDateTime::currentSecsSinceEpoch()));
    QNetworkRequest request(url);
    request.setAttribute(QNetworkRequest::CacheLoadControlAttribute, QNetworkRequest::AlwaysNetwork);
    request.setHeader(QNetworkRequest::UserAgentHeader, QStringLiteral("LimCore/") + QStringLiteral(LIMCORE_VERSION));
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::NoLessSafeRedirectPolicy);
    request.setTransferTimeout(60'000);
    return request;
}

void Updater::watch(QNetworkReply *reply, const QString &name)
{
    connect(reply, &QNetworkReply::downloadProgress, this, [this, name](qint64 received, qint64) {
        const qint64 size = asset().value(QStringLiteral("size")).toLongLong();
        if (name != QLatin1String("update.json") && size > 0) {
            m_progress = qreal(received) / size;
            emit changed();
        }
    });
}

void Updater::fetch(const QString &name, int base, std::function<void(const QByteArray &, const QString &)> done)
{
    QNetworkReply *reply = m_network.get(request(name, base));
    watch(reply, name);
    connect(reply, &QNetworkReply::finished, this, [this, reply, name, base, done] {
        reply->deleteLater();
        if (reply->error() == QNetworkReply::NoError) return done(reply->readAll(), {});
        if (base + 1 < Bases.size()) return fetch(name, base + 1, done);
        // Blocked directly: through the servers, the way the VPN gets there.
        const QStringList configs = m_core && m_relayConfigs ? m_relayConfigs() : QStringList();
        if (!configs.isEmpty()) return fetchViaRelay(name, configs, 0, reply->errorString(), done);
        done({}, reply->errorString());
    });
}

void Updater::fetchViaRelay(const QString &name, const QStringList &configs, int server, const QString &firstError,
                            std::function<void(const QByteArray &, const QString &)> done)
{
    if (server >= configs.size()) return done({}, firstError);
    m_core->call(QStringLiteral("relay"), {{QStringLiteral("config"), configs[server]}}, 30'000,
                 [this, name, configs, server, firstError, done](const QJsonObject &relay, const QString &error) {
        if (!error.isEmpty()) {
            AppLog::e(QStringLiteral("update through server %1: ").arg(server + 1) + error, AppLog::Tag::Init);
            return fetchViaRelay(name, configs, server + 1, firstError, done);
        }
        const QString id = relay.value(QStringLiteral("id")).toString();
        auto *network = new QNetworkAccessManager(this);
        network->setProxy(QNetworkProxy(QNetworkProxy::HttpProxy, QStringLiteral("127.0.0.1"), quint16(relay.value(QStringLiteral("port")).toInt()),
                                        relay.value(QStringLiteral("user")).toString(), relay.value(QStringLiteral("password")).toString()));
        QNetworkReply *reply = network->get(request(name, 0));
        watch(reply, name);
        connect(reply, &QNetworkReply::finished, this, [this, reply, network, id, name, configs, server, firstError, done] {
            reply->deleteLater();
            network->deleteLater();
            m_core->call(QStringLiteral("relayStop"), {{QStringLiteral("relay"), id}}, 10'000, [](const QJsonObject &, const QString &) {});
            if (reply->error() == QNetworkReply::NoError) {
                AppLog::i(QStringLiteral("update: %1 came through server %2").arg(name).arg(server + 1), AppLog::Tag::Init);
                return done(reply->readAll(), {});
            }
            AppLog::e(QStringLiteral("update through server %1: ").arg(server + 1) + reply->errorString(), AppLog::Tag::Init);
            fetchViaRelay(name, configs, server + 1, firstError, done);
        });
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
        m_gate = gateFor(m_release, QStringLiteral(LIMCORE_VERSION));
        if (!m_gate.isEmpty()) AppLog::e(QStringLiteral("this version may not connect: ") + m_gate, AppLog::Tag::Init);
        setState(newer(version(), QStringLiteral(LIMCORE_VERSION)) ? QStringLiteral("available") : QStringLiteral("upToDate"));
    });
}

void Updater::install()
{
    if (m_state != QLatin1String("available") && m_state != QLatin1String("failed")) return;
    const QVariantMap asset = this->asset();
    const QString file = asset.value(QStringLiteral("file")).toString();
    if (file.isEmpty()) return setState(QStringLiteral("failed"), QStringLiteral("no file for this system in update.json"));
    m_progress = 0;
    setState(QStringLiteral("downloading"));
    fetch(file, 0, [this, file, asset](const QByteArray &bytes, const QString &error) {
        if (!error.isEmpty()) return setState(QStringLiteral("failed"), error);
        const QString actual = QString::fromLatin1(QCryptographicHash::hash(bytes, QCryptographicHash::Sha256).toHex());
        if (actual.compare(asset.value(QStringLiteral("sha256")).toString(), Qt::CaseInsensitive) != 0)
            return setState(QStringLiteral("failed"), QStringLiteral("checksum mismatch"));
#ifndef Q_OS_WIN
        if (!WindowsSystem::systemPackage().isEmpty()) {
            const QString path = QDir::tempPath() + QLatin1Char('/') + file.section(QLatin1Char('/'), -1);
            QSaveFile out(path);
            if (!out.open(QIODevice::WriteOnly) || out.write(bytes) != bytes.size() || !out.commit())
                return setState(QStringLiteral("failed"), QStringLiteral("can't save ") + path);
            return installPackage(path);
        }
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
        if (m_restartExternally) {
            emit quitRequested();
            return;
        }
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

#ifndef Q_OS_WIN
void Updater::installPackage(const QString &path)
{
    // The package manager replaces /usr/lib/limcore (its scripts update the service too), asking
    // for the password once; the new LimCore starts when this one has quit.
    const QString pkexec = QStandardPaths::findExecutable(QStringLiteral("pkexec"));
    if (pkexec.isEmpty()) return setState(QStringLiteral("failed"), QStringLiteral("no pkexec: install ") + path + QStringLiteral(" by hand"));
    const QStringList command = WindowsSystem::systemPackage() == QLatin1String("deb")
        ? QStringList{QStringLiteral("dpkg"), QStringLiteral("-i"), path}
        : QStringList{QStringLiteral("rpm"), QStringLiteral("-U"), QStringLiteral("--replacepkgs"), path};
    AppLog::i(QStringLiteral("update %1 downloaded, installing ").arg(version()) + path, AppLog::Tag::Init);
    auto *process = new QProcess(this);
    process->setProcessChannelMode(QProcess::MergedChannels);
    connect(process, &QProcess::finished, this, [this, process, path](int code, QProcess::ExitStatus status) {
        const QString output = QString::fromUtf8(process->readAll()).trimmed();
        process->deleteLater();
        QFile::remove(path);
        if (status != QProcess::NormalExit || code != 0) {
            AppLog::e(QStringLiteral("update: exit code %1, ").arg(code) + output, AppLog::Tag::Init);
            // 126: the password dialog was closed. Not asked again for this version by itself.
            if (code == 126) m_refused = version();
            return setState(QStringLiteral("failed"), code == 126 ? QStringLiteral("no password given") : output.section(QLatin1Char('\n'), -1));
        }
        AppLog::i(QStringLiteral("update %1 installed, restarting").arg(version()), AppLog::Tag::Init);
        if (m_restartExternally) {
            emit quitRequested();
            return;
        }
        if (!QProcess::startDetached(QStringLiteral("/bin/sh"), {QStringLiteral("-c"), QStringLiteral("sleep 2; exec /usr/bin/limcore")}, QDir::homePath()))
            return setState(QStringLiteral("failed"), QStringLiteral("can't restart"));
        emit quitRequested();
    });
    process->start(pkexec, command);
}
#endif

}  // namespace limcore
