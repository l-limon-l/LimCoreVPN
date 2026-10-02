#pragma once

#include <QString>

namespace limcore::Lang {

/** Whether the interface is in Russian (else English); set from the "language" setting. */
bool russian();
void setRussian(bool russian);
/** Russian for AUTO when the system language is Russian, Belarusian, Ukrainian or Kazakh. */
bool russianFor(const QString &languageSetting);

/** The text in the interface language: every message exists in Russian and English. */
inline QString t(const QString &ru, const QString &en) { return russian() ? ru : en; }

}  // namespace limcore::Lang
