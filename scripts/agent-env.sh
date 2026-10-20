#!/usr/bin/env bash
# Source this in every new shell. Setup-script exports do not survive across agent tools.
LIMCORE_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIMCORE_ENV_ACTIVATE="${LIMCORE_ENV_ACTIVATE:-/workspace/.limcore-environment/activate.sh}"
if [ -f "$LIMCORE_ENV_ACTIVATE" ]; then
    source "$LIMCORE_ENV_ACTIVATE"
    export LIMCORE_RETAINED_ENV=1
fi
export LIMCORE_STATE="${LIMCORE_STATE:-${LIMCORE_ENV_ROOT:-$LIMCORE_ROOT/.build-env}/task-state}"
export LIMCORE_WRITE_FIXTURES="${LIMCORE_WRITE_FIXTURES:-false}"
export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export GOTOOLCHAIN="${GOTOOLCHAIN:-go1.27.1}"
if [ "${LIMCORE_RETAINED_ENV:-}" != 1 ] && [ -x /opt/limcore-go/bin/go ]; then export PATH="/opt/limcore-go/bin:$PATH"; fi
if [ -z "${JAVA_HOME:-}" ] && [ -d /usr/lib/jvm/java-21-openjdk-amd64 ]; then
    export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
    export PATH="$JAVA_HOME/bin:$PATH"
fi
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$LIMCORE_STATE/gradle}"
export LIMCORE_QT="${LIMCORE_QT:-/opt/limcore-qt/6.8.3/gcc_64}"
export LIMCORE_KEYSTORE="${LIMCORE_KEYSTORE:-$LIMCORE_ROOT/signing/limcore.keystore}"
export PATH="$LIMCORE_STATE/venv/bin:$ANDROID_HOME/build-tools/36.0.0:$ANDROID_HOME/platform-tools:$PATH"
