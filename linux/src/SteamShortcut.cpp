#include "SteamShortcut.h"

#include "core/AppLog.h"
#include "system/WindowsSystem.h"

#include <QDir>
#include <QDirIterator>
#include <QFile>
#include <QFileInfo>
#include <QProcess>
#include <QSaveFile>
#include <QStandardPaths>
#include <QThread>

#include <memory>
#include <vector>

namespace limcore::SteamShortcut {

namespace {

const QString AppName = QStringLiteral("LimCore");

/** One node of a binary KeyValues file. */
struct Node {
    enum Type : quint8 { Map = 0x00, String = 0x01, Int32 = 0x02, Float32 = 0x03, Pointer = 0x04, Color = 0x06, UInt64 = 0x07, Int64 = 0x0A };
    Type type = Map;
    QByteArray key;
    QByteArray text;
    QByteArray raw;  // numbers, kept as they were
    std::vector<Node> children;

    Node *child(const QByteArray &name)
    {
        for (auto &c : children)
            if (c.key.compare(name, Qt::CaseInsensitive) == 0) return &c;
        return nullptr;
    }
    const Node *child(const QByteArray &name) const { return const_cast<Node *>(this)->child(name); }

    static Node string(const char *key, const QString &value) { return {String, key, value.toUtf8(), {}, {}}; }
    static Node int32(const char *key, qint32 value)
    {
        QByteArray b(4, '\0');
        for (int i = 0; i < 4; ++i) b[i] = char((quint32(value) >> (8 * i)) & 0xff);
        return {Int32, key, {}, b, {}};
    }
    qint32 toInt() const
    {
        quint32 v = 0;
        for (int i = 0; i < 4 && i < raw.size(); ++i) v |= quint32(quint8(raw[i])) << (8 * i);
        return qint32(v);
    }
};

class Reader {
public:
    explicit Reader(const QByteArray &data) : m_data(data) {}

    bool readMap(Node &map)
    {
        while (m_pos < m_data.size()) {
            const quint8 type = quint8(m_data[m_pos++]);
            if (type == 0x08) return true;
            Node node;
            node.type = Node::Type(type);
            if (!cstring(node.key)) return false;
            switch (type) {
            case Node::Map:
                if (!readMap(node)) return false;
                break;
            case Node::String:
                if (!cstring(node.text)) return false;
                break;
            case Node::Int32:
            case Node::Float32:
            case Node::Pointer:
            case Node::Color:
                if (!bytes(node.raw, 4)) return false;
                break;
            case Node::UInt64:
            case Node::Int64:
                if (!bytes(node.raw, 8)) return false;
                break;
            default:
                return false;  // something this doesn't know: the file is left alone
            }
            map.children.push_back(std::move(node));
        }
        return false;
    }

private:
    bool cstring(QByteArray &out)
    {
        const qsizetype end = m_data.indexOf('\0', m_pos);
        if (end < 0) return false;
        out = m_data.mid(m_pos, end - m_pos);
        m_pos = end + 1;
        return true;
    }
    bool bytes(QByteArray &out, int n)
    {
        if (m_pos + n > m_data.size()) return false;
        out = m_data.mid(m_pos, n);
        m_pos += n;
        return true;
    }
    const QByteArray &m_data;
    qsizetype m_pos = 0;
};

void write(const Node &map, QByteArray &out)
{
    for (const Node &n : map.children) {
        out += char(n.type);
        out += n.key;
        out += '\0';
        if (n.type == Node::Map) write(n, out);
        else if (n.type == Node::String) out += n.text + '\0';
        else out += n.raw;
    }
    out += char(0x08);
}

quint32 crc32(const QByteArray &data)
{
    static const auto table = [] {
        std::vector<quint32> t(256);
        for (quint32 i = 0; i < 256; ++i) {
            quint32 c = i;
            for (int k = 0; k < 8; ++k) c = c & 1 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
            t[i] = c;
        }
        return t;
    }();
    quint32 crc = 0xFFFFFFFFu;
    for (char ch : data) crc = table[(crc ^ quint8(ch)) & 0xff] ^ (crc >> 8);
    return crc ^ 0xFFFFFFFFu;
}

QString quoted(const QString &path) { return QLatin1Char('"') + path + QLatin1Char('"'); }

QStringList steamRoots()
{
    QStringList roots;
    const QString home = QDir::homePath();
    for (const QString &dir : {home + QStringLiteral("/.local/share/Steam"), home + QStringLiteral("/.steam/steam"), home + QStringLiteral("/.steam/root")}) {
        const QString real = QFileInfo(dir).canonicalFilePath();
        if (!real.isEmpty() && QFileInfo::exists(real + QStringLiteral("/userdata")) && !roots.contains(real)) roots << real;
    }
    return roots;
}

/** userdata/<id>/config of every Steam user (not the anonymous 0). */
QStringList userConfigs()
{
    QStringList configs;
    for (const QString &root : steamRoots()) {
        const QDir userdata(root + QStringLiteral("/userdata"));
        for (const QString &id : userdata.entryList(QDir::Dirs | QDir::NoDotAndDotDot)) {
            bool numeric = false;
            if (id.toULongLong(&numeric) == 0 || !numeric) continue;
            configs << userdata.filePath(id) + QStringLiteral("/config");
        }
    }
    return configs;
}

bool load(const QString &path, Node &root)
{
    QFile f(path);
    if (!f.exists()) {
        root = Node{};
        root.children.push_back(Node{Node::Map, "shortcuts", {}, {}, {}});
        return true;
    }
    if (!f.open(QIODevice::ReadOnly)) return false;
    const QByteArray data = f.readAll();
    root = Node{};
    Reader reader(data);
    // The file is the root map's contents and its 0x08.
    if (!reader.readMap(root)) return false;
    if (!root.child("shortcuts")) root.children.push_back(Node{Node::Map, "shortcuts", {}, {}, {}});
    return true;
}

bool save(const QString &path, const Node &root)
{
    QByteArray out;
    write(root, out);
    QDir().mkpath(QFileInfo(path).absolutePath());
    QSaveFile f(path);
    if (!f.open(QIODevice::WriteOnly)) return false;
    f.write(out);
    return f.commit();
}

bool isOurs(const Node &entry, const QString &exe)
{
    const Node *e = entry.child("Exe");
    return e && QString::fromUtf8(e->text).remove(QLatin1Char('"')) == exe;
}

QList<qint64> steamProcesses()
{
    QList<qint64> pids;
    for (const QString &pid : QDir(QStringLiteral("/proc")).entryList(QDir::Dirs)) {
        bool numeric = false;
        const qint64 n = pid.toLongLong(&numeric);
        if (!numeric) continue;
        QFile comm(QStringLiteral("/proc/%1/comm").arg(pid));
        if (comm.open(QIODevice::ReadOnly) && comm.readAll().trimmed() == "steam") pids << n;
    }
    return pids;
}

/** Closes a running Steam and waits for it; true if it was running. */
bool closeSteam()
{
    if (steamProcesses().isEmpty()) return false;
    AppLog::i(QStringLiteral("steam: closing it to add the shortcut"), AppLog::Tag::Init);
    QProcess::execute(QStringLiteral("steam"), {QStringLiteral("-shutdown")});
    for (int i = 0; i < 120 && !steamProcesses().isEmpty(); ++i) QThread::msleep(250);
    // It writes its files on the way out.
    QThread::msleep(1000);
    return true;
}

void startSteam()
{
    QProcess::startDetached(QStringLiteral("steam"), {QStringLiteral("-silent")});
}

void copyArtwork(const QString &config, quint32 id)
{
    const QString grid = config + QStringLiteral("/grid/");
    QDir().mkpath(grid);
    const QString n = QString::number(id);
    const QList<QPair<const char *, QString>> files{
        {"capsule", n + QStringLiteral("p.png")},
        {"wide", n + QStringLiteral(".png")},
        {"hero", n + QStringLiteral("_hero.png")},
        {"logo", n + QStringLiteral("_logo.png")},
    };
    for (const auto &[name, file] : files) {
        QFile::remove(grid + file);
        QFile::copy(QStringLiteral(":/linux/steam/%1.png").arg(QLatin1String(name)), grid + file);
        QFile::setPermissions(grid + file, QFile::ReadOwner | QFile::WriteOwner | QFile::ReadGroup | QFile::ReadOther);
    }
}

QString iconPath()
{
    const QString icon = qEnvironmentVariable("XDG_DATA_HOME", QDir::homePath() + QStringLiteral("/.local/share")) + QStringLiteral("/LimCore/steam-icon.png");
    QDir().mkpath(QFileInfo(icon).absolutePath());
    QFile::remove(icon);
    QFile::copy(QStringLiteral(":/linux/steam/icon.png"), icon);
    QFile::setPermissions(icon, QFile::ReadOwner | QFile::WriteOwner | QFile::ReadGroup | QFile::ReadOther);
    return icon;
}

}  // namespace

quint32 shortcutId(const QString &exe) { return crc32((quoted(exe) + AppName).toUtf8()) | 0x80000000u; }

bool available() { return !userConfigs().isEmpty(); }

bool added(const QString &exe)
{
    const QStringList configs = userConfigs();
    if (configs.isEmpty()) return false;
    for (const QString &config : configs) {
        Node root;
        if (!load(config + QStringLiteral("/shortcuts.vdf"), root)) return false;
        bool found = false;
        for (const Node &entry : root.child("shortcuts")->children) found = found || isOurs(entry, exe);
        if (!found) return false;
    }
    return true;
}

QString add(const QString &exe)
{
    const QStringList configs = userConfigs();
    if (configs.isEmpty()) return QStringLiteral("Steam not found");
    const bool game = WindowsSystem::gameMode();
    const bool restart = !game && closeSteam();
    const quint32 id = shortcutId(exe);
    const QString icon = iconPath();
    QString error;
    for (const QString &config : configs) {
        const QString path = config + QStringLiteral("/shortcuts.vdf");
        Node root;
        if (!load(path, root)) {
            error = QStringLiteral("can't read ") + path;
            continue;
        }
        Node *shortcuts = root.child("shortcuts");
        Node *entry = nullptr;
        for (auto &e : shortcuts->children)
            if (isOurs(e, exe)) entry = &e;
        if (!entry) {
            int next = 0;
            for (const auto &e : shortcuts->children) next = qMax(next, e.key.toInt() + 1);
            shortcuts->children.push_back(Node{Node::Map, QByteArray::number(next), {}, {}, {}});
            entry = &shortcuts->children.back();
        }
        Node tags{Node::Map, "tags", {}, {}, {}};
        if (const Node *old = entry->child("tags")) tags = *old;
        const qint32 lastPlayed = entry->child("LastPlayTime") ? entry->child("LastPlayTime")->toInt() : 0;
        entry->children = {
            Node::int32("appid", qint32(id)),
            Node::string("AppName", AppName),
            Node::string("Exe", quoted(exe)),
            Node::string("StartDir", quoted(QFileInfo(exe).absolutePath())),
            Node::string("icon", icon),
            Node::string("ShortcutPath", QString()),
            Node::string("LaunchOptions", QString()),
            Node::int32("IsHidden", 0),
            Node::int32("AllowDesktopConfig", 1),
            Node::int32("AllowOverlay", 1),
            Node::int32("OpenVR", 0),
            Node::int32("Devkit", 0),
            Node::string("DevkitGameID", QString()),
            Node::int32("DevkitOverrideAppID", 0),
            Node::int32("LastPlayTime", lastPlayed),
            Node::string("FlatpakAppID", QString()),
            tags,
        };
        if (!save(path, root)) {
            error = QStringLiteral("can't write ") + path;
            continue;
        }
        copyArtwork(config, id);
        AppLog::i(QStringLiteral("steam: shortcut %1 in %2").arg(id).arg(config), AppLog::Tag::Init);
    }
    if (restart) startSteam();
    return error;
}

void remove(const QString &exe)
{
    const QStringList configs = userConfigs();
    if (configs.isEmpty()) return;
    bool any = false;
    for (const QString &config : configs) {
        Node root;
        if (load(config + QStringLiteral("/shortcuts.vdf"), root))
            for (const auto &e : root.child("shortcuts")->children) any = any || isOurs(e, exe);
    }
    if (!any) return;
    const bool restart = !WindowsSystem::gameMode() && closeSteam();
    const QString n = QString::number(shortcutId(exe));
    for (const QString &config : configs) {
        const QString path = config + QStringLiteral("/shortcuts.vdf");
        Node root;
        if (!load(path, root)) continue;
        Node *shortcuts = root.child("shortcuts");
        std::vector<Node> kept;
        for (auto &e : shortcuts->children)
            if (!isOurs(e, exe)) kept.push_back(std::move(e));
        // Steam numbers them 0, 1, 2…
        for (size_t i = 0; i < kept.size(); ++i) kept[i].key = QByteArray::number(qulonglong(i));
        shortcuts->children = std::move(kept);
        save(path, root);
        for (const QString &file : {n + QStringLiteral("p.png"), n + QStringLiteral(".png"), n + QStringLiteral("_hero.png"), n + QStringLiteral("_logo.png")})
            QFile::remove(config + QStringLiteral("/grid/") + file);
    }
    if (restart) startSteam();
}

}  // namespace limcore::SteamShortcut
