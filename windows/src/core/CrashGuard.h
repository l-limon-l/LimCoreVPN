#pragma once

#include <QString>

namespace limcore {

/**
 * Notices that the last run of the app didn't end cleanly. install() leaves a marker file
 * (running.txt in the data folder) that cleanExit() removes; a marker found on the next start is a
 * crash. A native crash (Windows: an unhandled exception, Linux: SIGSEGV, SIGABRT…) or qFatal also
 * writes what it knows into the marker: the exception or signal, the module and offset or a
 * backtrace, the last fatal message.
 */
namespace CrashGuard {

/** Read without consuming the report. The automatic backend can then recover before Qt starts. */
bool graphicsCrash(const QString &dataDir);

/** Returns the previous run's crash report (empty if it ended cleanly), then arms the marker for this run. */
QString install(const QString &dataDir, const QString &version);
void cleanExit();

}  // namespace CrashGuard

}  // namespace limcore
