#include "app/BuildInfo.h"

#include "limcore_build_date.h"

namespace limcore {

QDate buildDate()
{
    return QDate::fromString(QStringLiteral(LIMCORE_BUILD_DATE), Qt::ISODate);
}

}  // namespace limcore
