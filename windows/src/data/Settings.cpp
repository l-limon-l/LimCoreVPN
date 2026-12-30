#include "data/Settings.h"
#include "data/SubscriptionChoices.h"

#include <QFile>
#include <QRegularExpression>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QRandomGenerator>
#include <QSaveFile>

namespace limcore {

DeviceIdentity DeviceIdentity::overriddenBy(const DeviceIdentity &c) const
{
    auto pick = [](const QString &custom, const QString &real) {
        const auto value = normalizeValue(custom);
        return value.isEmpty() ? real : value;
    };
    return {pick(c.hwid, hwid), pick(c.os, os), pick(c.osVersion, osVersion), pick(c.model, model)};
}

QString DeviceIdentity::randomHwid()
{
    QString s;
    for (int i = 0; i < 8; ++i) s += QStringLiteral("%1").arg(QRandomGenerator::system()->bounded(256), 2, 16, QLatin1Char('0'));
    return s;
}

// Match DeviceIdentity.kt. These clipboard hints do not belong in HTTP headers.
// Do not silently substitute lookalike letters or convert line breaks to spaces.
static bool deviceWrapHint(QChar c)
{
    return c.unicode() == 0x200b || c.unicode() == 0xfeff || c.unicode() == 0x2060;
}

QString DeviceIdentity::normalizeValue(const QString &value)
{
    QString result;
    result.reserve(value.size());
    for (const auto c : value) {
        if (deviceWrapHint(c)) continue;
        result += c.category() == QChar::Separator_Space ? QLatin1Char(' ') : c;
    }
    return result.trimmed();
}

int DeviceIdentity::invalidPosition(const QString &value)
{
    for (qsizetype i = 0; i < value.size(); ++i) {
        const auto c = value.at(i);
        if ((c.unicode() < 0x20 || c.unicode() > 0x7e) && c.category() != QChar::Separator_Space && !deviceWrapHint(c))
            return int(i + 1);
    }
    return 0;
}

const QStringList Settings::LogLevels{QStringLiteral("none"), QStringLiteral("error"), QStringLiteral("warning"), QStringLiteral("info"), QStringLiteral("debug")};

namespace {

/** Every key with its default; the same names and values as AppSettings/DesktopSettings. */
QVariantMap defaults()
{
    return {
        // Interface
        {QStringLiteral("language"), QStringLiteral("AUTO")},
        {QStringLiteral("theme"), QStringLiteral("SYSTEM")},
        // Palettes of both themes as the Android app's JSON (Palette.js); empty = neutral.
        {QStringLiteral("theme_colors"), QString()},
        {QStringLiteral("desktop_ui_scale"), 100},
        {QStringLiteral("desktop_render_api"), QStringLiteral("DEFAULT")},
        {QStringLiteral("desktop_qpa"), QStringLiteral("DEFAULT")},
        {QStringLiteral("desktop_rail_expanded"), false},
        {QStringLiteral("desktop_onboarded"), false},
        {QStringLiteral("desktop_close_to_tray"), true},
        // The system's title bar and frame instead of LimCore's own.
        {QStringLiteral("desktop_system_frame"), false},
        {QStringLiteral("desktop_reduce_motion"), false},
        {QStringLiteral("desktop_start_minimized"), true},
        // Meme settings, shared with Android.
        {QStringLiteral("meme_ping_face"), false},
        {QStringLiteral("meme_tile_face"), false},
        {QStringLiteral("meme_connected_face"), false},
        // The emoji's colours: ORIGINAL, THEME or CUSTOM ("#AARRGGBB" per part; empty = the original ones).
        {QStringLiteral("meme_face_color"), QStringLiteral("ORIGINAL")},
        {QStringLiteral("meme_colors"), QString()},
        // Connection
        {QStringLiteral("desktop_tunnel_mode"), QStringLiteral("TUN")},
        {QStringLiteral("desktop_bypass_local"), true},
        {QStringLiteral("desktop_proxy_exceptions"), QString()},
        {QStringLiteral("desktop_tun_dns"), true},
        // Who makes the TUN: Xray itself (XRAY), or SINGBOX / TUN2PROXY in front of Xray; sing-box's stack.
        {QStringLiteral("desktop_tun_provider"), QStringLiteral("XRAY")},
        {QStringLiteral("desktop_tun_stack"), QStringLiteral("SYSTEM")},
        {QStringLiteral("local_dns"), false},
        {QStringLiteral("local_dns_port"), 10853},
        {QStringLiteral("dns_through_vpn"), false},
        // 2.6.9 shipped DNS through VPN on and saved it with every setting: turned off once.
        {QStringLiteral("dns_through_vpn_off_v1"), false},
        {QStringLiteral("dns_from_json"), false},
        {QStringLiteral("sniffing"), true},
        {QStringLiteral("connection_presets"), QStringLiteral("[]")},
        {QStringLiteral("preset_ssids"), QStringLiteral("[]")},
        {QStringLiteral("preset_wifi"), QString()},
        {QStringLiteral("preset_mobile"), QString()},
        {QStringLiteral("preset_other"), QString()},
        {QStringLiteral("kill_switch"), false},
        {QStringLiteral("kill_switch_lan"), false},
        {QStringLiteral("kill_switch_active"), false},
        {QStringLiteral("auto_switch"), false},
        {QStringLiteral("torrent_bypass"), true},
        {QStringLiteral("resolve_server"), false},
        {QStringLiteral("resolve_dns_domain"), QStringLiteral("https://cloudflare-dns.com/dns-query")},
        {QStringLiteral("resolve_dns_ip"), QStringLiteral("1.1.1.1")},
        {QStringLiteral("core_log_level"), QStringLiteral("debug")},
        // Telemetry (core/Telemetry): the daily usage ping and error reports.
        {QStringLiteral("telemetry_errors"), QStringLiteral("ASK")},
        {QStringLiteral("telemetry_id"), QString()},
        {QStringLiteral("telemetry_last_ping"), QString()},
        {QStringLiteral("telemetry_error_counts"), QString()},
        {QStringLiteral("per_app_mode"), QStringLiteral("OFF")},
        {QStringLiteral("per_app_last_mode"), QStringLiteral("BYPASS")},
        {QStringLiteral("per_app_block"), QStringList()},
        {QStringLiteral("per_app_servers"), QStringLiteral("{}")},
        {QStringLiteral("per_app_packages"), QStringList()},
        // Server groups folded on the servers screen (ServerListModel), kept across runs.
        {QStringLiteral("collapsed_groups"), QStringList()},
        // Windows, per-app modes in TUN: Mullvad's split tunnel driver moves programs out of the tunnel
        // (in "direct" the selected ones, in "proxy only" the others). On by default since 2.7.12: through
        // the core, games' UDP lost its ports and GTA Online dropped the player from sessions. If the
        // driver can't be used (Happ, Mullvad VPN), Xray's process rules keep the connection working.
        {QStringLiteral("per_app_driver"), true},
        {QStringLiteral("fragment_enabled"), false},
        {QStringLiteral("fragment_packets"), QStringLiteral("tlshello")},
        {QStringLiteral("fragment_length"), QStringLiteral("50-100")},
        {QStringLiteral("fragment_interval"), QStringLiteral("10-20")},
        {QStringLiteral("fragment_max_split"), QStringLiteral("100-200")},
        {QStringLiteral("fragment_noises"), false},
        {QStringLiteral("noise_type"), QStringLiteral("rand")},
        {QStringLiteral("noise_packet"), QStringLiteral("10-20")},
        {QStringLiteral("noise_delay"), QStringLiteral("10-16")},
        {QStringLiteral("noise_range"), QStringLiteral("0-255")},
        {QStringLiteral("mux"), false},
        {QStringLiteral("mux_concurrency"), 8},
        {QStringLiteral("mux_xudp"), 16},
        {QStringLiteral("mux_quic"), QStringLiteral("reject")},
        {QStringLiteral("ip_mode"), QStringLiteral("IPV4")},
        {QStringLiteral("vpn_mtu"), 0},
        {QStringLiteral("vpn_dns"), QStringLiteral("1.1.1.1")},
        {QStringLiteral("excluded_routes"), QString()},
        {QStringLiteral("routing"), QString()},
        {QStringLiteral("geo_user_agent"), QStringLiteral("chrome-win")},
        // Local inbounds
        {QStringLiteral("local_proxy"), false},
        {QStringLiteral("local_socks_port"), 10808},
        {QStringLiteral("socks_auth"), QStringLiteral("DISABLED")},
        {QStringLiteral("local_proxy_user"), QString()},
        {QStringLiteral("local_proxy_password"), QString()},
        {QStringLiteral("local_http"), false},
        {QStringLiteral("local_http_port"), 10809},
        {QStringLiteral("http_auth"), QStringLiteral("DISABLED")},
        {QStringLiteral("http_user"), QString()},
        {QStringLiteral("http_password"), QString()},
        {QStringLiteral("auto_proxy_user"), QString()},
        {QStringLiteral("auto_proxy_password"), QString()},
        {QStringLiteral("auto_http_user"), QString()},
        {QStringLiteral("auto_http_password"), QString()},
        {QStringLiteral("allow_lan"), false},
        // Ping
        // Legacy ping_type mixed provider and manual choices. Start at GET.
        {QStringLiteral("ping_type_user"), QStringLiteral("PROXY_GET")},
        {QStringLiteral("ping_mode"), QStringLiteral("SINGLE")},
        // Before ping_result_user: one value shared by the user and providers; read once below.
        {QStringLiteral("ping_result"), QStringLiteral("TIME")},
        // PROVIDER: each subscription's ping-result header, else time; TIME/ICON: the user's own.
        {QStringLiteral("ping_result_user"), QStringLiteral("PROVIDER")},
        // PROVIDER: each subscription's ping-color header, else LATENCY; LATENCY/AVAILABILITY: the user's own.
        {QStringLiteral("ping_color_user"), QStringLiteral("PROVIDER")},
        {QStringLiteral("ping_result_user_v1"), false},
        {QStringLiteral("ping_url"), Settings::DefaultPingUrl},
        {QStringLiteral("ping_timeout"), 7},
        // Servers measured at once (Pinger, 1..32).
        {QStringLiteral("ping_concurrency"), 10},
        // Main window: traffic, memory and the current IP under the speeds (B11).
        {QStringLiteral("main_stats"), false},
        // The user's sing-box configuration for the TUN provider (C4); empty: LimCore's own.
        {QStringLiteral("desktop_tun_custom"), QString()},
        {QStringLiteral("ping_fast_v1"), false},
        {QStringLiteral("ping_url_v1"), false},
        {QStringLiteral("ping_on_open"), false},
        // Subscriptions
        {QStringLiteral("sub_auto_update"), true},
        // App updates: STABLE (updates/<platform>) or BETA (updates/<platform>-beta, new versions first).
        {QStringLiteral("update_channel"), QStringLiteral("STABLE")},
        // C10: "<gate>@<version>": the version gate the last check found, for that version only.
        {QStringLiteral("update_gate"), QString()},
        {QStringLiteral("sub_interval_hours"), 0},
        {QStringLiteral("sub_update_on_start"), true},
        {QStringLiteral("sub_update_notifications"), false},
        {QStringLiteral("sub_send_hwid"), true},
        {QStringLiteral("sub_timeout"), Subscription::DefaultRequestTimeout},
        {QStringLiteral("sub_sort"), QStringLiteral("NONE")},
        {QStringLiteral("reject_duplicates"), true},
        {QStringLiteral("subscriptions_collapse"), true},
        {QStringLiteral("connect_on_open"), false},
        {QStringLiteral("connect_to"), QStringLiteral("LAST_USED")},
        // Device data sent with subscription requests instead of the real ones; empty = real.
        {QStringLiteral("device_hwid"), QString()},
        // «Расширенные настройки»: device data (app-wide and per subscription), hidden until the Xray
        // version in About is clicked 7 times; not mentioned in release notes.
        {QStringLiteral("advanced_settings"), false},
        {QStringLiteral("advanced_settings_v1"), false},
        {QStringLiteral("device_os"), QString()},
        {QStringLiteral("device_os_version"), QString()},
        {QStringLiteral("device_model"), QString()},
        // App
        {QStringLiteral("autostart"), false},
        {QStringLiteral("was_connected"), false},
        // Warn when subscription servers' time shows the system clock is wrong.
        {QStringLiteral("clock_warning"), true},
        // An update closed the app while connected: connect again when it's back.
        {QStringLiteral("resume_after_update"), false},
    };
}

QVariant fromJson(const QJsonValue &v, const QVariant &fallback)
{
    if (v.isUndefined() || v.isNull()) return fallback;
    if (fallback.typeId() == QMetaType::QStringList) {
        QStringList list;
        for (const auto &e : v.toArray()) list << e.toString();
        return list;
    }
    if (fallback.typeId() == QMetaType::Bool) return v.isBool() ? QVariant(v.toBool()) : fallback;
    if (fallback.typeId() == QMetaType::Int) return v.isDouble() ? QVariant(v.toInt()) : fallback;
    return v.isString() ? QVariant(v.toString()) : fallback;
}

}  // namespace

Settings::Settings(const QString &file, QObject *parent)
    : QQmlPropertyMap(this, parent), m_file(file), m_defaults(defaults())
{
    QJsonObject stored;
    QFile f(file);
    if (f.open(QIODevice::ReadOnly)) stored = QJsonDocument::fromJson(f.readAll()).object();
    for (auto it = m_defaults.cbegin(); it != m_defaults.cend(); ++it) insert(it.key(), fromJson(stored.value(it.key()), it.value()));
    // Older editors persisted partially typed URLs, even a lone "http".
    if (!validText(QStringLiteral("ping_url"), text(QStringLiteral("ping_url"))))
        insert(QStringLiteral("ping_url"), DefaultPingUrl);
    // Users who had already replaced device data keep seeing it behind the advanced switch.
    if (!value(QStringLiteral("advanced_settings_v1")).toBool()) {
        for (const char *key : {"device_hwid", "device_os", "device_os_version", "device_model"})
            if (!value(QLatin1String(key)).toString().trimmed().isEmpty()) insert(QStringLiteral("advanced_settings"), true);
        insert(QStringLiteral("advanced_settings_v1"), true);
        if (!stored.isEmpty()) save();
    }
    // A saved "Icon" stays the user's choice; "Time" was everyone's default, so they follow providers.
    if (!value(QStringLiteral("ping_result_user_v1")).toBool()) {
        if (value(QStringLiteral("ping_result")).toString() == QLatin1String("ICON")) insert(QStringLiteral("ping_result_user"), QStringLiteral("ICON"));
        insert(QStringLiteral("ping_result_user_v1"), true);
        if (!stored.isEmpty()) save();
    }
    if (!value(QStringLiteral("dns_through_vpn_off_v1")).toBool()) {
        insert(QStringLiteral("dns_through_vpn"), false);
        insert(QStringLiteral("dns_through_vpn_off_v1"), true);
        if (!stored.isEmpty()) save();
    }
    // Every save wrote the old ping defaults (10 s, double) into the file, so they moved to the new ones once.
    if (!value(QStringLiteral("ping_fast_v1")).toBool()) {
        if (value(QStringLiteral("ping_timeout")).toInt() == 10) insert(QStringLiteral("ping_timeout"), 7);
        if (value(QStringLiteral("ping_mode")).toString() == QLatin1String("DOUBLE")) insert(QStringLiteral("ping_mode"), QStringLiteral("SINGLE"));
        insert(QStringLiteral("ping_fast_v1"), true);
        if (!stored.isEmpty()) save();
    }
    // The saved default probe moves back to Happ's: servers that leave in Russia couldn't reach limcore.org/ping/.
    if (!value(QStringLiteral("ping_url_v1")).toBool()) {
        if (value(QStringLiteral("ping_url")).toString() == QLatin1String("https://limcore.org/ping/")) insert(QStringLiteral("ping_url"), DefaultPingUrl);
        insert(QStringLiteral("ping_url_v1"), true);
        if (!stored.isEmpty()) save();
    }
}

bool Settings::validText(const QString &key, const QString &text) const
{
    if (key == QLatin1String("ping_url") || key == QLatin1String("resolve_dns_domain")) {
        const QUrl url(text, QUrl::StrictMode);
        return isWebAddress(url) && (key == QLatin1String("ping_url") || url.scheme() == QLatin1String("https"));
    }
    if (key == QLatin1String("vpn_dns") || key == QLatin1String("resolve_dns_ip")) {
        static const QRegularExpression ipv4(QStringLiteral(R"(\A[0-9]{1,3}(?:\.[0-9]{1,3}){3}\z)"));
        if (!ipv4.match(text).hasMatch()) return false;
        for (const auto &part : text.split(QLatin1Char('.')))
            if (part.toInt() > 255) return false;
        return true;
    }
    if (key == QLatin1String("fragment_length") || key == QLatin1String("fragment_interval")
        || key == QLatin1String("fragment_max_split") || key == QLatin1String("noise_delay") || key == QLatin1String("noise_range")) {
        static const QRegularExpression range(QStringLiteral(R"(\A([0-9]{1,5})(?:-([0-9]{1,5}))?\z)"));
        const auto m = range.match(text);
        if (!m.hasMatch()) return false;
        const int low = m.captured(1).toInt();
        const int high = m.hasCaptured(2) ? m.captured(2).toInt() : low;
        return low <= high && (key != QLatin1String("noise_range") || high <= 255);
    }
    return true;
}

QVariantMap Settings::connectionSnapshot() const
{
    // Never serialize the entire settings map: it contains credentials, identity and telemetry.
    static const auto fields = QStringLiteral(
        "desktop_tunnel_mode desktop_tun_provider per_app_mode per_app_packages per_app_block per_app_servers "
        "fragment_enabled fragment_packets fragment_length fragment_interval fragment_max_split fragment_noises "
        "noise_type noise_packet noise_delay noise_range mux mux_concurrency mux_xudp mux_quic "
        "vpn_dns local_dns local_dns_port dns_through_vpn dns_from_json ip_mode auto_switch kill_switch kill_switch_lan"
    ).split(QLatin1Char(' '));
    QVariantMap result;
    for (const auto &field : fields) result.insert(field, get(field));
    return result;
}

bool Settings::restoreConnectionSnapshot(const QVariantMap &values, bool validateOnly)
{
    const auto current = connectionSnapshot();
    if (values.keys() != current.keys()) return false;
    QVariantMap normalized;
    for (auto it = values.cbegin(); it != values.cend(); ++it) {
        const auto &key = it.key();
        const auto input = QJsonValue::fromVariant(it.value());
        const auto type = current.value(key).typeId();
        if (type == QMetaType::QStringList) {
            if (!input.isArray()) return false;
            QStringList items;
            for (const auto &item : input.toArray()) {
                if (!item.isString() || item.toString().isEmpty()) return false;
                items << item.toString();
            }
            normalized.insert(key, items);
        } else if (type == QMetaType::Int) {
            if (!input.isDouble() || input.toInt() != input.toDouble()) return false;
            const int n = input.toInt();
            if (key == QLatin1String("local_dns_port") ? (n < 1 || n > 65535) : (n < -1 || n > 1024)) return false;
            normalized.insert(key, n);
        } else {
            if (type == QMetaType::Bool ? !input.isBool() : !input.isString()) return false;
            normalized.insert(key, it.value());
        }
    }
    const auto valid = [&](const char *key, const char *allowed) {
        return QString::fromLatin1(allowed).split(QLatin1Char(' ')).contains(normalized.value(QLatin1String(key)).toString());
    };
    if (!valid("desktop_tunnel_mode", "TUN MIXED SYSTEM_PROXY PROXY_ONLY") ||
        !valid("ip_mode", "IPV4 IPV6 IPV4_IPV6") ||
        !validText(QStringLiteral("vpn_dns"), normalized.value(QStringLiteral("vpn_dns")).toString()) ||
        !valid("desktop_tun_provider", "XRAY SINGBOX TUN2PROXY") || !valid("per_app_mode", "OFF ON BYPASS") ||
        !QJsonDocument::fromJson(normalized.value(QStringLiteral("per_app_servers")).toString().toUtf8()).isObject()) return false;
    if (validateOnly) return true;
    QStringList changes;
    for (auto it = normalized.cbegin(); it != normalized.cend(); ++it) {
        if (it.value() == current.value(it.key())) continue;
        insert(it.key(), it.value());
        changes.append(it.key());
    }
    if (!changes.isEmpty()) save();
    for (const auto &key : changes) emit changed(key);
    return true;
}

void Settings::set(const QString &key, const QVariant &v)
{
    if (value(key) == v) return;
    insert(key, v);
    save();
    emit changed(key);
}

QVariant Settings::updateValue(const QString &key, const QVariant &input)
{
    // From QML: keep the stored type (QML hands numbers over as doubles).
    const QVariant fallback = m_defaults.value(key);
    QVariant converted = input;
    if (fallback.isValid() && fallback.typeId() != input.typeId() && input.canConvert(fallback.metaType())) converted.convert(fallback.metaType());
    // Saved and announced once the map holds the new value.
    QMetaObject::invokeMethod(this, [this, key] {
        save();
        emit changed(key);
    }, Qt::QueuedConnection);
    return converted;
}

void Settings::reset(bool keepRouting)
{
    const QVariant routing = value(QStringLiteral("routing"));
    for (auto it = m_defaults.cbegin(); it != m_defaults.cend(); ++it) {
        if (keepRouting && it.key() == QLatin1String("routing")) continue;
        // The install stays the same install.
        if (it.key() == QLatin1String("telemetry_id") || it.key() == QLatin1String("kill_switch_active")) continue;
        if (value(it.key()) != it.value()) {
            insert(it.key(), it.value());
            emit changed(it.key());
        }
    }
    if (keepRouting) insert(QStringLiteral("routing"), routing);
    save();
}

void Settings::save() const
{
    QJsonObject o;
    for (const QString &key : keys()) {
        const QVariant v = value(key);
        if (v.typeId() == QMetaType::QStringList) o.insert(key, QJsonArray::fromStringList(v.toStringList()));
        else o.insert(key, QJsonValue::fromVariant(v));
    }
    QSaveFile f(m_file);
    if (!f.open(QIODevice::WriteOnly)) return;
    f.write(QJsonDocument(o).toJson(QJsonDocument::Compact));
    f.commit();
}

FragmentSettings Settings::fragment() const
{
    FragmentSettings f;
    f.enabled = flag(QStringLiteral("fragment_enabled"));
    f.packets = text(QStringLiteral("fragment_packets"));
    f.length = text(QStringLiteral("fragment_length"));
    f.interval = text(QStringLiteral("fragment_interval"));
    f.maxSplit = text(QStringLiteral("fragment_max_split"));
    f.noises = flag(QStringLiteral("fragment_noises"));
    f.noiseType = text(QStringLiteral("noise_type"));
    f.noisePacket = text(QStringLiteral("noise_packet"));
    f.noiseDelay = text(QStringLiteral("noise_delay"));
    f.noiseRange = text(QStringLiteral("noise_range"));
    return f;
}

void Settings::setFragment(const FragmentSettings &f)
{
    set(QStringLiteral("fragment_enabled"), f.enabled);
    set(QStringLiteral("fragment_packets"), f.packets);
    set(QStringLiteral("fragment_length"), f.length);
    set(QStringLiteral("fragment_interval"), f.interval);
    set(QStringLiteral("fragment_max_split"), f.maxSplit);
    set(QStringLiteral("fragment_noises"), f.noises);
    set(QStringLiteral("noise_type"), f.noiseType);
    set(QStringLiteral("noise_packet"), f.noisePacket);
    set(QStringLiteral("noise_delay"), f.noiseDelay);
    set(QStringLiteral("noise_range"), f.noiseRange);
}

MuxSettings Settings::mux() const
{
    MuxSettings m;
    m.enabled = flag(QStringLiteral("mux"));
    m.concurrency = number(QStringLiteral("mux_concurrency"));
    m.xudpConcurrency = number(QStringLiteral("mux_xudp"));
    m.xudpProxyUDP443 = text(QStringLiteral("mux_quic"));
    return m;
}

void Settings::setMux(const MuxSettings &m)
{
    set(QStringLiteral("mux"), m.enabled);
    set(QStringLiteral("mux_concurrency"), m.concurrency);
    set(QStringLiteral("mux_xudp"), m.xudpConcurrency);
    set(QStringLiteral("mux_quic"), m.xudpProxyUDP443);
}

RoutingState Settings::routing() const
{
    return RoutingState::fromJson(QJsonDocument::fromJson(text(QStringLiteral("routing")).toUtf8()).object());
}

void Settings::setRouting(const RoutingState &state)
{
    set(QStringLiteral("routing"), QString::fromUtf8(QJsonDocument(state.toJson()).toJson(QJsonDocument::Compact)));
}

DeviceIdentity Settings::customDevice() const
{
    return {text(QStringLiteral("device_hwid")), text(QStringLiteral("device_os")), text(QStringLiteral("device_os_version")), text(QStringLiteral("device_model"))};
}

}  // namespace limcore
