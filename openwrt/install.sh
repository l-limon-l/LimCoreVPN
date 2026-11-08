#!/bin/sh
# Установщик LimCore для OpenWrt (в одном скрипте: APK / opkg / 23.05 legacy)
# https://limcore.org/updates/openwrt/
#
# Вручную ставится только LuCI-приложение, а ядро, ByeDPI и Zapret
# устанавливаются через собственный бэкенд приложения (core_mgmt.uc + rpcd-объект
# luci.limcore) — поэтому определение архитектуры, проверка места на флеше
# и выбор сборки ядра работают той же проверенной логикой, что и графический интерфейс.
#
# Установка (одной строкой — ввод читается из /dev/tty, пайп остаётся интерактивным):
#   wget -qO- https://limcore.org/updates/openwrt/install.sh | sh
# Либо в два шага:
#   wget -O /tmp/install.sh https://limcore.org/updates/openwrt/install.sh
#   sh /tmp/install.sh
#
# Ядро без вопросов: --core=full (полное, с GitHub), --core=lite (лёгкое, с limcore.org),
# --core=none (не ставить); то же переменной CORE=full|lite|none.
# Полное ядро скачивается из релизов на GitHub; при заблокированном GitHub можно указать зеркало:
#   GH_MIRROR=https://my.mirror sh install.sh
# (зеркало также пишется в uci, чтобы делегированные загрузки тоже его использовали).
# Внимание: `sh <(wget -O- ...)` на OpenWrt НЕ работает — в busybox ash нет
# process substitution; используйте форму с пайпом выше.

AUTO=0
for arg in "$@"; do
	case "$arg" in
		--auto|-y|--update|-u) AUTO=1 ;;
		--core=*) CORE="${arg#--core=}" ;;
	esac
done
if [ -n "$AUTO_UPDATE" ] || [ -n "$NONINTERACTIVE" ]; then AUTO=1; fi
case "$CORE" in full|lite|none|"") ;; *) CORE="" ;; esac

# --- Вывод. Цвета и спиннер — только в терминале: в журнале обновления из LuCI
#     (limcore-update) управляющие коды выглядели мусором.
if [ -t 1 ]; then TTY=1; else TTY=0; fi
if [ "$TTY" = 1 ]; then
	G='\033[0;32m'; R='\033[0;31m'; Y='\033[0;33m'; C='\033[0;36m'; B='\033[1m'; D='\033[2m'; N='\033[0m'
else
	G=''; R=''; Y=''; C=''; B=''; D=''; N=''
fi
RULE='━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━'
ok()   { printf "${G}  ✓ %b${N}\n" "$1"; }
info() { printf "${C}  · %b${N}\n" "$1"; }
warn() { printf "${Y}  ! %b${N}\n" "$1"; }
die()  { printf "${R}  ✗ %b${N}\n" "$1"; exit 1; }
note() { printf "${D}    %b${N}\n" "$1"; }
STEPS=5
step() { # step <номер> <название>: заголовок шага с полоской хода установки
	bar=""; i=1
	while [ "$i" -le "$STEPS" ]; do
		if [ "$i" -le "$1" ]; then bar="$bar■"; else bar="$bar□"; fi
		i=$((i + 1))
	done
	printf "\n${B}${C}%s  %s/%s  %s${N}\n" "$bar" "$1" "$STEPS" "$2"
}
# Вопрос. Ответ — на своей строке: набранный после длинного цветного вопроса на кириллице,
# он затирал конец вопроса в некоторых терминалах (в том числе в Windows).
ask() {
	if [ "$AUTO" = 1 ]; then
		REPLY=""
		return 0
	fi
	printf "${B}  ? %s${N}\n  ${C}›${N} " "$1"
	read -r REPLY </dev/tty 2>/dev/null || REPLY=""
}
is_yes() { case "$1" in y|Y|yes|YES|да|Да|д|Д) return 0;; *) return 1;; esac; }
is_no()  { case "$1" in n|N|no|NO|нет|Нет|н|Н) return 0;; *) return 1;; esac; }

# Долгая команда со спиннером: spin <что делаем> <команда…>. Вывод команды — в $SPIN_OUT,
# код возврата — в $SPIN_RC. busybox sleep не знает дробей, поэтому кадр раз в секунду
# и рядом — сколько секунд уже идёт.
spin() {
	msg=$1; shift
	of="/tmp/limcore-install.$$.out"
	"$@" >"$of" 2>&1 &
	sp=$!
	if [ "$TTY" = 1 ]; then
		t0=$(date +%s); fi_=0
		while kill -0 "$sp" 2>/dev/null; do
			fr=$(printf '%s' '⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏' | cut -b$((fi_ * 3 + 1))-$((fi_ * 3 + 3)))
			printf "\r  ${C}%s${N} %s ${D}%sс${N}\033[K" "$fr" "$msg" "$(( $(date +%s) - t0 ))"
			fi_=$(( (fi_ + 1) % 10 ))
			sleep 1
		done
		printf '\r\033[K'
	else
		printf '  · %s…\n' "$msg"
	fi
	wait "$sp"; SPIN_RC=$?
	SPIN_OUT=$(cat "$of" 2>/dev/null); rm -f "$of"
	return $SPIN_RC
}
# Хвост вывода упавшей команды — чтобы было видно, что именно сломалось.
show_tail() { printf '%s\n' "$1" | tail -5 | sed "s/^/    /"; }

# --- Разбор JSON (на устройстве нет jq): достать строковое поле / проверить result:true
jget()  { printf '%s\n' "$1" | sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\"\([^\"]*\)\".*/\1/p" | head -1; }
jtrue() { printf '%s'   "$1" | grep -qE "\"result\"[[:space:]]*:[[:space:]]*true"; }
jerr()  { printf '%s\n' "$1" | grep -qE "\"error\""; }
jfalse(){ printf '%s'   "$1" | grep -qE "\"$2\"[[:space:]]*:[[:space:]]*false"; }
jnum()  { printf '%s\n' "$1" | sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p" | head -1; }
mb()    { echo $(( ($1 + 1023) / 1024 )); }

# --- Загрузка «сначала источник, при сбое — зеркало» для Zapret и ByeDPI. dl <url> <файл>
dl() {
	wget -qO "$2" --timeout=20 "$1" 2>/dev/null && [ -s "$2" ] && return 0
	if [ -n "$GH_MIRROR" ]; then
		m=$(echo "$1" | sed "s#https://github.com#${GH_MIRROR%/}#")
		wget -qO "$2" --timeout=20 "$m" 2>/dev/null && [ -s "$2" ] && return 0
	fi
	return 1
}

# --- Файлы релиза: update.json (версия, пути, размеры, SHA-256) и пакеты в packages/,
#     только с сайта (на GitHub новых версий нет); при сбое — ещё одна попытка. repo_dl <путь> <файл>
SITE_BASE="https://limcore.org/updates/openwrt"
repo_dl() {
	wget -qO "$2" --timeout=20 "$SITE_BASE/$1" 2>/dev/null && [ -s "$2" ] && return 0
	sleep 3
	wget -qO "$2" --timeout=20 "$SITE_BASE/$1" 2>/dev/null && [ -s "$2" ] && return 0
	return 1
}
# Поле манифеста: mf <путь jsonfilter>, например mf @.packages.apk.file
mf() { jsonfilter -i /tmp/limcore-update.json -e "$1" 2>/dev/null; }
# Скачать пакет из манифеста и сверить размер и SHA-256. pkg_dl <ключ> <файл>,
# ключ — путь до {file,size,sha256}: packages.apk, i18n.ru.ipk_legacy…
pkg_dl() {
	PF=$(mf "@.$1.file"); PS=$(mf "@.$1.size"); PH=$(mf "@.$1.sha256")
	[ -n "$PF" ] || return 1
	repo_dl "$PF" "$2" || return 1
	if [ -n "$PS" ] && [ "$(wc -c < "$2" | tr -d ' ')" != "$PS" ]; then
		warn "$PF: размер не совпал, файл повреждён."; rm -f "$2"; return 1
	fi
	if [ -n "$PH" ] && command -v sha256sum >/dev/null 2>&1 &&
	   [ "$(sha256sum "$2" | cut -d' ' -f1)" != "$PH" ]; then
		warn "$PF: SHA-256 не совпал, файл повреждён."; rm -f "$2"; return 1
	fi
	return 0
}

# ---------------------------------------------------------------- 0. окружение
[ "$(id -u)" = 0 ] || die "Запустите от root."
[ -r /etc/openwrt_release ] || die "Это не OpenWrt (нет /etc/openwrt_release)."
. /etc/openwrt_release 2>/dev/null
ARCH="$DISTRIB_ARCH"; VER="$DISTRIB_RELEASE"
[ -n "$ARCH" ] || die "Не удалось определить архитектуру пакетов (DISTRIB_ARCH)."
if   command -v apk  >/dev/null 2>&1; then PM=apk;  EXT=apk
elif command -v opkg >/dev/null 2>&1; then PM=opkg; EXT=ipk
else die "Не найден поддерживаемый менеджер пакетов (apk/opkg)."; fi
case "$VER" in
	23.05*)              LEGACY=1 ;;
	24.10*|25.*|*SNAPSHOT*) LEGACY=0 ;;
	22.*|21.*|19.*)      die "OpenWrt $VER слишком старая — нужна 23.05 или новее." ;;
	*)                   LEGACY=0; VER_UNTESTED=1 ;;
esac
MODEL=$(cat /tmp/sysinfo/model 2>/dev/null)
RAM_MB=$(( $(sed -n 's/^MemTotal:[[:space:]]*\([0-9]*\).*/\1/p' /proc/meminfo) / 1024 ))
FLASH_FREE_KB=$(df -k /overlay 2>/dev/null | awk 'NR==2{print $4}')
[ -n "$FLASH_FREE_KB" ] || FLASH_FREE_KB=$(df -k / 2>/dev/null | awk 'NR==2{print $4}')

printf "\n${C}%s${N}\n" "$RULE"
printf "${B}  LimCore${N} ${D}·${N} установка на OpenWrt\n"
printf "${C}%s${N}\n" "$RULE"
[ -n "$MODEL" ] && printf "  ${D}Роутер ${N}   %s\n" "$MODEL"
printf "  ${D}OpenWrt${N}   %s ${D}·${N} %s ${D}·${N} %s%s\n" "$VER" "$ARCH" "$PM" "$([ "$LEGACY" = 1 ] && echo ' (legacy)')"
printf "  ${D}Память ${N}   %s МБ RAM ${D}·${N} %s МБ свободно на флеше\n" "$RAM_MB" "$(mb "${FLASH_FREE_KB:-0}")"
[ "$VER_UNTESTED" = 1 ] && warn "Непроверенная версия OpenWrt $VER — продолжаю."

# ----------------------------------------------------------------- 1. LuCI-приложение
step 1 "Приложение LimCore"
# Версия и пакеты — из update.json в репозитории, как у Android, Windows и Linux.
KIND=$EXT; [ "$LEGACY" = 1 ] && KIND=ipk_legacy
spin "читаю список версий с limcore.org" repo_dl update.json /tmp/limcore-update.json ||
	die "Не удалось скачать update.json (limcore.org недоступен?)."
APPVER=$(mf @.version)
[ -n "$APPVER" ] || die "update.json не читается, прерываю."
APP_UPGRADE_ONLY=0
APP_WAS_RUNNING=0
if [ "$AUTO" = 1 ] && [ -f /usr/bin/limcore-update ]; then
	# The built-in updater updates the app, not unrelated cores, addons or routing presets.
	APP_UPGRADE_ONLY=1
	/etc/init.d/limcore running >/dev/null 2>&1 && APP_WAS_RUNNING=1
fi
spin "скачиваю LimCore $APPVER" pkg_dl "packages.$KIND" /tmp/app.$EXT ||
	die "Не удалось скачать приложение с limcore.org."
if [ "$PM" = apk ]; then
	# Без проверки подписи сознательно. Раньше установщик сам клал публичный ключ в
	# /etc/apk/keys/ и сначала пробовал с проверкой — но ключ есть только на apk-пути, на opkg его
	# нет вовсе, и разное поведение двух веток стоило больше, чем давало. Пакеты в релизах
	# по-прежнему подписываются в CI, так что проверку можно вернуть, не пересобирая их.
	spin "устанавливаю пакет" apk add --allow-untrusted /tmp/app.$EXT ||
		{ show_tail "$SPIN_OUT"; die "apk add завершился ошибкой."; }
else
	# --force-downgrade: v2 нумеруется 2.0, 2.0.1, 2.1…, а старые сборки — датой (2026.09.26-r127),
	# и без флага opkg счёл бы переход на v2 откатом и молча отказался ставить.
	spin "обновляю список пакетов" opkg update
	spin "устанавливаю пакет" opkg install --force-downgrade /tmp/app.$EXT ||
		{ show_tail "$SPIN_OUT"; die "opkg install завершился ошибкой."; }
fi
rm -f /tmp/app.$EXT
# Also repair upgrades from packages that inherited the signing process's umask.
# Only public LuCI assets are touched; configuration and credentials stay private.
for asset in /www/luci-static/resources/limcore.js /www/luci-static/resources/limcore /www/luci-static/resources/view/limcore; do
	[ -e "$asset" ] || continue
	if [ -d "$asset" ]; then
		find "$asset" -type d -exec chmod 0755 {} \; || die "Не удалось восстановить права каталога LuCI."
		find "$asset" -type f -exec chmod 0644 {} \; || die "Не удалось восстановить права файлов LuCI."
	else
		chmod 0644 "$asset" || die "Не удалось восстановить права limcore.js."
	fi
done
ok "LimCore $APPVER установлен"

# Русский язык интерфейса (по умолчанию — да)
ask "Перевести интерфейс роутера на русский? [Д/н]"
if ! is_no "$REPLY"; then
	install_ru() {
		# базовый перевод интерфейса LuCI (из фида, best-effort)
		if [ "$PM" = apk ]; then apk add luci-i18n-base-ru >/dev/null 2>&1; else opkg install luci-i18n-base-ru >/dev/null 2>&1; fi
		# Переводы страниц, которые LuCI держит отдельными пакетами. Без них русским
		# оказывается только LimCore: базовый пакет не покрывает Software, Attended
		# Sysupgrade и межсетевой экран, и половина панели остаётся английской.
		# Берём по установленным luci-app-*, отсутствующие переводы просто пропускаем.
		if [ "$PM" = apk ]; then
			LUCI_APPS=$(apk list -I 2>/dev/null | sed -n 's/^\(luci-app-[a-z0-9-]*\)-[0-9~].*/\1/p' | sort -u)
		else
			LUCI_APPS=$(opkg list-installed 2>/dev/null | sed -n 's/^\(luci-app-[a-z0-9-]*\) .*/\1/p' | sort -u)
		fi
		LANG_N=0
		for LUCI_APP in $LUCI_APPS; do
			# перевод самого LimCore приезжает ниже из его релиза, не из фида
			[ "$LUCI_APP" = luci-app-limcore ] && continue
			LANG_PKG="luci-i18n-${LUCI_APP#luci-app-}-ru"
			if [ "$PM" = apk ]; then apk add "$LANG_PKG" >/dev/null 2>&1; else opkg install "$LANG_PKG" >/dev/null 2>&1; fi
			[ $? -eq 0 ] && LANG_N=$((LANG_N + 1))
		done
		echo "pages=$LANG_N"
		# перевод самого приложения — из того же update.json, что и приложение,
		# иначе перевод разъедется с версией
		if pkg_dl "i18n.ru.$KIND" /tmp/i18n.$EXT; then
			if [ "$PM" = apk ]; then apk add --allow-untrusted /tmp/i18n.$EXT; \
			else opkg install --force-downgrade /tmp/i18n.$EXT; fi
		else echo "no-app-translation"; fi
		rm -f /tmp/i18n.$EXT
		uci set luci.main.lang=ru; uci commit luci
	}
	spin "ставлю русский язык" install_ru
	case "$SPIN_OUT" in *no-app-translation*) warn "перевод LimCore не найден — пропускаю" ;; esac
	LANG_N=$(printf '%s\n' "$SPIN_OUT" | sed -n 's/^pages=//p')
	if [ -n "$LANG_N" ] && [ "$LANG_N" -gt 0 ]; then ok "русский язык установлен (страниц LuCI: $LANG_N)"
	else ok "русский язык установлен"; fi
fi

# Прописываем зеркало в бэкенд, чтобы делегированные загрузки тоже его использовали
if [ "$APP_UPGRADE_ONLY" = 1 ]; then
	/etc/init.d/rpcd restart >/dev/null 2>&1
	if [ "$APP_WAS_RUNNING" = 1 ]; then
		/etc/init.d/limcore reload >/dev/null 2>&1 || die "Приложение обновлено, но не удалось применить конфигурацию VPN."
		/etc/init.d/limcore running >/dev/null 2>&1 || die "Приложение обновлено, но служба VPN не работает."
	fi
	ok "===== Приложение обновлено; ядро, дополнения и режим маршрутизации сохранены ====="
	exit 0
fi

if [ -n "$GH_MIRROR" ]; then uci set limcore.config.github_mirror="$GH_MIRROR"; uci commit limcore; fi

# Генерация постоянного HWID роутера на основе MAC-адреса
if [ -z "$(uci -q get limcore.config.hwid)" ]; then
	MAC=$(cat /sys/class/net/br-lan/address 2>/dev/null || cat /sys/class/net/eth0/address 2>/dev/null || cat /etc/machine-id 2>/dev/null)
	[ -n "$MAC" ] || MAC="limcore-default-hwid-key"
	HEX=$(echo -n "$MAC" | md5sum | cut -d' ' -f1)
	H1=$(echo "$HEX" | cut -c1-8)
	H2=$(echo "$HEX" | cut -c9-12)
	H3=$(echo "$HEX" | cut -c14-16)
	H4=$(echo "$HEX" | cut -c18-20)
	H5=$(echo "$HEX" | cut -c21-32)
	GEN_HWID="${H1}-${H2}-4${H3}-a${H4}-${H5}"
	uci set limcore.config.hwid="$GEN_HWID"
	uci commit limcore
fi

# rpcd нужно перезапустить, чтобы появились ubus-методы приложения (установка ByeDPI/Zapret)
/etc/init.d/rpcd restart >/dev/null 2>&1; sleep 2
CM=/usr/share/limcore/scripts/core_mgmt.uc
[ -f "$CM" ] || die "core_mgmt.uc не найден после установки — прерываю."

# ------------------------------------------------------- 2. ядро прокси
step 2 "Ядро прокси (sing-box)"

# Если ядро уже стоит и работает, шаг становится необязательным: сбой на этом месте
# (например, GitHub API временно не ответил) не должен проваливать всё обновление —
# приложение к этому моменту уже установлено.
CORE_PRESENT=0
[ -x /usr/bin/sing-box ] && CORE_PRESENT=1
core_line() { /usr/bin/sing-box version 2>/dev/null | head -1 | sed 's/^sing-box version //'; }

# Два ядра из одних исходников shtorm-7: полное (пакет с GitHub, все протоколы) и лёгкое
# (сборка LimCore с limcore.org: без NaïveProxy, ACME и того, чем LimCore не пользуется —
# вдвое меньше места). Лёгкое предлагается, если для архитектуры роутера есть сборка, и
# советуется, когда полное не помещается на флеш.
CI=$(ucode "$CM" info 2>/dev/null)
LITE_ARCH=$(jget "$CI" lite_arch)
FREE_KB=$(jnum "$CI" overlay_free_kb); FREE_KB=${FREE_KB:-0}
CORE_KB=$(jnum "$CI" core_kb); CORE_KB=${CORE_KB:-0}
FULL_NEED=$(jnum "$CI" full_need_kb); FULL_NEED=${FULL_NEED:-32768}
LITE_NEED=$(jnum "$CI" lite_need_kb); LITE_NEED=${LITE_NEED:-24576}
ROOM=$((FREE_KB + CORE_KB))
CUR_VARIANT=""
[ "$CORE_PRESENT" = 1 ] && { case "$(core_line)" in *-lite) CUR_VARIANT=lite ;; *) CUR_VARIANT=full ;; esac; }

DEFAULT=full
if [ -n "$CUR_VARIANT" ]; then DEFAULT=$CUR_VARIANT
elif [ -n "$LITE_ARCH" ] && [ "$ROOM" -lt "$FULL_NEED" ]; then DEFAULT=lite; fi
[ -n "$LITE_ARCH" ] || [ "$DEFAULT" != lite ] || DEFAULT=full

if [ -n "$CORE" ]; then
	CHOICE=$CORE
	[ "$CHOICE" = lite ] && [ -z "$LITE_ARCH" ] && { warn "лёгкого ядра для $ARCH нет — ставлю полное"; CHOICE=full; }
elif [ "$AUTO" = 1 ]; then
	CHOICE=$DEFAULT
else
	[ "$CORE_PRESENT" = 1 ] && info "сейчас установлено: $(core_line)"
	# Отказ означает, что работать не будет НИЧЕГО: Zapret и ByeDPI — это outbound'ы самого
	# ядра, трафик доводит до них sing-box.
	FIT_FULL=""; FIT_LITE=""
	[ "$ROOM" -lt "$FULL_NEED" ] && FIT_FULL=" ${R}— не помещается${N}"
	[ "$ROOM" -lt "$LITE_NEED" ] && FIT_LITE=" ${R}— не помещается${N}"
	REC_FULL=""; REC_LITE=""
	if [ "$DEFAULT" = lite ]; then REC_LITE=" ${G}(рекомендуется)${N}"; else REC_FULL=" ${G}(рекомендуется)${N}"; fi
	printf "${B}  ? Какое ядро поставить?${N}\n"
	printf "    ${B}1${N}  Полное   ${D}все протоколы · ~%s МБ на флеше · с GitHub${N}%b%b\n" "$(mb "$FULL_NEED")" "$REC_FULL" "$FIT_FULL"
	if [ -n "$LITE_ARCH" ]; then
		printf "    ${B}2${N}  Лёгкое   ${D}без NaïveProxy и ACME · ~%s МБ · с limcore.org${N}%b%b\n" "$(mb "$LITE_NEED")" "$REC_LITE" "$FIT_LITE"
	else
		printf "    ${D}2  Лёгкое   нет сборки для %s${N}\n" "$ARCH"
	fi
	if [ "$CORE_PRESENT" = 1 ]; then
		printf "    ${B}0${N}  Не трогать ядро\n"
	else
		printf "    ${B}0${N}  Не ставить ${D}(без ядра LimCore не работает: Zapret и ByeDPI тоже идут через него)${N}\n"
	fi
	[ "$DEFAULT" = lite ] && DN=2 || DN=1
	printf "  ${C}›${N} Выбор [%s]: " "$DN"
	read -r REPLY </dev/tty 2>/dev/null || REPLY=""
	case "$REPLY" in
		1) CHOICE=full ;;
		2) if [ -n "$LITE_ARCH" ]; then CHOICE=lite; else warn "лёгкого ядра нет — ставлю полное"; CHOICE=full; fi ;;
		0|n|N|н|Н) CHOICE=none ;;
		*) CHOICE=$DEFAULT ;;
	esac
fi

if [ "$CHOICE" != none ]; then
	[ "$CHOICE" = lite ] && CNAME="лёгкое ядро" || CNAME="полное ядро"
	core_fail() {
		if [ "$CORE_PRESENT" = 1 ] && [ -x /usr/bin/sing-box ]; then
			warn "$1"
			warn "ядро уже установлено ($(core_line)) — оставляю его."
			return 1
		fi
		die "$1"
	}

	CORE_OK=1
	spin "проверяю место и ищу $CNAME" ucode "$CM" prepare_install "$CHOICE"
	PREP=$SPIN_OUT
	if jerr "$PREP"; then
		core_fail "подготовка ядра не удалась: $(jget "$PREP" error)" || CORE_OK=0
	fi
	if [ "$CORE_OK" = 1 ]; then
		DLURL=$(jget "$PREP" dl_url); TMP=$(jget "$PREP" tmp_path); PMG=$(jget "$PREP" pkg_manager)
		DLSIZE=$(jnum "$PREP" dl_size); DLVER=$(jget "$PREP" version)
		if [ -z "$DLURL" ] || [ -z "$TMP" ] || [ -z "$PMG" ]; then
			core_fail "подготовка ядра не вернула данные для загрузки." || CORE_OK=0
		fi
	fi
	if [ "$CORE_OK" = 1 ]; then
		# Пустой размер не должен ронять установщик на арифметике: 0 = проверку пропускаем.
		[ -n "$DLSIZE" ] || DLSIZE=0
		if [ "$DLSIZE" -gt 0 ]; then SZ=" ($((DLSIZE / 1048576)) МБ)"; else SZ=""; warn "размер неизвестен — скачиваю без сверки длины."; fi
		# Загрузка проверяется по размеру и SHA-256: оборванная закачка раньше проходила молча.
		spin "скачиваю $CNAME ${DLVER}${SZ}" ucode "$CM" download_pkg "$DLURL" "$TMP" "$DLSIZE" "$(jget "$PREP" sha256)"
		jtrue "$SPIN_OUT" || core_fail "не удалось скачать ядро: $(jget "$SPIN_OUT" error)" || CORE_OK=0
	fi
	if [ "$CORE_OK" = 1 ]; then
		spin "устанавливаю $CNAME" ucode "$CM" install_pkg "$TMP" "$PMG"
		jtrue "$SPIN_OUT" || core_fail "установка ядра не удалась: $(jget "$SPIN_OUT" error)" || CORE_OK=0
	fi
	if [ "$CORE_OK" = 1 ]; then
		spin "ставлю модули ядра Linux (tproxy, tun)" ucode "$CM" install_kmods "$PMG"
		jtrue "$SPIN_OUT" || warn "не удалось поставить kmod — без kmod-nft-tproxy/kmod-tun прокси не будет маршрутизировать."
	fi

	# Финальная проверка по факту, а не по коду возврата установщика
	[ -x /usr/bin/sing-box ] || die "ядро отсутствует (/usr/bin/sing-box) — повторите установку."
	[ "$CORE_OK" = 1 ] && ok "ядро установлено: $(core_line)"
else
	if [ "$CORE_PRESENT" = 1 ]; then
		info "ядро не трогаю: $(core_line)"
	else
		warn "ядро не устанавливаю — по вашему выбору."
		note "Без ядра LimCore не работает целиком: Zapret и ByeDPI — это выходы самого"
		note "ядра, трафик доводит до них оно, поэтому в одиночку они ничего не сделают."
		note "Поставьте ядро позже в «LimCore → Система → Ядро и обновления» — приложение уже установлено."
		CORE_SKIPPED=1
	fi
fi

# --------------------------------------------------------------- 3. Zapret (опционально)
step 3 "Zapret 2 (обход DPI)"
DO_ZAPRET=0
if [ "$AUTO" = 1 ]; then
	[ "$(uci -q get limcore.config.zapret_enabled)" = "1" ] || [ -x "/opt/zapret2/nfq2/nfqws2" ] && DO_ZAPRET=1
else
	note "обход DPI на уровне пакетов: видео, QUIC, звонки"
	ask "Установить Zapret 2? [д/Н]"
	is_yes "$REPLY" && DO_ZAPRET=1
fi
if [ "$DO_ZAPRET" = 1 ]; then
	if [ "$PM" = apk ]; then spin "ставлю модуль NFQUEUE" apk add kmod-nft-queue; else spin "ставлю модуль NFQUEUE" opkg install kmod-nft-queue; fi
	ZP=$(ubus call luci.limcore zapret_prepare_install 2>/dev/null)
	if [ -z "$ZP" ] || jerr "$ZP"; then warn "не удалось подготовить Zapret — пропускаю. ($(jget "$ZP" error))"
	else
		ZURL=$(jget "$ZP" dl_url); ZTMP=$(jget "$ZP" tmp_path); ZPMG=$(jget "$ZP" pkg_manager)
		if [ -n "$ZURL" ] && spin "скачиваю Zapret" dl "$ZURL" "$ZTMP"; then
			spin "устанавливаю Zapret" ubus call luci.limcore zapret_install_pkg "{\"tmp_path\":\"$ZTMP\",\"pkg_manager\":\"$ZPMG\"}"
			if jtrue "$SPIN_OUT"; then
				ok "Zapret установлен"
				ZST=$(ubus call luci.limcore zapret_status 2>/dev/null)
				# An update (--auto) leaves the switch where the user put it: it used to turn
				# Zapret back on after every update, over the user having turned it off.
				if [ "$AUTO" = 1 ]; then
					:
				elif jfalse "$ZST" kmod_ok; then
					warn "модуль NFQUEUE не загружен — Zapret не включаю (иначе сломается firewall). Включите вручную после kmod-nft-queue."
				else
					uci set limcore.config.zapret_enabled=1; uci commit limcore; ok "Zapret включён"
				fi
				ZAPRET_DONE=1
			else warn "установка Zapret не удалась."; fi
		else warn "не удалось скачать Zapret — пропускаю."; fi
	fi
else
	info "пропускаю"
fi

# --------------------------------------------------------------- 4. ByeDPI (опционально)
step 4 "ByeDPI (обход DPI)"
DO_BYEDPI=0
if [ "$AUTO" = 1 ]; then
	[ "$(uci -q get limcore.config.byedpi_enabled)" = "1" ] || [ -x "/usr/bin/ciadpi" ] && DO_BYEDPI=1
else
	note "обход DPI на уровне SOCKS; заодно поставится curl"
	ask "Установить ByeDPI? [д/Н]"
	is_yes "$REPLY" && DO_BYEDPI=1
fi
if [ "$DO_BYEDPI" = 1 ]; then
	if [ "$PM" = apk ]; then spin "ставлю curl" apk add curl; else spin "ставлю curl" opkg install curl; fi
	BP=$(ubus call luci.limcore byedpi_prepare_install 2>/dev/null)
	if [ -z "$BP" ] || jerr "$BP"; then warn "не удалось подготовить ByeDPI — пропускаю. ($(jget "$BP" error))"
	else
		BURL=$(jget "$BP" dl_url); BTMP=$(jget "$BP" tmp_path); BPMG=$(jget "$BP" pkg_manager)
		if [ -n "$BURL" ] && spin "скачиваю ByeDPI" dl "$BURL" "$BTMP"; then
			spin "устанавливаю ByeDPI" ubus call luci.limcore byedpi_install_pkg "{\"tmp_path\":\"$BTMP\",\"pkg_manager\":\"$BPMG\"}"
			if jtrue "$SPIN_OUT"; then
				ok "ByeDPI установлен"
				# As with Zapret: an update keeps the switch as it was.
				if [ "$AUTO" != 1 ]; then
					uci set limcore.config.byedpi_enabled=1; uci commit limcore; ok "ByeDPI включён"
				fi
				BYEDPI_DONE=1
			else warn "установка ByeDPI не удалась."; fi
		else warn "не удалось скачать ByeDPI — пропускаю."; fi
	fi
else
	info "пропускаю"
fi

# ------------------------------------------------- 5. режим маршрутизации (пресет)
step 5 "Режим маршрутизации"
note "Россия — раздельное туннелирование: заблокированное (Re:filter) идёт через сервер, остальное напрямую"
ask "Включить этот режим? [Д/н]"
if is_no "$REPLY"; then
	info "оставляю как есть"
else
	CURMODE=$(uci -q get limcore.config.routing_mode)
	if [ -z "$CURMODE" ]; then
		uci set limcore.config.routing_mode=proxy_banned_ru
		uci set limcore.config.proxy_calls=1
		uci set limcore.config.no_proxy_torrents=1
		uci set limcore.config.ipv6_support=0
		uci commit limcore
		CURMODE=proxy_banned_ru
	fi
	# Re:filter через основной пул — только если режим РФ и правил ещё нет
	if [ "$CURMODE" = proxy_banned_ru ] && ! uci show limcore 2>/dev/null | grep -q "=proxy_ru_rule$"; then
		SEC=$(uci add limcore proxy_ru_rule)
		uci set "limcore.$SEC.source=refilter"
		uci set "limcore.$SEC.node=main-out"
		uci set "limcore.$SEC.enabled=1"
		uci commit limcore
		ok "режим настроен: Re:filter через основной сервер"
	else
		info "режим и правила уже заданы — не меняю"
	fi
fi

# ------------------------------------------------------------------- 6. финал
/etc/init.d/limcore enable  >/dev/null 2>&1
# Без ядра start_service выходит раньше, чем поднимет хоть один экземпляр, поэтому
# запускать нечего — а «Готово» со ссылкой на страницу выглядело бы так, будто всё работает.
[ "$CORE_SKIPPED" = 1 ] || /etc/init.d/limcore start >/dev/null 2>&1

# LAN-адрес роутера для прямой ссылки на страницу LuCI (обрезаем /маску на 25.12+)
LANIP=$(uci -q get network.lan.ipaddr | cut -d/ -f1)
[ -n "$LANIP" ] || LANIP=$(ip -4 addr show br-lan 2>/dev/null | sed -n 's#.*inet \([0-9.]*\).*#\1#p' | head -1)
[ -n "$LANIP" ] || LANIP="192.168.1.1"
URL="http://$LANIP/cgi-bin/luci/admin/services/limcore"

printf "\n${C}%s${N}\n" "$RULE"
if [ "$CORE_SKIPPED" = 1 ]; then
	printf "${Y}${B}  Установка завершена, служба НЕ запущена${N}\n"
else
	printf "${G}${B}  ✓ Готово${N}\n"
fi
printf "${C}%s${N}\n" "$RULE"
printf "  ${D}LimCore${N}   %s\n" "$APPVER"
if [ -x /usr/bin/sing-box ]; then
	case "$(core_line)" in *-lite) KV="лёгкое" ;; *) KV="полное" ;; esac
	printf "  ${D}Ядро   ${N}   %s ${D}(%s)${N}\n" "$(core_line)" "$KV"
else
	printf "  ${D}Ядро   ${N}   ${Y}не установлено${N}\n"
fi
if [ -x /opt/zapret2/nfq2/nfqws2 ]; then printf "  ${D}Zapret ${N}   установлен\n"; fi
if [ -x /usr/bin/ciadpi ]; then printf "  ${D}ByeDPI ${N}   установлен\n"; fi
if [ "$CORE_SKIPPED" = 1 ]; then
	note ""
	note "Без ядра не работает ни прокси, ни Zapret, ни ByeDPI. Поставьте его:"
	note "«LimCore → Система → Ядро и обновления» → «Установить», или запустите установщик заново."
fi
printf "\n  Откройте LimCore в браузере:\n"
# OSC 8: кликабельная ссылка в поддерживающих терминалах; в остальных просто виден URL
if [ "$TTY" = 1 ]; then
	printf '  \033[0;36m\033]8;;%s\033\\%s\033]8;;\033\\\033[0m\n\n' "$URL" "$URL"
else
	printf '  %s\n' "$URL"
fi
