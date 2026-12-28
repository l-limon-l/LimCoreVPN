#include "core/CoreErrors.h"

#include "core/Lang.h"

#include <QRegularExpression>

namespace limcore::CoreErrors {

namespace {
QString after(const QString &error, const QString &marker)
{
    const int at = error.indexOf(marker, 0, Qt::CaseInsensitive);
    if (at < 0) return {};
    QString rest = error.mid(at + marker.size()).trimmed();
    // Up to the next "> " of Xray's wrapped errors.
    const int stop = rest.indexOf(QLatin1String(" > "));
    if (stop > 0) rest = rest.left(stop);
    return rest.remove(QLatin1Char('"')).trimmed();
}
}  // namespace

QString humanize(const QString &error)
{
    const QString e = error.toLower();
    auto has = [&e](const char *s) { return e.contains(QLatin1String(s)); };
    using Lang::t;

    if (has("unsupported cipher method") || has("unknown cipher method")) {
        const QString method = after(error, has("unsupported") ? QStringLiteral("unsupported cipher method:") : QStringLiteral("unknown cipher method:"));
        return t(QStringLiteral("Ядро не поддерживает шифр %1 этого сервера. Попросите у провайдера сервер с другим шифром."),
                 QStringLiteral("The core doesn't support this server's cipher %1. Ask the provider for a server with another cipher."))
            .arg(method);
    }
    if (has("unknown protocol:") || has("unknown config id:")) {
        const QString what = after(error, has("unknown protocol:") ? QStringLiteral("unknown protocol:") : QStringLiteral("unknown config id:"));
        return t(QStringLiteral("Ядро не знает протокол или параметр «%1» в конфигурации сервера. Возможно, конфигурация сделана для другой версии Xray."),
                 QStringLiteral("The core doesn't know the protocol or setting «%1» in the server's configuration. It may be made for another Xray version."))
            .arg(what);
    }
    static const QRegularExpression geoCode(QStringLiteral("([A-Za-z0-9_.!@-]+) not found in (geosite|geoip)"), QRegularExpression::CaseInsensitiveOption);
    if (const auto m = geoCode.match(error); m.hasMatch())
        return t(QStringLiteral("В файле %1 нет раздела «%2», который нужен правилам маршрутизации."), QStringLiteral("%1 has no section «%2» the routing rules need."))
            .arg(m.captured(2).toLower() + QStringLiteral(".dat"), m.captured(1));
    if (has("failed to parse id") || has("invalid id") || has("invalid user id") || has("failed to parse user"))
        return t(QStringLiteral("Неверный идентификатор пользователя (UUID) в конфигурации сервера."),
                 QStringLiteral("The user id (UUID) in the server's configuration is invalid."));
    if (has("reality: publickey == nil") || (has("reality") && (has("publickey") || has("public key"))))
        return t(QStringLiteral("Неверный или пустой публичный ключ REALITY в конфигурации сервера."),
                 QStringLiteral("The REALITY public key in the server's configuration is invalid or empty."));
    if (has("reality only supports"))
        return t(QStringLiteral("REALITY работает только с транспортами RAW, XHTTP и gRPC, а у сервера другой."),
                 QStringLiteral("REALITY works only with the RAW, XHTTP and gRPC transports, and the server uses another."));
    if (has("invalid wireguard secret key"))
        return t(QStringLiteral("Проверьте секретный ключ WireGuard или AmneziaWG."), QStringLiteral("Check the WireGuard or AmneziaWG private key."));
    if (has("amneziawg header ranges overlap"))
        return t(QStringLiteral("Значения и диапазоны H1–H4 в AmneziaWG не должны пересекаться."),
                 QStringLiteral("AmneziaWG header values and ranges H1–H4 must not overlap."));
    if (has("invalid amneziawg junk packet sizes"))
        return t(QStringLiteral("Проверьте параметры AmneziaWG. Jmin не должен превышать Jmax. Если Jc больше нуля, укажите положительный Jmax."),
                 QStringLiteral("Check the AmneziaWG options. Jmin must not exceed Jmax. When Jc is positive, Jmax must be positive too."));
    if (has("invalid amneziawg mtu or s4"))
        return t(QStringLiteral("Проверьте MTU и S4 в AmneziaWG. MTU должен быть от 576 до 1900, а сумма MTU и S4 не должна превышать 1960."),
                 QStringLiteral("Check the AmneziaWG MTU and S4. MTU must be between 576 and 1900, and MTU plus S4 must not exceed 1960."));
    if (has("amneziawg header protection requires"))
        return t(QStringLiteral("При защите заголовков AmneziaWG каждое значение S1–S4 должно быть не меньше 12."),
                 QStringLiteral("AmneziaWG header protection requires each of S1–S4 to be at least 12."));
    if (has("invalid amneziawg peer key") || has("invalid amneziawg private key") || has("invalid amneziawg header protection key"))
        return t(QStringLiteral("Проверьте ключи и локальный адрес в профиле AmneziaWG."), QStringLiteral("Check the keys and local address in the AmneziaWG profile."));
    if (has("invalid amneziawg endpoint") || has("invalid amneziawg allowed ip"))
        return t(QStringLiteral("Проверьте Endpoint и AllowedIPs в профиле AmneziaWG."), QStringLiteral("Check Endpoint and AllowedIPs in the AmneziaWG profile."));
    if (has("amneziawg requires userspace"))
        return t(QStringLiteral("Для AmneziaWG уберите поле Reserved и включите noKernelTun."),
                 QStringLiteral("For AmneziaWG, remove Reserved and enable noKernelTun."));
    if (has("invalid amneziawg") || has("invalid or empty amneziawg") || has("unknown amneziawg") || has("duplicate amneziawg"))
        return t(QStringLiteral("Проверьте названия и значения параметров AmneziaWG в секции [Interface]."),
                 QStringLiteral("Check the AmneziaWG option names and values in the [Interface] section."));
    if (has("failed to parse certificate") || has("failed to parse raw certificate") || has("failed to load certificate") || has("failed to parse key"))
        return t(QStringLiteral("Не удалось прочитать сертификат или ключ TLS из конфигурации сервера."),
                 QStringLiteral("Couldn't read the TLS certificate or key in the server's configuration."));
    if (has("failed to parse name server") || has("failed to parse udp dns server"))
        return t(QStringLiteral("Неверный адрес DNS-сервера в конфигурации."), QStringLiteral("A DNS server address in the configuration is invalid."));
    if (has("failed to parse address"))
        return t(QStringLiteral("Неверный адрес сервера в конфигурации."), QStringLiteral("A server address in the configuration is invalid."));
    if (has("failed to parse json config") || has("invalid character") || has("unexpected end of json") || has("cannot unmarshal"))
        return t(QStringLiteral("Конфигурация сервера повреждена или записана неверно (ошибка JSON)."),
                 QStringLiteral("The server's configuration is damaged or malformed (a JSON error)."));
    return error;
}

}  // namespace limcore::CoreErrors
