#!/bin/sh
# install.sh and limcore-update fetch release files from limcore.org first, then GitHub,
# then the configured mirror; a fake wget records the order without any network.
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

check() { # check <script> <function> <hosts up> <expected urls…>
	script=$1 fn=$2 up=$3; shift 3
	awk -v fn="$fn" '/^(SITE_BASE|REPO_RAW)=/ { print } $0 ~ "^" fn "\\(\\) \\{" { copying=1 } copying { print } copying && /^}$/ { exit }' "$script" > "$scratch/fn.sh"
	: > "$scratch/trace"
	PATH="$scratch:$PATH" TRACE="$scratch/trace" UP="$up" GH_MIRROR=https://mirror.example \
		sh -c ". '$scratch/fn.sh'; $fn update.json '$scratch/out'" || true
	printf '%s\n' "$@" > "$scratch/expected"
	if ! cmp -s "$scratch/trace" "$scratch/expected"; then
		echo "FAIL: $script $fn with '$up' up asked:"; cat "$scratch/trace"; exit 1
	fi
}

site=https://limcore.org/updates/openwrt/update.json
raw=https://raw.githubusercontent.com/l-limon-l/LimCoreWRT/main/update.json
mirror=https://mirror.example/l-limon-l/LimCoreWRT/raw/main/update.json
for pair in "$base/install.sh repo_dl" "$base/root/usr/bin/limcore-update repo_fetch"; do
	set -- $pair
	check "$1" "$2" limcore.org "$site"
	check "$1" "$2" raw.githubusercontent.com "$site" "$raw"
	check "$1" "$2" mirror.example "$site" "$raw" "$mirror"
done
printf '%s\n' 'PASS: release files come from limcore.org first, then GitHub, then the mirror'
