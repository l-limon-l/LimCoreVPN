#!/usr/bin/env bash
# Installs the Android SDK (and optionally the NDK) needed to build LimCoreVPN.
# Idempotent: re-running only installs what is missing.
#
# Usage: scripts/setup-android-sdk.sh [--ndk]
#   --ndk   also install the NDK (needed only to build the Go core, see native/)
set -euo pipefail

ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
CMDLINE_TOOLS_VERSION="13114758"
PLATFORM="platforms;android-36"
BUILD_TOOLS="build-tools;36.0.0"
NDK="ndk;28.2.13676358"

WITH_NDK=0
for arg in "$@"; do
  case "$arg" in
    --ndk) WITH_NDK=1 ;;
    *) echo "unknown argument: $arg" >&2; exit 1 ;;
  esac
done

SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"

if [ ! -x "$SDKMANAGER" ]; then
  echo "Installing Android command-line tools into $ANDROID_HOME"
  tmp="$(mktemp -d)"
  curl -fsSL -o "$tmp/cmdline-tools.zip" \
    "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_VERSION}_latest.zip"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  unzip -q "$tmp/cmdline-tools.zip" -d "$tmp"
  rm -rf "$ANDROID_HOME/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm -rf "$tmp"
fi

packages=("platform-tools" "$PLATFORM" "$BUILD_TOOLS")
if [ "$WITH_NDK" = 1 ]; then
  packages+=("$NDK")
fi

missing=()
for pkg in "${packages[@]}"; do
  if [ ! -d "$ANDROID_HOME/${pkg//;//}" ]; then
    missing+=("$pkg")
  fi
done

if [ ${#missing[@]} -gt 0 ]; then
  yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses > /dev/null || true
  echo "Installing SDK packages: ${missing[*]}"
  "$SDKMANAGER" --sdk_root="$ANDROID_HOME" "${missing[@]}" > /dev/null
fi

echo "Android SDK ready at $ANDROID_HOME"
