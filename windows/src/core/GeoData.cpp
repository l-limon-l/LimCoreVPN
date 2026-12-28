#include "core/GeoData.h"

#include <QDateTime>
#include <QFile>
#include <QFileInfo>
#include <QHash>
#include <QMutex>

namespace limcore::GeoData {

namespace {

/** A protobuf reader over [data]: just what the two lists need, every read bounds-checked. */
struct Reader {
    const char *p;
    const char *end;

    bool atEnd() const { return p >= end; }

    bool varint(quint64 &value)
    {
        value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (p >= end) return false;
            const auto byte = quint8(*p++);
            value |= quint64(byte & 0x7f) << shift;
            if (!(byte & 0x80)) return true;
        }
        return false;
    }

    /** A length-delimited field's bytes. */
    bool bytes(const char *&start, qsizetype &size)
    {
        quint64 length = 0;
        if (!varint(length) || length > quint64(end - p)) return false;
        start = p;
        size = qsizetype(length);
        p += size;
        return true;
    }

    /** Skips a field of [wireType]. */
    bool skip(int wireType)
    {
        quint64 ignored = 0;
        const char *start = nullptr;
        qsizetype size = 0;
        switch (wireType) {
        case 0: return varint(ignored);
        case 1:
            if (end - p < 8) return false;
            p += 8;
            return true;
        case 2: return bytes(start, size);
        case 5:
            if (end - p < 4) return false;
            p += 4;
            return true;
        default: return false;  // groups (3, 4) aren't used by these files
        }
    }
};

}  // namespace

std::optional<QStringList> codes(const QByteArray &data, QString *error)
{
    auto fail = [&](const QString &why) -> std::optional<QStringList> {
        if (error) *error = why;
        return std::nullopt;
    };
    if (data.isEmpty()) return fail(QStringLiteral("empty file"));
    QStringList result;
    Reader list{data.constData(), data.constData() + data.size()};
    while (!list.atEnd()) {
        quint64 key = 0;
        if (!list.varint(key)) return fail(QStringLiteral("cannot parse invalid wire-format data"));
        const int field = int(key >> 3), wire = int(key & 7);
        if (field != 1 || wire != 2) {
            if (!list.skip(wire)) return fail(QStringLiteral("cannot parse invalid wire-format data"));
            continue;
        }
        const char *start = nullptr;
        qsizetype size = 0;
        if (!list.bytes(start, size)) return fail(QStringLiteral("cannot parse invalid wire-format data"));
        Reader entry{start, start + size};
        QString code;
        while (!entry.atEnd()) {
            quint64 entryKey = 0;
            if (!entry.varint(entryKey)) return fail(QStringLiteral("cannot parse invalid wire-format data"));
            const int entryField = int(entryKey >> 3), entryWire = int(entryKey & 7);
            if (entryField == 1 && entryWire == 2) {
                const char *text = nullptr;
                qsizetype length = 0;
                if (!entry.bytes(text, length)) return fail(QStringLiteral("cannot parse invalid wire-format data"));
                code = QString::fromUtf8(text, length);
            } else if (!entry.skip(entryWire)) {
                return fail(QStringLiteral("cannot parse invalid wire-format data"));
            }
        }
        if (code.isEmpty()) return fail(QStringLiteral("an entry without a code"));
        result << code;
    }
    if (result.isEmpty()) return fail(QStringLiteral("no entries"));
    return result;
}

std::optional<QStringList> readFile(const QString &path, QString *error)
{
    QFile f(path);
    if (!f.open(QIODevice::ReadOnly)) {
        if (error) *error = f.errorString();
        return std::nullopt;
    }
    // Scan large lists in place. The returned codes own their text and outlive the mapping.
    const qint64 size = f.size();
    if (size > 0) {
        if (const auto *data = f.map(0, size))
            return codes(QByteArray::fromRawData(reinterpret_cast<const char *>(data), size), error);
    }
    return codes(f.readAll(), error);
}

std::optional<QSet<QString>> tagSet(const QString &path)
{
    struct Cached {
        qint64 size = -1;
        QDateTime modified;
        QSet<QString> tags;
    };
    static QMutex mutex;
    static QHash<QString, Cached> cache;
    const QFileInfo info(path);
    if (!info.exists()) return std::nullopt;
    QMutexLocker lock(&mutex);
    Cached &c = cache[path];
    if (c.size == info.size() && c.modified == info.lastModified()) return c.tags;
    const auto list = readFile(path);
    if (!list) {
        cache.remove(path);
        return std::nullopt;
    }
    c.size = info.size();
    c.modified = info.lastModified();
    c.tags.clear();
    for (const QString &code : *list) c.tags.insert(code.toLower());
    return c.tags;
}

QByteArray make(const QStringList &list)
{
    auto varint = [](QByteArray &out, quint64 v) {
        do {
            quint8 byte = v & 0x7f;
            v >>= 7;
            if (v) byte |= 0x80;
            out.append(char(byte));
        } while (v);
    };
    QByteArray out;
    for (const QString &code : list) {
        const QByteArray text = code.toUtf8();
        QByteArray entry;
        entry.append(char(0x0a));  // field 1, length-delimited: the code
        varint(entry, quint64(text.size()));
        entry.append(text);
        entry.append(char(0x12));  // field 2: one empty rule message
        entry.append(char(0x00));
        out.append(char(0x0a));
        varint(out, quint64(entry.size()));
        out.append(entry);
    }
    return out;
}

}  // namespace limcore::GeoData
