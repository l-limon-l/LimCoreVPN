#pragma once

#include <QDate>

namespace limcore {

/** The date of the code this build is made of: its last commit (C11, cmake/BuildDate.cmake). */
QDate buildDate();

}  // namespace limcore
