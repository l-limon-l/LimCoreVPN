#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# fakeroot sh build-ipk.sh <apk|ipk> [release] [legacy]
#
# Builds luci-app-limcore and its translations into this folder, and the LuCI theme
# (../theme) as luci-theme-limcore. The second argument is only for the callers: the app's
# version is always PKG_VERSION of the Makefile, the theme's that of theme/Makefile.
# With APK_SIGN_KEY the apk packages are signed.
set -eu
umask 022
export LC_ALL=C TZ=UTC

APP=luci-app-limcore
URL=https://limcore.cc
MAINTAINER=l_limon_l

die() { echo "build-ipk.sh: $*" >&2; exit 1; }
usage() { die 'usage: build-ipk.sh <apk|ipk> [release] [legacy]'; }

format=${1:-}
legacy=
[ "${2:-}" != legacy ] || legacy=-legacy
case "${3:-}" in
'') ;;
legacy) legacy=-legacy ;;
*) usage ;;
esac
case "$format$legacy" in
apk) tools='po2lmo apk' ;;
ipk|ipk-legacy) tools='po2lmo ipkg-build' ;;
*) usage ;;
esac

[ "$(id -u)" = 0 ] || die 'run it in fakeroot'
for tool in $tools; do
	command -v "$tool" >/dev/null || die "$tool is missing"
done

out=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
tree=$(dirname "$out")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
trap 'exit 1' HUP INT TERM

if [ -z "${SOURCE_DATE_EPOCH:-}" ]; then
	SOURCE_DATE_EPOCH=$(cd "$tree" && find Makefile LICENSE root htdocs po theme/Makefile theme/htdocs theme/ucode theme/root -type f -printf '%T@\n' |
		sort -n | tail -n 1 | cut -d . -f 1)
fi
export SOURCE_DATE_EPOCH

setting() {
	sed -n "s/^$1:=//p" "$tree/Makefile" | tr -d '\r' | grep . || die "no $1 in the Makefile"
}

block() {
	awk -v start="define Package/\$(PKG_NAME)/$1" '
		{ sub(/\r$/, "") }
		$0 == start { found = 1; next }
		found && $0 == "endef" { exit }
		found { gsub(/\$\$/, "$"); print }
	' "$tree/Makefile" | grep . || die "no $1 block in the Makefile"
}

translate() { # <po folder> <lang> <stage>
	local dir="$3/usr/lib/lua/luci/i18n" po name
	mkdir -p "$dir"
	for po in "$tree/po/$1"/*.po; do
		name=$(basename "$po" .po)
		po2lmo "$po" "$dir/$name.$2.lmo"
		[ -s "$dir/$name.$2.lmo" ] || die "$po has no translations"
	done
}

# Ownership and times, the last step before packing
seal() {
	chown -R 0:0 "$1"
	find "$1" -exec touch -hd "@$SOURCE_DATE_EPOCH" {} +
}

# The scripts follow those of OpenWrt's build system: the defaults of its functions.sh
# and the package's own step
apk_script() { # <package> <default action, shell> <own step, file>
	cat <<-EOF
		#!/bin/sh
		[ "\${IPKG_NO_SCRIPT}" = 1 ] && exit 0
		export root="\${IPKG_INSTROOT}"
		export pkgname="$1"
		if [ -s "\${IPKG_INSTROOT}/lib/functions.sh" ]; then
			. "\${IPKG_INSTROOT}/lib/functions.sh"
			$2
		fi
	EOF
	cat "$3"
	echo 'exit 0'
}

pack_apk() { # <package> <title> <depends> <stage>
	local meta="$4/lib/apk/packages" file
	(cd "$4" && find . -type f,l | sed 's/^\.//' | sort) > "$work/list"
	mkdir -p "$meta"
	mv "$work/list" "$meta/$1.list"
	if [ -s "$work/conffiles" ]; then
		cp "$work/conffiles" "$meta/$1.conffiles"
		while read -r file; do
			echo "$file $(sha256sum < "$4$file" | cut -d ' ' -f 1)"
		done < "$work/conffiles" > "$meta/$1.conffiles_static"
	fi
	apk_script "$1" 'add_group_and_user; default_postinst' "$work/postinst" > "$work/post-install"
	apk_script "$1" 'export PKG_UPGRADE=1; add_group_and_user; default_postinst' "$work/postinst" > "$work/post-upgrade"
	apk_script "$1" 'default_prerm' "$work/prerm" > "$work/pre-deinstall"
	seal "$4"
	apk mkpkg --info "name:$1" --info "version:$version" --info "description:$2" --info arch:noarch \
		--info "license:$license" --info "url:$URL" --info "maintainer:$MAINTAINER" --info "depends:$3" \
		--script "post-install:$work/post-install" --script "post-upgrade:$work/post-upgrade" \
		--script "pre-deinstall:$work/pre-deinstall" ${APK_SIGN_KEY:+--sign-key "$APK_SIGN_KEY"} \
		--files "$4" --output "$out/$1_${version}_all.apk"
}

pack_ipk() { # <package> <title> <depends> <stage>
	local control="$4/CONTROL"
	mkdir "$control"
	# ipkg-build fills in the size
	cat > "$control/control" <<-EOF
		Package: $1
		Version: $version
		Depends: $3
		Section: luci
		Architecture: all
		Installed-Size: 0
		Source: $URL
		Maintainer: $MAINTAINER
		Description: $2
	EOF
	[ ! -s "$work/conffiles" ] || cp "$work/conffiles" "$control/conffiles"
	{
		echo '#!/bin/sh'
		cat "$work/postinst"
	} > "$control/postinst-pkg"
	# default_postinst runs postinst-pkg
	cat > "$control/postinst" <<-'EOF'
		#!/bin/sh
		[ "${IPKG_NO_SCRIPT}" = 1 ] && exit 0
		if [ -s "${IPKG_INSTROOT}/lib/functions.sh" ]; then
			. "${IPKG_INSTROOT}/lib/functions.sh"
			default_postinst "$0" "$@"
		elif [ -f "$0-pkg" ]; then
			. "$0-pkg"
		fi
	EOF
	{
		cat <<-'EOF'
			#!/bin/sh
			[ "${IPKG_NO_SCRIPT}" = 1 ] && exit 0
			if [ -s "${IPKG_INSTROOT}/lib/functions.sh" ]; then
				. "${IPKG_INSTROOT}/lib/functions.sh"
				default_prerm "$0" "$@"
			fi
		EOF
		cat "$work/prerm"
		echo 'exit 0'
	} > "$control/prerm"
	chmod 0755 "$control/postinst" "$control/postinst-pkg" "$control/prerm"
	seal "$4"
	mkdir -p "$work/ipk"
	ipkg-build "$4" "$work/ipk" >/dev/null
	mv "$work/ipk/$1_${version}_all.ipk" "$out/$1_${version}_all$legacy.ipk"
}

version=$(setting PKG_VERSION)
license=$(setting PKG_LICENSE)
title=$(setting LUCI_TITLE)

main=$work/$APP
mkdir -p "$main/www" "$main/usr/share/limcore" "$main/lib/upgrade/keep.d"
cp -R "$tree/root/." "$main"
cp -R "$tree/htdocs/." "$main/www"
cp "$tree/LICENSE" "$main/usr/share/limcore/LICENSE"
printf '%s\n' "$version" > "$main/usr/share/limcore/version"
# Only official builds (signed with LimCore's key, APK_SIGN_KEY) send telemetry: a package built
# from the public source without it reports nothing to LimCore.
[ -n "${APK_SIGN_KEY:-}" ] || sed -i 's|^ENDPOINT=.*|ENDPOINT=""|' "$main/usr/bin/limcore-telemetry"
rm -rf "$main/etc/capabilities"
block conffiles | grep '^/etc/config/' > "$work/conffiles"
block conffiles | grep -v '^/etc/config/' > "$main/lib/upgrade/keep.d/$APP"
block postinst > "$work/postinst"
block prerm > "$work/prerm"
sh "$out/normalize-package-modes.sh" "$main"

# Use the same dependencies as the LuCI build, except for the APK kernel
# module policy and the two ucode modules missing from the 23.05 feeds.
depends=libc
separator=' '
[ "$format" != ipk ] || separator=', '
packages=$(setting LUCI_DEPENDS)
for package in $packages; do
	case "$format$legacy:$package" in
	apk:+kmod-nft-tproxy|ipk-legacy:+ucode-mod-digest|ipk-legacy:+ucode-mod-socket) continue ;;
	esac
	depends="$depends$separator${package#+}"
done
"pack_$format" "$APP" "$title" "$depends" "$main"

# Translations have no settings, uci-defaults or rpcd methods: LuCI's caches are all they touch
: > "$work/conffiles"
echo ':' > "$work/prerm"
cat > "$work/postinst" <<'EOF'
[ -n "${IPKG_INSTROOT}" ] || rm -rf /tmp/luci-indexcache* /tmp/luci-modulecache
EOF

for lang in ru; do
	code=$lang
	name=luci-i18n-limcore-$code
	mkdir "$work/$name"
	translate "$lang" "$code" "$work/$name"
	sh "$out/normalize-package-modes.sh" "$work/$name"
	"pack_$format" "$name" "$title, translation ($code)" "$APP" "$work/$name"
done

# The LuCI theme, versioned on its own (theme/Makefile: PKG_VERSION-rPKG_RELEASE). Its
# uci-defaults step makes it LuCI's theme on the first install; default_postinst runs it.
theme=$tree/theme
version=$(sed -n 's/^PKG_VERSION:=//p' "$theme/Makefile" | tr -d '\r')-r$(sed -n 's/^PKG_RELEASE:=//p' "$theme/Makefile" | tr -d '\r')
license=$(sed -n 's/^PKG_LICENSE:=//p' "$theme/Makefile" | tr -d '\r')
[ "$version" != -r ] && [ -n "$license" ] || die 'no version in theme/Makefile'
name=luci-theme-limcore
stage=$work/$name
mkdir -p "$stage/www" "$stage/usr/share/ucode/luci" "$stage/usr/share/doc/$name"
cp -R "$theme/htdocs/." "$stage/www"
cp -R "$theme/ucode/." "$stage/usr/share/ucode/luci"
cp -R "$theme/root/." "$stage"
cp "$theme/LICENSE" "$stage/usr/share/doc/$name/LICENSE"
: > "$work/conffiles"
sh "$out/normalize-package-modes.sh" "$stage"
"pack_$format" "$name" 'LimCore theme for LuCI' 'luci-base' "$stage"
