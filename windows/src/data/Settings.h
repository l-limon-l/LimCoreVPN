#pragma once

#include "data/Models.h"
#include "data/RoutingProfile.h"

#include <QQmlPropertyMap>
#include <QSet>
#include <QString>
#include <QVariant>

namespace limcore {

/** What a subscription request says about the device (x-hwid, x-device-os, x-ver-os, x-device-model). */
struct DeviceIdentity {
    QString hwid, os, osVersion, model;

    /** This device with the non-blank values of [custom] put in. */
    DeviceIdentity overriddenBy(const DeviceIdentity &custom) const;
    /** 16 random hex digits, the length of our own HWID. */
    static QString randomHwid();
    /** Normalize clipboard spacing, retaining ordinary internal spaces. */
    static QString normalizeValue(const QString &value);
    /** One-based position of the first invalid character in the editor, or zero. */
    static int invalidPosition(const QString &value);
    static bool isValidValue(const QString &value) { return invalidPosition(value) == 0; }
    bool isValid() const { return isValidValue(hwid) && isValidValue(os) && isValidValue(osVersion) && isValidValue(model); }
};

/**
 * User preferences, kept as one JSON object in settings.json with the Kotlin apps' keys
 * (local_dns, ip_mode, desktop_tunnel_mode…). QML reads and writes them as properties
 * (settings.local_dns); C++ uses the typed helpers. Every change is saved at once.
 */
class Settings : public QQmlPropertyMap {
    Q_OBJECT

public:
    explicit Settings(const QString &file, QObject *parent = nullptr);

    QVariant get(const QString &key) const { return value(key); }
    bool flag(const QString &key) const { return value(key).toBool(); }
    int number(const QString &key) const { return value(key).toInt(); }
    QString text(const QString &key) const { return value(key).toString(); }
    QStringList list(const QString &key) const { return value(key).toStringList(); }

    /** Stores [value] and tells listeners; no-op if it didn't change. */
    void set(const QString &key, const QVariant &value);
    /** Check a trimmed address or range before applying it from a field or provider. */
    Q_INVOKABLE bool validText(const QString &key, const QString &value) const;
    QVariantMap connectionSnapshot() const;
    bool restoreConnectionSnapshot(const QVariantMap &values, bool validateOnly = false);
    /** Back to the defaults (the routing profiles too, unless kept). */
    Q_INVOKABLE void reset(bool keepRouting = false);

    FragmentSettings fragment() const;
    void setFragment(const FragmentSettings &f);
    MuxSettings mux() const;
    void setMux(const MuxSettings &m);
    RoutingState routing() const;
    void setRouting(const RoutingState &state);
    DeviceIdentity customDevice() const;

    static const QStringList LogLevels;
    static inline const QString DefaultPingUrl = QStringLiteral("https://www.gstatic.com/generate_204");

signals:
    /** A value changed (from QML or C++). */
    void changed(const QString &key);

protected:
    QVariant updateValue(const QString &key, const QVariant &input) override;

private:
    void save() const;

    QString m_file;
    QVariantMap m_defaults;
};

}  // namespace limcore
