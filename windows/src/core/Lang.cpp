#include "core/Lang.h"

#include <QLocale>

namespace limcore::Lang {

namespace {
bool g_russian = true;
}

bool russian() { return g_russian; }
void setRussian(bool russian) { g_russian = russian; }

bool russianFor(const QString &languageSetting)
{
    if (languageSetting == QLatin1String("RUSSIAN")) return true;
    if (languageSetting == QLatin1String("ENGLISH")) return false;
    const QString language = QLocale::system().name().section(QLatin1Char('_'), 0, 0);
    return language == QLatin1String("ru") || language == QLatin1String("be") || language == QLatin1String("uk") || language == QLatin1String("kk");
}

}  // namespace limcore::Lang
