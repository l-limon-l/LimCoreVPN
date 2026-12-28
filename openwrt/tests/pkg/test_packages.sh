#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# Builds the packages of a fixture tree with the real tools and compares them with a table,
# then installs, upgrades and removes them in a root of its own (as root, with busybox).
set -u
base=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
scratch=$(mktemp -d /tmp/limcore-packages.XXXXXX)
trap 'rm -rf "$scratch"' EXIT
trap 'exit 1' HUP INT TERM
unset SOURCE_DATE_EPOCH APK_SIGN_KEY
export LC_ALL=C
passed=0 failed=0
fakeroot=fakeroot
[ -z "${FAKEROOTKEY:-}" ] || fakeroot=

check() { # <name> <got> <want>
	if [ "$2" = "$3" ]; then
		passed=$((passed + 1))
	else
		failed=$((failed + 1))
		printf 'FAIL %s\n' "$1"
		printf '%s\n' "$3" > "$scratch/want"
		printf '%s\n' "$2" | diff -u "$scratch/want" - | sed 1,2d
	fi
}

ok() { # <name> <command…>
	local name=$1
	shift
	"$@" > "$scratch/out" 2>&1
	check "$name" "$? $([ $? = 0 ] || cat "$scratch/out")" '0 '
}

refuses() { # <name> <command…>
	local name=$1
	shift
	"$@" > "$scratch/out" 2>&1 && check "$name" 'went through' 'an error' || check "$name" '' ''
}

put() { # <file> [text]
	mkdir -p "$(dirname "$1")"
	printf '%s\n' "${2:-fixture}" > "$1"
}

# --- The fixture: the files of this module and stand-ins for the others

make_tree() { # <folder> <version>
	local tree=$1 lang file
	(
		umask 077
		mkdir -p "$tree/build"
		sed "s/^PKG_VERSION:=.*/PKG_VERSION:=$2/" "$base/Makefile" > "$tree/Makefile"
		cp "$base/LICENSE" "$tree/"
		cp "$base/build/build-ipk.sh" "$base/build/normalize-package-modes.sh" "$tree/build/"
		for file in etc/config/limcore usr/share/limcore/limcore.default \
			etc/limcore/scripts/config_page.uc etc/limcore/scripts/migrate_config.uc etc/limcore/scripts/firewall_includes.sh \
			etc/uci-defaults/luci-app-limcore etc/uci-defaults/luci-app-limcore-migration \
			usr/share/luci/menu.d/luci-app-limcore.json usr/share/rpcd/acl.d/luci-app-limcore.json; do
			mkdir -p "$tree/root/$(dirname $file)"
			cp "$base/root/$file" "$tree/root/$file"
		done
		for file in limcore limcore-netpause; do
			put "$tree/root/etc/init.d/$file" "#!/bin/sh
echo \"$file \$1\" >> /trace"
		done
		put "$tree/root/usr/bin/limcore-update"
		put "$tree/root/usr/bin/limcore-telemetry" 'ENDPOINT=""'
		# The builder also produces an independently versioned theme.
		put "$tree/theme/Makefile" 'PKG_VERSION:=1.0.0
PKG_RELEASE:=1
PKG_LICENSE:=GPL-2.0-only'
		put "$tree/theme/LICENSE"
		put "$tree/theme/htdocs/luci-static/limcore/main.css"
		put "$tree/theme/ucode/template/themes/limcore/header.ut"
		put "$tree/theme/root/etc/uci-defaults/luci-theme-limcore"
		put "$tree/root/usr/share/limcore/scripts/core_mgmt.uc"
		put "$tree/root/usr/share/rpcd/ucode/luci.limcore"
		put "$tree/root/etc/limcore/certs/README"
		put "$tree/root/etc/capabilities/limcore.json" '{}'
		put "$tree/htdocs/luci-static/resources/limcore.js" "version $2"
		put "$tree/htdocs/luci-static/resources/view/limcore/status.js"
		ln -s status.js "$tree/htdocs/luci-static/resources/view/limcore/link.js"
		put "$tree/po/templates/limcore.pot"
		for lang in ru; do
			mkdir -p "$tree/po/$lang"
			cat > "$tree/po/$lang/limcore.po" <<-EOF
				msgid ""
				msgstr "Content-Type: text/plain; charset=UTF-8\n"

				msgid "Nodes"
				msgstr "$lang"
			EOF
		done
	)
}

build() { # <tree> <arguments…>
	local tree=$1
	shift
	(cd "$tree/build" && $fakeroot sh build-ipk.sh "$@")
}

tree=$scratch/tree
make_tree "$tree" 1.0.0
for arguments in apk 'ipk release' 'ipk release legacy'; do
	ok "build $arguments" build "$tree" $arguments
done

check 'packages' "$(cd "$tree/build" && ls | grep -v '\.sh$')" "$(for name in luci-app-limcore luci-i18n-limcore-ru; do
	printf '%s\n' "${name}_1.0.0_all-legacy.ipk" "${name}_1.0.0_all.apk" "${name}_1.0.0_all.ipk"
done
printf '%s\n' luci-theme-limcore_1.0.0-r1_all-legacy.ipk luci-theme-limcore_1.0.0-r1_all.apk luci-theme-limcore_1.0.0-r1_all.ipk)"
check 'no leftovers' "$(find "$tree" -name 'IPKG_BUILD*' -o -name CONTROL)" ''

# --- File lists, owners and modes

FILES='600 etc/config/limcore
755 etc/init.d/limcore
755 etc/init.d/limcore-netpause
644 etc/limcore/certs/README
755 etc/limcore/scripts/config_page.uc
755 etc/limcore/scripts/firewall_includes.sh
755 etc/limcore/scripts/migrate_config.uc
755 etc/uci-defaults/luci-app-limcore
755 etc/uci-defaults/luci-app-limcore-migration
644 lib/upgrade/keep.d/luci-app-limcore
755 usr/bin/limcore-telemetry
755 usr/bin/limcore-update
644 usr/share/limcore/LICENSE
644 usr/share/limcore/limcore.default
755 usr/share/limcore/scripts/core_mgmt.uc
644 usr/share/limcore/version
644 usr/share/luci/menu.d/luci-app-limcore.json
644 usr/share/rpcd/acl.d/luci-app-limcore.json
755 usr/share/rpcd/ucode/luci.limcore
644 www/luci-static/resources/limcore.js
777 www/luci-static/resources/view/limcore/link.js
644 www/luci-static/resources/view/limcore/status.js'

APK_META='644 lib/apk/packages/luci-app-limcore.conffiles
644 lib/apk/packages/luci-app-limcore.conffiles_static
644 lib/apk/packages/luci-app-limcore.list'

unpack_ipk() { # <ipk> <folder>
	mkdir -p "$2/control" "$2/data"
	tar xzOf "$1" ./control.tar.gz | tar xzpf - -C "$2/control"
	tar xzOf "$1" ./data.tar.gz | tar xzpf - -C "$2/data"
}

unpack_apk() { # <apk> <folder>
	mkdir -p "$2"
	apk extract --allow-untrusted --destination "$2" "$1" > /dev/null
}

modes() { (cd "$1" && find . -type f,l -printf '%m %P\n' | sort -k 2); }
folders() { (cd "$1" && find . -mindepth 1 -type d ! -perm 755 -printf '%m %P\n' | sort -k 2); }
owners() { tar xzOf "$1" ./data.tar.gz | tar tvzf - --numeric-owner | awk '{ print $2 }' | sort -u; }
sorted() { printf '%s\n' "$@" | sort -k 2; }

apk=$tree/build/luci-app-limcore_1.0.0_all.apk
unpack_apk "$apk" "$scratch/apk"
check 'offline version' "$(cat "$scratch/apk/usr/share/limcore/version")" '1.0.0'
check 'apk files' "$(modes "$scratch/apk")" "$(sorted "$FILES" "$APK_META")"
check 'apk folders' "$(folders "$scratch/apk")" '700 etc/limcore/certs'
check 'apk owners' "$(apk adbdump "$apk" | grep -E '^ *(user|group):' | tr -d ' ' | sort -u | tr '\n' ' ')" 'group:root user:root '
meta=$scratch/apk/lib/apk/packages/luci-app-limcore
check 'apk list' "$(cat $meta.list)" "$(printf '%s\n' "$FILES" | sed 's/^[0-9]* /\//' | sort)"
check 'apk conffiles' "$(cat $meta.conffiles)" /etc/config/limcore
check 'apk conffiles_static' "$(cat $meta.conffiles_static)" "/etc/config/limcore $(sha256sum < "$base/root/etc/config/limcore" | cut -d ' ' -f 1)"
check 'apk info' "$(apk adbdump "$apk" | sed -n '/^info:/,/^paths:/p' | grep -v 'hashes:\|installed-size:\|paths:\|license:')" "info:
  name: luci-app-limcore
  version: 1.0.0
  description: LimCore, a VPN client for the router
  arch: noarch
  maintainer: l_limon_l
  url: https://limcore.cc
  depends: # 5 items
    - curl
    - firewall4
    - libc
    - ucode-mod-digest
    - ucode-mod-socket"
check 'apk scripts' "$(apk adbdump "$apk" | sed -n '/^scripts:/,$s/^  \([a-z-]*\):.*/\1/p' | sort)" "$(printf 'post-install\npost-upgrade\npre-deinstall')"
check 'conffile kept as it is' "$(cmp "$scratch/apk/etc/config/limcore" "$base/root/etc/config/limcore" 2>&1)" ''
check 'licence' "$(cmp "$scratch/apk/usr/share/limcore/LICENSE" "$base/LICENSE" 2>&1)" ''

for kind in '' -legacy; do
	ipk=$tree/build/luci-app-limcore_1.0.0_all$kind.ipk
	at=$scratch/ipk$kind
	unpack_ipk "$ipk" "$at"
	check "ipk$kind files" "$(modes "$at/data")" "$FILES"
	check "ipk$kind folders" "$(folders "$at/data")" '700 etc/limcore/certs'
	check "ipk$kind owners" "$(owners "$ipk")" 0/0
	check "ipk$kind control files" "$(modes "$at/control")" '644 conffiles
644 control
755 postinst
755 postinst-pkg
755 prerm'
	check "ipk$kind conffiles" "$(cat "$at/control/conffiles")" /etc/config/limcore
	extra=', ucode-mod-digest, ucode-mod-socket'
	[ -z "$kind" ] || extra=
	check "ipk$kind control" "$(sed 's/^\(Installed-Size: \)[1-9][0-9]*$/\1N/' "$at/control/control")" "Package: luci-app-limcore
Version: 1.0.0
Depends: libc, firewall4, curl, kmod-nft-tproxy$extra
Section: luci
Architecture: all
Installed-Size: N
Source: https://limcore.cc
Maintainer: l_limon_l
Description: LimCore, a VPN client for the router"
done
check 'keep.d' "$(cat "$scratch/ipk/data/lib/upgrade/keep.d/luci-app-limcore")" '/etc/limcore/certs/
/etc/limcore/ruleset/
/etc/limcore/resources/direct_list.txt
/etc/limcore/resources/proxy_list.txt'

for lang in ru; do
	name=luci-i18n-limcore-$lang
	po2lmo "$tree/po/$lang/limcore.po" "$scratch/lmo"
	unpack_apk "$tree/build/${name}_1.0.0_all.apk" "$scratch/$lang-apk"
	check "$lang apk files" "$(modes "$scratch/$lang-apk")" "644 lib/apk/packages/$name.list
644 usr/lib/lua/luci/i18n/limcore.$lang.lmo"
	check "$lang apk depends" "$(apk adbdump "$tree/build/${name}_1.0.0_all.apk" | sed -n '/depends:/,/^paths/p' | grep -- '-')" '    - luci-app-limcore'
	for kind in '' -legacy; do
		at=$scratch/$lang-ipk$kind
		unpack_ipk "$tree/build/${name}_1.0.0_all$kind.ipk" "$at"
		check "$lang ipk$kind files" "$(modes "$at/data")" "644 usr/lib/lua/luci/i18n/limcore.$lang.lmo"
		check "$lang ipk$kind control files" "$(ls "$at/control" | tr '\n' ' ')" 'control postinst postinst-pkg prerm '
		check "$lang ipk$kind control" "$(grep '^Package\|^Version\|^Depends' "$at/control/control")" "Package: $name
Version: 1.0.0
Depends: luci-app-limcore"
		check "$lang ipk$kind translation" "$(cmp "$scratch/lmo" "$at/data/usr/lib/lua/luci/i18n/limcore.$lang.lmo" 2>&1)" ''
	done
done

for file in "$scratch"/ipk*/control/p* "$scratch"/*-ipk*/control/p*; do
	ok "syntax of ${file#"$scratch"/}" sh -n "$file"
done

# --- The same tree twice

sums() { (cd "$1/build" && sha256sum *.apk *.ipk); }
rebuild() {
	rm -f "$1"/build/*.apk "$1"/build/*.ipk
	build "$1" apk > /dev/null && build "$1" ipk release > /dev/null && build "$1" ipk release legacy > /dev/null
}
first=$(sums "$tree")
sleep 1
rebuild "$tree"
check 'the same build twice' "$(sums "$tree")" "$first"

export SOURCE_DATE_EPOCH=1700000000
rebuild "$tree"
make_tree "$scratch/copy" 1.0.0
find "$scratch/copy" -exec touch -hd @1600000000 {} +
rebuild "$scratch/copy"
check 'SOURCE_DATE_EPOCH' "$(sums "$scratch/copy")" "$(sums "$tree")"
check 'times' "$(apk adbdump "$apk" | grep mtime: | sort -u | tr -d ' ')" mtime:1700000000
unset SOURCE_DATE_EPOCH

# --- Signing and wrong calls

mkdir "$scratch/keys"
openssl ecparam -name prime256v1 -genkey -noout -out "$scratch/key" 2> /dev/null
openssl ec -in "$scratch/key" -pubout -out "$scratch/keys/test.pem" 2> /dev/null
refuses 'unsigned package' apk verify --keys-dir "$scratch/keys" "$apk"
APK_SIGN_KEY=$scratch/key build "$tree" apk > /dev/null
ok 'signed packages' apk verify --keys-dir "$scratch/keys" "$tree"/build/*.apk
build "$tree" apk > /dev/null

refuses 'no format' build "$tree"
refuses 'unknown format' build "$tree" deb
refuses 'legacy apk' build "$tree" apk release legacy
refuses 'unknown kind' build "$tree" ipk release lagacy
refuses 'no version' sh -c "sed -i.bak /^PKG_VERSION/d '$scratch/copy/Makefile'; cd '$scratch/copy/build' && $fakeroot sh build-ipk.sh apk"
mv "$scratch/copy/Makefile.bak" "$scratch/copy/Makefile"
refuses 'missing translation' sh -c "rm -r '$scratch/copy/po/ru'; cd '$scratch/copy/build' && $fakeroot sh build-ipk.sh apk"

# --- Installation in a root of its own

busybox=$(command -v busybox)
if [ "$(id -u)" != 0 ] || [ -n "${FAKEROOTKEY:-}" ] || [ -z "$busybox" ] || ldd "$busybox" > /dev/null 2>&1; then
	echo 'SKIP: installation needs real root and a static busybox'
	echo "test_packages: $passed passed, $failed failed"
	[ "$failed" = 0 ]
	exit
fi

# A root with stand-ins that write down what is called
make_root() { # <folder> <functions: 1 = with /lib/functions.sh>
	local root=$1 applet
	mkdir -p "$root/bin" "$root/dev" "$root/proc" "$root/tmp/luci-modulecache" "$root/etc/init.d" "$root/etc/crontabs" "$root/lib" "$root/etc/uci-defaults"
	cp "$busybox" "$root/bin/busybox"
	for applet in $("$busybox" --list | grep -vx busybox); do
		ln -sf busybox "$root/bin/$applet"
	done
	mknod -m 666 "$root/dev/null" c 1 3
	: > "$root/trace"
	put "$root/bin/uci" '#!/bin/sh
[ "$2 $3" != "get limcore.config.hwid" ] || echo id'
	put "$root/bin/ucode" '#!/bin/sh
echo "ucode $*" >> /trace'
	for applet in rpcd cron; do
		put "$root/etc/init.d/$applet" "#!/bin/sh
echo \"$applet \$1\" >> /trace"
	done
	[ "$2" = 0 ] || put "$root/lib/functions.sh" 'add_group_and_user() { echo "add_group_and_user $pkgname" >> /trace; }
default_postinst() {
	echo "default_postinst ${pkgname:-$(basename $1)} upgrade=$PKG_UPGRADE" >> /trace
	[ -z "$1" ] || ( . "$1-pkg" )
}
default_prerm() { echo "default_prerm ${pkgname:-$(basename $1)}" >> /trace; }'
	chmod 755 "$root"/bin/uci "$root"/bin/ucode "$root"/etc/init.d/*
	printf '%s\n' '1 1 * * * keep' '2 2 * * * x #limcore_appupdate' > "$root/etc/crontabs/root"
	echo cache > "$root/tmp/luci-indexcache.1.json"
}

trace() { # what was called since the last time, after the delayed restart
	sleep "${2:-0}"
	cat "$1/trace"
	: > "$1/trace"
}

caches() { (cd "$1/tmp" && ls -d luci-* 2> /dev/null); }

in_root() { apk --root "$root" --no-network --allow-untrusted --arch noarch --repositories-file /dev/null --no-interactive "$@"; }

root=$scratch/apk-root
make_root "$root" 1
in_root --initdb add > /dev/null 2>&1
for name in libc curl firewall4 ucode-mod-digest ucode-mod-socket; do
	apk mkpkg --info "name:$name" --info version:1 --info arch:noarch --output "$scratch/$name.apk"
done
in_root add "$scratch/libc.apk" "$scratch/curl.apk" "$scratch/firewall4.apk" "$scratch/ucode-mod-digest.apk" > /dev/null
refuses 'apk requires the TCP ping module' in_root add "$apk"
in_root add "$scratch/ucode-mod-socket.apk" > /dev/null
before=$(cd "$root" && find . -path ./lib/apk -prune -o -print | sort)

ok 'apk add' in_root add "$apk"
check 'apk add: at once' "$(trace "$root")" 'add_group_and_user luci-app-limcore
default_postinst luci-app-limcore upgrade=
limcore-netpause enable
limcore-netpause start
ucode /etc/limcore/scripts/migrate_config.uc'
check 'apk add: rpcd' "$(trace "$root" 4)" 'rpcd restart'
check 'apk add: caches' "$(caches "$root")" ''
check 'apk add: uci-defaults ran' "$(ls "$root/etc/uci-defaults")" ''
check 'apk add: conffile' "$(stat -c %a "$root/etc/config/limcore")" 600
ok 'apk add ru' in_root add "$tree/build/luci-i18n-limcore-ru_1.0.0_all.apk"
check 'apk add ru: calls' "$(trace "$root" 4)" 'add_group_and_user luci-i18n-limcore-ru
default_postinst luci-i18n-limcore-ru upgrade='

make_tree "$scratch/next" 1.0.1
rm "$scratch/next/root/usr/bin/limcore-update"
put "$scratch/next/root/usr/bin/limcore-new"
echo '# new default' >> "$scratch/next/root/etc/config/limcore"
build "$scratch/next" apk > /dev/null
echo '# settings of the user' >> "$root/etc/config/limcore"
mkdir -p "$root/tmp/luci-modulecache"
ok 'apk upgrade' in_root add "$scratch/next/build/luci-app-limcore_1.0.1_all.apk"
check 'apk upgrade: calls' "$(trace "$root" 4)" 'add_group_and_user luci-app-limcore
default_postinst luci-app-limcore upgrade=1
limcore-netpause enable
limcore-netpause start
ucode /etc/limcore/scripts/migrate_config.uc
rpcd restart'
check 'apk upgrade: caches' "$(caches "$root")" ''
check 'apk upgrade: conffile kept' "$(tail -n 1 "$root/etc/config/limcore")" '# settings of the user'
check 'apk upgrade: files' "$(ls "$root/usr/bin")" 'limcore-new
limcore-telemetry'
check 'apk upgrade: the crontab' "$(grep -c limcore_appupdate "$root/etc/crontabs/root")" 1
check 'apk upgrade: web files' "$(cat "$root/www/luci-static/resources/limcore.js")" 'version 1.0.1'

ok 'apk del' in_root del luci-i18n-limcore-ru luci-app-limcore
check 'apk del: calls' "$(trace "$root")" 'default_prerm luci-i18n-limcore-ru
default_prerm luci-app-limcore
cron restart'
check 'apk del: the crontab' "$(cat "$root/etc/crontabs/root")" '1 1 * * * keep'
check 'apk del: leftovers' "$(cd "$root" && find . -path ./lib/apk -prune -o -path ./tmp -prune -o -print | sort | comm -13 "$(printf '%s\n' "$before" > "$scratch/before"; echo "$scratch/before")" -)" './etc/config
./etc/config/limcore'
check 'apk del: own files' "$(cd "$root" && ls lib/apk/packages 2> /dev/null)" ''

# Without functions.sh the package's own step still runs
root=$scratch/bare-root
make_root "$root" 0
in_root --initdb add > /dev/null 2>&1
ok 'apk add without functions.sh' in_root add "$scratch/libc.apk" "$scratch/curl.apk" "$scratch/firewall4.apk" "$scratch/ucode-mod-digest.apk" "$scratch/ucode-mod-socket.apk" "$apk"
check 'apk add without functions.sh: calls' "$(trace "$root" 4)" 'limcore-netpause enable
limcore-netpause start
ucode /etc/limcore/scripts/migrate_config.uc
rpcd restart'

# --- ipk: opkg if there is one, else its steps by hand

install_ipk() { # <root>
	cp -R "$scratch/ipk/data/." "$1/"
	mkdir -p "$1/usr/lib/opkg/info"
	for file in postinst postinst-pkg prerm; do
		cp "$scratch/ipk/control/$file" "$1/usr/lib/opkg/info/luci-app-limcore.$file"
	done
}

INFO=/usr/lib/opkg/info/luci-app-limcore
for functions in 1 0; do
	root=$scratch/ipk-root-$functions
	make_root "$root" $functions
	install_ipk "$root"
	ok "ipk postinst, functions $functions" chroot "$root" $INFO.postinst configure
	check "ipk postinst, functions $functions: calls" "$(trace "$root" 4)" "$([ $functions = 0 ] || echo 'default_postinst luci-app-limcore.postinst upgrade='
echo 'limcore-netpause enable
limcore-netpause start
ucode /etc/limcore/scripts/migrate_config.uc
rpcd restart')"
	check "ipk postinst, functions $functions: caches" "$(caches "$root")" ''
	ok "ipk prerm of an upgrade, functions $functions" chroot "$root" env PKG_UPGRADE=1 $INFO.prerm upgrade
	check "ipk upgrade, functions $functions: the crontab" "$(grep -c limcore_appupdate "$root/etc/crontabs/root")" 1
	trace "$root" > /dev/null
	ok "ipk prerm, functions $functions" chroot "$root" $INFO.prerm remove
	check "ipk prerm, functions $functions: the crontab" "$(cat "$root/etc/crontabs/root")" '1 1 * * * keep'
done

# The restart outlives the installer: KILL its group, or only HUP where there is no setsid
for signal in KILL HUP; do
	root=$scratch/ipk-root-$signal
	make_root "$root" 1
	install_ipk "$root"
	# Not by removing the link: this busybox shell finds its applets without one
	[ $signal = KILL ] || sed -i 's/command -v setsid/false/' "$root$INFO.postinst-pkg"
	setsid chroot "$root" $INFO.postinst configure &
	group=$!
	wait $group
	kill -s $signal -- -$group 2> /dev/null
	check "rpcd after $signal" "$(trace "$root" 4 | tail -n 1)" 'rpcd restart'
done

# Image builder: nothing of the host is touched
root=$scratch/image
make_root "$root" 1
install_ipk "$root"
sed -i 's#/trace#/dev/null#g' "$root/lib/functions.sh"
ok 'image: postinst' env IPKG_INSTROOT="$root" sh "$root$INFO.postinst" configure
sleep 4
check 'image: uci-defaults stay' "$(ls "$root/etc/uci-defaults" | wc -l)" 2
check 'image: caches stay' "$(caches "$root" | wc -l)" 2
check 'image: calls' "$(cat "$root/trace")" ''
ok 'image: prerm' env IPKG_INSTROOT="$root" sh "$root$INFO.prerm" remove
check 'image: the crontab' "$(cat "$root/etc/crontabs/root")" '1 1 * * * keep'

if command -v opkg > /dev/null; then
	root=$scratch/opkg-root
	make_root "$root" 1
	mkdir -p "$root/usr/lib/opkg" "$root/var/lock"
	printf 'dest root /\narch all 1\n' > "$scratch/opkg.conf"
	in_opkg() { opkg -f "$scratch/opkg.conf" --offline-root "$root" --nodeps "$@"; }
	ok 'opkg install' in_opkg install "$tree/build/luci-app-limcore_1.0.0_all.ipk"
	echo '# settings of the user' >> "$root/etc/config/limcore"
	build "$scratch/next" ipk > /dev/null
	ok 'opkg upgrade' in_opkg install "$scratch/next/build/luci-app-limcore_1.0.1_all.ipk"
	check 'opkg upgrade: conffile kept' "$(tail -n 1 "$root/etc/config/limcore")" '# settings of the user'
	ok 'opkg remove' in_opkg remove luci-app-limcore
	check 'opkg remove: leftovers' "$(find "$root/www" "$root/usr/share" "$root/usr/bin" -type f 2> /dev/null)" ''
else
	echo 'SKIP: no opkg, the ipk scripts were run by hand'
fi

echo "test_packages: $passed passed, $failed failed"
[ "$failed" = 0 ]
