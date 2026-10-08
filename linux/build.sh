#!/usr/bin/env bash
# Builds LimCore for Linux (the Qt project in ../windows, with ../linux/src):
#   linux/build.sh [Release|Debug] [--tests]
# Needs Qt 6.8 for gcc_64 ($LIMCORE_QT or ~/.limcore-tools/qt/6.8.3/gcc_64), CMake, Ninja, a C++20
# compiler and Go >= 1.27 (on PATH, $LIMCORE_GO or ~/.limcore-tools/go). The app is
# linux/build/<config>/limcore; --tests also runs the unit tests (headless).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
config="Release"
tests=0
for arg in "$@"; do
    case "$arg" in
        --tests) tests=1 ;;
        Release|Debug|RelWithDebInfo) config="$arg" ;;
        *) echo "unknown argument: $arg" >&2; exit 2 ;;
    esac
done
qt="${LIMCORE_QT:-$HOME/.limcore-tools/qt/6.8.3/gcc_64}"
build="$here/build/$config"
cmake -S "$here/../windows" -B "$build" -G Ninja -DCMAKE_BUILD_TYPE="$config" -DCMAKE_PREFIX_PATH="$qt"
# -k 0: every error at once, not just the first.
cmake --build "$build" -- -k 0
if [[ $tests == 1 ]]; then
    # The self-test clicks through the real window; it wants a desktop, not CI.
    QT_QPA_PLATFORM=offscreen ctest --test-dir "$build" --output-on-failure -E selftest
fi
