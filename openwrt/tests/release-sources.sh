#!/bin/sh
# install.sh and limcore-update fetch release files from limcore.cc only (GitHub keeps just the
# bridge release, and a mirror of it would downgrade); a fake wget records the requests.
set -eu
base=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT HUP INT TERM

cat > "$scratch/wget" <<'SH'
#!/bin/sh
# wget -qO <dest> --timeout=N <url>: succeeds only for hosts listed in $UP.
dest=$2; url=$4
printf '%s\n' "$url" >> "$TRACE"
for host in $UP; do
	case "$url" in "https://$host/"*) printf 'x' > "$dest"; exit 0 ;; esac
done
exit 1
SH
chmod +x "$scratch/wget"

check() { # check <script> <function> <hosts up> <expected urls…>   (CHANNEL from the environment)
	script=$1 fn=$2 up=$3; shift 3
	awk -v fn="$fn" '/^SITE_BASE=/ || /^\[ "\$CHANNEL" = dev \] && SITE_BASE=/ { print } $0 ~ "^" fn "\\(\\) \\{" { copying=1 } copying { print } copying && /^}$/ { exit }' "$script" > "$scratch/fn.sh"
	: > "$scratch/trace"
	PATH="$scratch:$PATH" CHANNEL="${CHANNEL:-release}" TRACE="$scratch/trace" UP="$up" GH_MIRROR=https://mirror.example \
		sh -c ". '$scratch/fn.sh'; $fn update.json '$scratch/out'" || true
	printf '%s\n' "$@" > "$scratch/expected"
	if ! cmp -s "$scratch/trace" "$scratch/expected"; then
		echo "FAIL: $script $fn with '$up' up asked:"; cat "$scratch/trace"; exit 1
	fi
}

site=https://limcore.cc/updates/openwrt/update.json
check "$base/install.sh" repo_dl limcore.cc "$site"
check "$base/install.sh" repo_dl "raw.githubusercontent.com mirror.example" "$site" "$site"
check "$base/root/usr/bin/limcore-update" repo_fetch limcore.cc "$site"
check "$base/root/usr/bin/limcore-update" repo_fetch "raw.githubusercontent.com mirror.example" "$site"
dev=https://limcore.cc/updates/openwrt-dev/update.json
CHANNEL=dev check "$base/install.sh" repo_dl limcore.cc "$dev"
CHANNEL=dev check "$base/root/usr/bin/limcore-update" repo_fetch limcore.cc "$dev"
printf '%s
' 'PASS: release files come from limcore.cc only (updates/openwrt, or updates/openwrt-dev on the dev channel), never GitHub or the mirror'
