#!/bin/bash
# Prepares a Claude Code on the web session: Android SDK + NDK, the Go toolchain Xray
# needs, and warm Gradle/Go caches (the container is snapshotted after this hook).
set -euo pipefail

if [ "${CLAUDE_CODE_REMOTE:-}" != "true" ]; then
  exit 0
fi

cd "$CLAUDE_PROJECT_DIR"
export ANDROID_HOME=/opt/android-sdk
export GOTOOLCHAIN=go1.27.1

./scripts/setup-android-sdk.sh --ndk
git submodule update --init --recursive

{
  echo "export ANDROID_HOME=$ANDROID_HOME"
  echo "export GOTOOLCHAIN=$GOTOOLCHAIN"
} >> "$CLAUDE_ENV_FILE"

# Downloads Go modules and Gradle dependencies, builds the native core once.
(cd native/libcore && go mod download)
./gradlew --no-daemon -q assembleDebug
