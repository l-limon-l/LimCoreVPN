#!/usr/bin/env bash
# Packs LimCore as a .deb (Debian, Ubuntu, Mint) and an .rpm (Fedora, openSUSE) from the AppDir
# linux/package.sh leaves behind, so they carry the same Qt as the AppImage:
#   linux/package.sh && linux/packages.sh   →   linux/build/LimCore-<version>-x86_64.{deb,rpm}
# The app goes to /usr/lib/limcore (/usr/bin/limcore links to it), the menu entry and icon to
# /usr/share; the package's scripts set up the service (package/postinstall.sh) and remove it.
# Such a LimCore knows it from share/limcore/package and updates with a new package, not by
# swapping the AppImage. Needs nfpm ($LIMCORE_NFPM, else built once into ~/.limcore-tools/bin).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/.." && pwd)"
version="$(sed -n 's/^project(LimCore VERSION \([0-9.]*\).*/\1/p' "$repo/windows/CMakeLists.txt")"
build="$here/build/Release"
appdir="$build/AppDir"
[[ -x "$appdir/usr/bin/limcore" ]] || { echo "no AppDir at $appdir: run linux/package.sh first" >&2; exit 1; }

nfpm="${LIMCORE_NFPM:-$HOME/.limcore-tools/bin/nfpm}"
if [[ ! -x "$nfpm" ]]; then
    GOBIN="$(dirname "$nfpm")" go install github.com/goreleaser/nfpm/v2/cmd/nfpm@v2.47.0
fi

# Staged on a real Linux file system (a checkout on NTFS shows every file as group-writable).
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
mkdir -p "$stage/lib"
# The AppDir's usr tree as it is (qt.conf and the RPATHs are relative), minus what the system
# entry replaces; owned by root, so 755 for folders and programs, 644 for the rest.
cp -r "$appdir/usr/." "$stage/lib/"
rm -rf "$stage/lib/share/applications" "$stage/lib/share/icons" "$stage/lib/share/metainfo"
find "$stage/lib" -type d -exec chmod 755 {} +
find "$stage/lib" -type f -exec chmod 644 {} +
chmod 755 "$stage/lib/bin/limcore" "$stage/lib/share/limcore/limcore-core" "$stage/lib/share/limcore/ciadpi" "$stage/lib/share/limcore/sing-box" "$stage/lib/share/limcore/tun2proxy-bin"
find "$stage/lib" -type f -name '*.so*' -exec chmod 755 {} +
cp "$here/package/postinstall.sh" "$here/package/preremove.sh" "$here/package/limcore.desktop" "$stage/"
cp "$repo/windows/resources/limcore.png" "$stage/limcore.png"
chmod 755 "$stage/postinstall.sh" "$stage/preremove.sh"
chmod 644 "$stage/limcore.desktop" "$stage/limcore.png"
for kind in deb rpm; do printf '%s\n' "$kind" > "$stage/package-$kind"; chmod 644 "$stage/package-$kind"; done

# Libraries the AppImage takes from the system too (linuxdeploy's exclude list): Debian names
# them by package, RPM by the library itself, which Fedora and openSUSE both provide.
deb_depends=(libc6 libgl1 libegl1 libfontconfig1 libfreetype6 libxkbcommon0 libxkbcommon-x11-0 libdbus-1-3
    libx11-6 libx11-xcb1 libxcb1 libxcb-cursor0 libxcb-icccm4 libxcb-image0 libxcb-keysyms1 libxcb-randr0
    libxcb-render-util0 libxcb-shape0 libxcb-xinerama0 libxcb-xkb1 libxcb-xfixes0
    libwayland-client0 libwayland-cursor0 libwayland-egl1 "pkexec | policykit-1")
rpm_depends=("libGL.so.1()(64bit)" "libEGL.so.1()(64bit)" "libfontconfig.so.1()(64bit)" "libfreetype.so.6()(64bit)"
    "libxkbcommon.so.0()(64bit)" "libxkbcommon-x11.so.0()(64bit)" "libdbus-1.so.3()(64bit)" "libX11.so.6()(64bit)"
    "libX11-xcb.so.1()(64bit)" "libxcb.so.1()(64bit)" "libxcb-cursor.so.0()(64bit)" "libxcb-icccm.so.4()(64bit)"
    "libxcb-image.so.0()(64bit)" "libxcb-keysyms.so.1()(64bit)" "libxcb-randr.so.0()(64bit)"
    "libxcb-render-util.so.0()(64bit)" "libxcb-shape.so.0()(64bit)" "libxcb-xinerama.so.0()(64bit)"
    "libxcb-xkb.so.1()(64bit)" "libxcb-xfixes.so.0()(64bit)" "libwayland-client.so.0()(64bit)"
    "libwayland-cursor.so.0()(64bit)" "libwayland-egl.so.1()(64bit)" "/usr/bin/pkexec")
list() { local item; for item in "$@"; do printf '      - "%s"\n' "$item"; done; }

config="$stage/nfpm.yaml"
cat > "$config" <<EOF
name: limcore
arch: amd64
platform: linux
version: "$version"
release: "1"
section: net
priority: optional
maintainer: "LimCore <231210146+l-limon-l@users.noreply.github.com>"
description: |
  VPN client on Xray-core.
  Subscriptions with full Xray configs, TUN mode through the LimCore service, system proxy.
vendor: LimCore
homepage: https://github.com/l-limon-l/LimCore
license: Proprietary
contents:
  - src: $stage/lib/
    dst: /usr/lib/limcore/
    type: tree
  - src: $stage/package-deb
    dst: /usr/lib/limcore/share/limcore/package
    packager: deb
  - src: $stage/package-rpm
    dst: /usr/lib/limcore/share/limcore/package
    packager: rpm
  - src: /usr/lib/limcore/bin/limcore
    dst: /usr/bin/limcore
    type: symlink
  - src: $stage/limcore.desktop
    dst: /usr/share/applications/limcore.desktop
    file_info: { mode: 0644 }
  - src: $stage/limcore.png
    dst: /usr/share/icons/hicolor/256x256/apps/limcore.png
    file_info: { mode: 0644 }
scripts:
  postinstall: $stage/postinstall.sh
  preremove: $stage/preremove.sh
overrides:
  deb:
    depends:
$(list "${deb_depends[@]}")
  rpm:
    depends:
$(list "${rpm_depends[@]}")
rpm:
  group: Applications/Internet
  summary: VPN client on Xray-core
  compression: xz
deb:
  compression: xz
EOF

for kind in deb rpm; do
    out="$here/build/LimCore-$version-x86_64.$kind"
    rm -f "$out"
    "$nfpm" package --config "$config" --packager "$kind" --target "$out"
    sha256sum "$out"
done
