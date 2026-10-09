#!/usr/bin/env bash
# Builds LimCore and packs it as an AppImage, which is also its installer (src/Setup.cpp):
#   linux/package.sh   →   linux/build/LimCore-<version>-x86_64.AppImage
# Qt and its plugins (X11 and Wayland) go inside with linuxdeploy and its Qt plugin
# ($LIMCORE_LINUXDEPLOY: a folder with both, else downloaded once into ~/.limcore-tools/linuxdeploy).
# Build on an old distribution (CI uses Ubuntu 22.04): the AppImage runs where glibc is as new or newer.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$here/.."
qt="${LIMCORE_QT:-$HOME/.limcore-tools/qt/6.8.3/gcc_64}"
version="$(sed -n 's/^project(LimCore VERSION \([0-9.]*\).*/\1/p' "$repo/windows/CMakeLists.txt")"
build="$here/build/Release"

"$here/build.sh" Release

tools="${LIMCORE_LINUXDEPLOY:-$HOME/.limcore-tools/linuxdeploy}"
mkdir -p "$tools"
for tool in linuxdeploy-x86_64.AppImage linuxdeploy-plugin-qt-x86_64.AppImage; do
    if [[ ! -x "$tools/$tool" ]]; then
        project="${tool%-x86_64.AppImage}"
        curl -fsSL -o "$tools/$tool" "https://github.com/linuxdeploy/$project/releases/download/continuous/$tool"
        chmod +x "$tools/$tool"
    fi
done

appdir="$build/AppDir"
rm -rf "$appdir"
cmake --install "$build" --prefix "$appdir/usr"
install -Dm644 "$repo/windows/resources/limcore.png" "$build/icon/limcore.png"

export PATH="$tools:$qt/bin:$PATH"
export QMAKE="$qt/bin/qmake"
export LD_LIBRARY_PATH="$qt/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
# The QML the binary carries, so the Qt plugin finds the modules it imports.
export QML_SOURCES_PATHS="$repo/windows/qml"
# X11 (xcb) comes by default; Wayland too, for Plasma 6 and GNOME sessions; offscreen for
# --headless (the Decky plugin's LimCore in Game Mode, where it has no display of its own).
export EXTRA_PLATFORM_PLUGINS="libqwayland-egl.so;libqwayland-generic.so;libqoffscreen.so"
export LDAI_OUTPUT="LimCore-$version-x86_64.AppImage"
export OUTPUT="$LDAI_OUTPUT"
export APPIMAGE_EXTRACT_AND_RUN=1
cd "$build"
rm -f "$LDAI_OUTPUT"
"$tools/linuxdeploy-x86_64.AppImage" --appdir "$appdir" \
    --executable "$appdir/usr/bin/limcore" \
    --desktop-file "$here/limcore.desktop" \
    --icon-file "$build/icon/limcore.png" \
    --custom-apprun "$here/AppRun" \
    --plugin qt
# The Qt plugin brings the Wayland platform plugin but not what it loads to draw (wayland-egl),
# to sit in a window (xdg-shell) and to decorate it: without them Plasma 6 / GNOME on Wayland
# can't show the window. Copied in with their own dependencies, then packed.
extra=()
for dir in wayland-graphics-integration-client wayland-shell-integration wayland-decoration-client; do
    if [[ -d "$qt/plugins/$dir" ]]; then
        mkdir -p "$appdir/usr/plugins/$dir"
        cp -a "$qt/plugins/$dir/." "$appdir/usr/plugins/$dir/"
        for so in "$appdir/usr/plugins/$dir"/*.so; do
            patchelf --set-rpath '$ORIGIN/../../lib' "$so"
            extra+=(--deploy-deps-only "$so")
        done
    fi
done
"$tools/linuxdeploy-x86_64.AppImage" --appdir "$appdir" "${extra[@]}" \
    --custom-apprun "$here/AppRun" --output appimage
mv -f "$build/$LDAI_OUTPUT" "$here/build/$LDAI_OUTPUT"
sha256sum "$here/build/$LDAI_OUTPUT"
