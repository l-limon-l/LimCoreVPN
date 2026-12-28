#include "core/Scrubber.h"

#include <QRegularExpression>
#include <QSet>
#include <QStringList>
#include <functional>

namespace limcore {

namespace {

const QStringList KeepHosts{
    QStringLiteral("github.com"), QStringLiteral("githubusercontent.com"), QStringLiteral("gstatic.com"),
    QStringLiteral("google.com"), QStringLiteral("cloudflare.com"), QStringLiteral("workers.dev"),
};
const QStringList Packages{
    QStringLiteral("com.limcore"), QStringLiteral("com.android"), QStringLiteral("android"), QStringLiteral("androidx"),
    QStringLiteral("java"), QStringLiteral("javax"), QStringLiteral("kotlin"), QStringLiteral("kotlinx"), QStringLiteral("dalvik"),
    QStringLiteral("sun"), QStringLiteral("libcore"), QStringLiteral("go"), QStringLiteral("golang.org"),
};
const QSet<QString> Extensions{
    QStringLiteral("json"), QStringLiteral("dat"), QStringLiteral("kt"), QStringLiteral("java"), QStringLiteral("go"), QStringLiteral("cpp"),
    QStringLiteral("h"), QStringLiteral("hpp"), QStringLiteral("qml"), QStringLiteral("js"), QStringLiteral("ts"), QStringLiteral("txt"),
    QStringLiteral("log"), QStringLiteral("so"), QStringLiteral("apk"), QStringLiteral("exe"), QStringLiteral("dll"), QStringLiteral("xml"),
    QStringLiteral("conf"), QStringLiteral("yaml"), QStringLiteral("yml"), QStringLiteral("toml"), QStringLiteral("png"), QStringLiteral("ico"),
    QStringLiteral("svg"), QStringLiteral("db"), QStringLiteral("sh"), QStringLiteral("py"), QStringLiteral("zip"), QStringLiteral("gz"),
    QStringLiteral("tar"), QStringLiteral("mmdb"), QStringLiteral("srs"), QStringLiteral("ipk"), QStringLiteral("deb"), QStringLiteral("rpm"),
    QStringLiteral("ini"), QStringLiteral("cfg"), QStringLiteral("pem"), QStringLiteral("key"), QStringLiteral("crt"), QStringLiteral("service"),
    QStringLiteral("socket"), QStringLiteral("sock"), QStringLiteral("pid"), QStringLiteral("lock"), QStringLiteral("tmp"), QStringLiteral("bak"),
    QStringLiteral("md"), QStringLiteral("html"), QStringLiteral("css"), QStringLiteral("uc"), QStringLiteral("lua"), QStringLiteral("jar"),
    QStringLiteral("aar"), QStringLiteral("dmp"), QStringLiteral("ps1"), QStringLiteral("bat"), QStringLiteral("cmd"), QStringLiteral("mo"),
    QStringLiteral("qm"),
};

/** PCRE's \w and \d also take other scripts' letters and digits; JavaScript and Java don't. */
QRegularExpression rx(const char *pattern, bool ignoreCase = false)
{
    QString ascii = QString::fromLatin1(pattern);
    ascii.replace(QStringLiteral("\\w"), QStringLiteral("[A-Za-z0-9_]")).replace(QStringLiteral("\\d"), QStringLiteral("[0-9]"));
    // Inside a character class the replacement would nest brackets: undo it there.
    ascii.replace(QStringLiteral("[[A-Za-z0-9_]"), QStringLiteral("[A-Za-z0-9_")).replace(QStringLiteral("[^[A-Za-z0-9_]"), QStringLiteral("[^A-Za-z0-9_"));
    return QRegularExpression(ascii, ignoreCase ? QRegularExpression::CaseInsensitiveOption : QRegularExpression::NoPatternOption);
}

QString replaceAll(const QString &text, const QRegularExpression &re, const std::function<QString(const QRegularExpressionMatch &)> &with)
{
    QString out;
    qsizetype last = 0;
    auto it = re.globalMatch(text);
    while (it.hasNext()) {
        const auto m = it.next();
        out += QStringView(text).mid(last, m.capturedStart() - last);
        out += with(m);
        last = m.capturedEnd();
    }
    out += QStringView(text).mid(last);
    return out;
}

bool keepIpv4(int a, int b)
{
    return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)
        || (a == 198 && (b == 18 || b == 19)) || a == 255;
}

bool keepDomain(const QString &token)
{
    for (const QChar c : token)
        if (c >= QLatin1Char('A') && c <= QLatin1Char('Z')) return true;
    if (Extensions.contains(token.mid(token.lastIndexOf(QLatin1Char('.')) + 1))) return true;
    for (const QString &p : Packages)
        if (token == p || token.startsWith(p + QLatin1Char('.'))) return true;
    for (const QString &h : KeepHosts)
        if (token == h || token.endsWith(QLatin1Char('.') + h)) return true;
    return false;
}

}  // namespace

QString scrub(const QString &text)
{
    if (text.isEmpty()) return text;
    static const auto Credential = rx(R"((?i)\b(?:authorization|cookie|set-cookie|password|passwd|token|access_token|(?:private|secret|public|pre[_-]?shared|header[_-]?protection|api)[_-]?key|psk(?:[_-]?key)?|client_priv_key|server_pub_key|last_config)["']?[ \t]*[:=][^\r\n]*)");
    static const auto Url = rx(R"([A-Za-z][A-Za-z0-9+.-]{0,30}://[^\s"'<>]+)");
    static const auto Email = rx(R"([\w.+-]{1,64}@[\w-]+(?:\.[\w-]+){1,10})");
    static const auto Uuid = rx(R"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})");
    static const auto WinUser = rx(R"(([A-Za-z]:\\Users\\)[^\\/\r\n"']+)");
    static const auto UnixUser = rx(R"((/home/|/Users/)[^/\s"']+)");
    static const auto Hwid = rx(R"((hwid["']?\s*[:=]\s*["']?)[0-9A-Fa-f]{8,64})", true);
    static const auto Ipv6 = rx(R"((?<![\w:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![\w:]))");
    static const auto Ipv4 = rx(R"((?<![\w.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?!\w|\.\d))");
    static const auto Secret = rx(R"((?<![\w/+=-])[A-Za-z0-9+/_-]{32,}={0,2}(?![\w/+=-]))");
    static const auto Domain = rx(R"((?<![\w.-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.){1,126}[A-Za-z][A-Za-z0-9-]{1,62}(?![\w(-]|\.\w))");
    static const QRegularExpression Digit(QStringLiteral("[0-9]")), Letter(QStringLiteral("[A-Za-z]"));

    QString out = text;
    out.replace(Url, QStringLiteral("<url>"));
    out.replace(Credential, QStringLiteral("<redacted>"));
    out.replace(Email, QStringLiteral("<email>"));
    out.replace(Uuid, QStringLiteral("<uuid>"));
    out.replace(WinUser, QStringLiteral("\\1<user>"));
    out.replace(UnixUser, QStringLiteral("\\1<user>"));
    out.replace(Hwid, QStringLiteral("\\1<hwid>"));
    out = replaceAll(out, Ipv6, [](const QRegularExpressionMatch &m) {
        const QString v = m.captured();
        return v == QLatin1String("::1") || v == QLatin1String("::") || (!v.contains(QLatin1String("::")) && v.count(QLatin1Char(':')) < 5)
            ? v : QStringLiteral("<ip6>");
    });
    out = replaceAll(out, Ipv4, [](const QRegularExpressionMatch &m) {
        int o[4];
        for (int i = 0; i < 4; ++i) {
            o[i] = m.captured(i + 1).toInt();
            if (o[i] > 255) return m.captured();
        }
        return keepIpv4(o[0], o[1]) ? m.captured() : QStringLiteral("<ip>");
    });
    out = replaceAll(out, Secret, [](const QRegularExpressionMatch &m) {
        const QString v = m.captured();
        return v.contains(Digit) && v.contains(Letter) && !v.startsWith(QLatin1Char('/')) ? QStringLiteral("<secret>") : v;
    });
    out = replaceAll(out, Domain, [](const QRegularExpressionMatch &m) { return keepDomain(m.captured()) ? m.captured() : QStringLiteral("<host>"); });
    return out;
}

}  // namespace limcore
