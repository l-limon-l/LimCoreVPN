#!/usr/bin/env bash
# Source this in every new shell. Setup-script exports do not survive across agent tools.
LIMCORE_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export LIMCORE_STATE="$LIMCORE_ROOT/.build-env"
export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export GOTOOLCHAIN="${GOTOOLCHAIN:-go1.27.1}"
if [ -x /opt/limcore-go/bin/go ]; then export PATH="/opt/limcore-go/bin:$PATH"; fi
if [ -d /usr/lib/jvm/java-21-openjdk-amd64 ]; then
    export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
    export PATH="$JAVA_HOME/bin:$PATH"
fi
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$LIMCORE_STATE/gradle}"
export LIMCORE_QT="${LIMCORE_QT:-/opt/limcore-qt/6.8.3/gcc_64}"
export LIMCORE_KEYSTORE="${LIMCORE_KEYSTORE:-$LIMCORE_ROOT/signing/limcore.keystore}"
export PATH="$LIMCORE_STATE/venv/bin:$ANDROID_HOME/build-tools/36.0.0:$ANDROID_HOME/platform-tools:$PATH"
