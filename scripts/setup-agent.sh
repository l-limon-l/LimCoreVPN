#!/usr/bin/env bash
# Install dependencies only. Building and publishing always need a user request.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROFILE="${1:-android}"
case "$PROFILE" in android|linux|openwrt) ;; *) echo 'Usage: setup-agent.sh android|linux|openwrt' >&2; exit 2 ;; esac
[[ "$(uname -s)" == Linux && "$(uname -m)" == x86_64 ]] || { echo 'Use a Linux x86_64 environment for this setup.' >&2; exit 1; }
source "$ROOT/scripts/agent-env.sh"
if [[ "$PROFILE" == android && "${LIMCORE_RETAINED_ENV:-}" == 1 ]]; then
    # The saved platform installer owns toolchains, proxy CA/trust and shared caches.
    # Never replace it with apt/opt installations or discard incremental build outputs.
    for directory in "$ANDROID_HOME/platforms/android-36" "$ANDROID_HOME/build-tools/36.0.0" "$ANDROID_NDK_HOME"; do
        [[ -d "$directory" ]] || { echo "Retained dependency missing: $directory. Rerun the saved environment installer." >&2; exit 1; }
    done
    [[ -s "$LIMCORE_KEYSTORE" ]] || { echo 'Existing release keystore missing; do not generate a replacement.' >&2; exit 1; }
    java -version
    javac -version
    go version
    echo 'Using the retained Android environment; no toolchain installation or application build started.'
    exit 0
fi
if [[ "$PROFILE" == linux ]]; then
    . /etc/os-release
    [[ "$ID" == ubuntu && "$VERSION_ID" == 22.04 ]] || {
        echo 'Release packages must use Ubuntu 22.04. Use tools/containers/linux.Dockerfile.' >&2; exit 1;
    }
fi
admin=()
if [[ $EUID != 0 ]]; then admin=(sudo); fi
export DEBIAN_FRONTEND=noninteractive
"${admin[@]}" apt-get update -qq
common=(ca-certificates git curl unzip zip python3 python3-venv build-essential)
case "$PROFILE" in
    android) common+=(openjdk-21-jdk-headless) ;;
    linux) common+=(cmake ninja-build patchelf file desktop-file-utils libgl1-mesa-dev libegl1
        libxkbcommon-x11-0 libxkbcommon-dev libfontconfig1 libdbus-1-3 libxcb-cursor0
        libxcb-icccm4 libxcb-image0 libxcb-keysyms1 libxcb-randr0 libxcb-render-util0
        libxcb-shape0 libxcb-xinerama0 libxcb-xkb1 libxcb-xfixes0 libwayland-client0
        libwayland-cursor0 libwayland-egl1) ;;
    openwrt) common+=(fakeroot libssl-dev lua5.1 meson ninja-build openssl wget ruby ruby-dev) ;;
esac
"${admin[@]}" apt-get install -y --no-install-recommends "${common[@]}"
"${admin[@]}" bash "$ROOT/scripts/install-go.sh"
mkdir -p "$LIMCORE_STATE"
source "$ROOT/scripts/agent-env.sh"
cd "$ROOT"
git submodule update --init --recursive
case "$PROFILE" in
    android)
        [[ -s "$LIMCORE_KEYSTORE" ]] || { echo 'Existing release keystore missing; do not generate a replacement.' >&2; exit 1; }
        "${admin[@]}" mkdir -p "$ANDROID_HOME"
        if [[ ! -w "$ANDROID_HOME" ]]; then "${admin[@]}" chown "$(id -u):$(id -g)" "$ANDROID_HOME"; fi
        bash scripts/setup-android-sdk.sh --ndk
        (cd native/libcore && go mod download)
        ./gradlew --no-daemon --version
        ;;
    linux)
        if [[ ! -x "$LIMCORE_QT/bin/qmake" ]]; then
            python3 -m venv "$LIMCORE_STATE/venv"
            "$LIMCORE_STATE/venv/bin/pip" install 'aqtinstall==3.3.0'
            "${admin[@]}" mkdir -p /opt/limcore-qt
            "${admin[@]}" chown "$(id -u):$(id -g)" /opt/limcore-qt
            "$LIMCORE_STATE/venv/bin/aqt" install-qt linux desktop 6.8.3 linux_gcc_64 -O /opt/limcore-qt
        fi
        (cd native/libcore && go mod download)
        ;;
    openwrt)
        command -v fpm >/dev/null || "${admin[@]}" gem install fpm --version 1.17.0 --no-document
        if ! command -v apk >/dev/null; then
            [[ -d "$LIMCORE_STATE/apk-tools/.git" ]] || git clone https://github.com/alpinelinux/apk-tools "$LIMCORE_STATE/apk-tools"
            git -C "$LIMCORE_STATE/apk-tools" checkout b5a31c0d865342ad80be10d68f1bb3d3ad9b0866
            meson setup "$LIMCORE_STATE/apk-tools/build" "$LIMCORE_STATE/apk-tools" \
                -Db_lto=true -Dcompressed-help=false -Ddocs=disabled -Dhelp=enabled -Dlua_version=5.1 \
                -Ddefault_library=static -Durl_backend=wget -Dzstd=false -Dpython=disabled -Dtests=disabled -Dcrypto_backend=openssl
            ninja -C "$LIMCORE_STATE/apk-tools/build"
            "${admin[@]}" meson install -C "$LIMCORE_STATE/apk-tools/build" --strip
        fi
        if ! command -v po2lmo >/dev/null; then
            [[ -d "$LIMCORE_STATE/luci/.git" ]] || git clone --depth 1 --filter=blob:none --sparse https://github.com/openwrt/luci "$LIMCORE_STATE/luci"
            git -C "$LIMCORE_STATE/luci" sparse-checkout set modules/luci-base/src
            make -C "$LIMCORE_STATE/luci/modules/luci-base/src" po2lmo
            "${admin[@]}" install -m755 "$LIMCORE_STATE/luci/modules/luci-base/src/po2lmo" /usr/local/bin/po2lmo
        fi
        if ! command -v ipkg-build >/dev/null; then
            curl -fL --retry 3 https://raw.githubusercontent.com/openwrt/openwrt/master/scripts/ipkg-build -o "$LIMCORE_STATE/ipkg-build"
            "${admin[@]}" install -m755 "$LIMCORE_STATE/ipkg-build" /usr/local/bin/ipkg-build
        fi
        ;;
esac
echo "Dependencies ready ($PROFILE). No application build or publication was started."
