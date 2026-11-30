#pragma once

#include <QString>

namespace limcore::CoreErrors {

/**
 * The core's start error in the app's language (docs/happ-spec/happ-desktop.md part E, "понятная
 * ошибка запуска ядра"): the usual Xray complaints (a broken config, an unsupported cipher or
 * protocol, a bad id or key, a missing geo section, a certificate, REALITY settings) become a
 * sentence that says what is wrong; anything else stays as Xray wrote it. The original goes to the log.
 */
QString humanize(const QString &error);

}  // namespace limcore::CoreErrors
