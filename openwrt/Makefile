# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l

include $(TOPDIR)/rules.mk

PKG_NAME:=luci-app-limcore
PKG_VERSION:=2.5.13
PKG_LICENSE:=GPL-2.0-only
PKG_LICENSE_FILES:=LICENSE
PKG_MAINTAINER:=l_limon_l

LUCI_TITLE:=LimCore, a VPN client for the router
LUCI_URL:=https://limcore.org
LUCI_PKGARCH:=all
LUCI_DEPENDS:=+firewall4 +curl +kmod-nft-tproxy +ucode-mod-digest +ucode-mod-socket

# build/build-ipk.sh reads the version, the title and the three blocks below

define Package/$(PKG_NAME)/conffiles
/etc/config/limcore
/etc/limcore/certs/
/etc/limcore/ruleset/
/etc/limcore/resources/direct_list.txt
/etc/limcore/resources/proxy_list.txt
endef

define Package/$(PKG_NAME)/postinst
[ -n "$${IPKG_INSTROOT}" ] || {
	for script in /etc/uci-defaults/luci-app-limcore /etc/uci-defaults/luci-app-limcore-migration; do
		[ ! -f "$$script" ] || { ( . "$$script" ) && rm -f "$$script"; }
	done

	rm -f /tmp/luci-indexcache*
	rm -rf /tmp/luci-modulecache

	# rpcd reads its methods only at start, and a background child of the
	# installer would be killed together with it
	if command -v setsid >/dev/null; then
		setsid sh -c '( sleep 3; /etc/init.d/rpcd restart ) </dev/null >/dev/null 2>&1 &'
	else
		( trap '' HUP; ( sleep 3; /etc/init.d/rpcd restart ) </dev/null >/dev/null 2>&1 & )
	fi
}
endef

define Package/$(PKG_NAME)/prerm
[ "$${PKG_UPGRADE}" = 1 ] || {
	crontab="$${IPKG_INSTROOT}/etc/crontabs/root"
	if grep -qs '#limcore_appupdate' "$$crontab"; then
		sed -i '/#limcore_appupdate/d' "$$crontab"
		[ -n "$${IPKG_INSTROOT}" ] || /etc/init.d/cron restart
	fi
}
endef

include $(TOPDIR)/feeds/luci/luci.mk

# call BuildPackage - OpenWrt buildroot signature
