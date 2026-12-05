#!/usr/bin/env bash
# Mirrors the full sing-box-extended core (shtorm-7's OpenWrt packages, .apk and .ipk of every
# architecture) onto limcore.org/updates/core/full/, so routers don't need GitHub's blocked
# download host. The routers read update.json `full` ({tag, files: {"<openwrt arch>.<apk|ipk>":
# {file, size, sha256}}}); the lite core's update.json keeps the same file (core-lite/build.sh).
# Run every 15 minutes by the owner's PC task "LimCore core mirror": does nothing unless
# upstream has a newer release than the site's.
#
#   tools/core-full/sync.sh [--force]
set -euo pipefail
export PYTHONUTF8=1

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
REPO="${LIMCORE_CORE_LITE_REPO:-$ROOT/../LimCore-Core}"
SITE=https://limcore.org/updates/core
API=https://api.github.com/repos/shtorm-7/sing-box-extended/releases/latest
FORCE=0; [ "${1:-}" = --force ] && FORCE=1
PY="$(command -v python3 >/dev/null && python3 -c "" 2>/dev/null && echo python3 || echo python)"

LOCK="${TMPDIR:-/tmp}/limcore-core-mirror.lock"
mkdir "$LOCK" 2>/dev/null || { echo "another sync is running"; exit 0; }
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK" "$LOCK"' EXIT
curl -fsSL --retry 3 -m 60 -A LimCore "$API" -o "$WORK/release.json"
curl -fsSL --retry 3 -m 60 "$SITE/update.json" -o "$WORK/site.json"

# Prints the tag when the site is behind, nothing otherwise.
TAG=$("$PY" - "$WORK" "$FORCE" <<'PY'
import json, re, sys
work, force = sys.argv[1], sys.argv[2] == "1"
rel = json.load(open(work + "/release.json", encoding="utf-8"))
site = json.load(open(work + "/site.json", encoding="utf-8"))
tag = rel["tag_name"]
if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+-extended-[0-9.]+", tag) or rel.get("prerelease") or rel.get("draft"):
    sys.exit(0)
# Behind: another release, or packages of this one the site doesn't list yet.
have = (site.get("full") or {}).get("files") or {}
want = {re.fullmatch(r"sing-box-extended_[0-9A-Za-z.+-]+_openwrt_([A-Za-z0-9_.-]+\.(?:apk|ipk))", a["name"]).group(1)
        for a in rel["assets"] if re.fullmatch(r"sing-box-extended_[0-9A-Za-z.+-]+_openwrt_([A-Za-z0-9_.-]+\.(?:apk|ipk))", a["name"])}
if force or (site.get("full") or {}).get("tag") != tag or not want <= set(have):
    print(tag)
PY
)
[ -n "$TAG" ] || { echo "limcore.org already has the latest full core"; exit 0; }
echo "Mirroring $TAG"

# The snapshot is a local git folder without a remote. A fresh one starts from the site's files,
# else publishing would delete the lite core (publish-to-site.sh refuses and says so).
if [ ! -d "$REPO/.git" ]; then
    mkdir -p "$REPO" && git -C "$REPO" init -q -b main
    cp "$WORK/site.json" "$REPO/update.json"
    "$PY" - "$REPO" "$SITE" <<'PY'
import json, os, sys, urllib.request
repo, site = sys.argv[1:]
for f in json.load(open(repo + "/update.json", encoding="utf-8"))["files"].values():
    dest = os.path.join(repo, f["file"]); os.makedirs(os.path.dirname(dest), exist_ok=True)
    urllib.request.urlretrieve(site + "/" + f["file"], dest)
PY
    printf 'update.json text eol=lf\nlite/** binary\nfull/** binary\n' > "$REPO/.gitattributes"
fi

"$PY" - "$WORK" "$REPO" "$TAG" <<'PY'
import hashlib, json, os, re, shutil, sys, urllib.request
work, repo, tag = sys.argv[1:]
rel = json.load(open(work + "/release.json", encoding="utf-8"))
files = {}
# Every OpenWrt architecture. Uploading is slow (about 1 MB/s, an hour for a release), but the task
# runs unattended every 15 minutes and an interrupted run goes on from what is already uploaded.
WANTED = r".*"
os.makedirs(repo + "/full", exist_ok=True)
for a in rel["assets"]:
    m = re.fullmatch(r"sing-box-extended_[0-9A-Za-z.+-]+_openwrt_([A-Za-z0-9_.-]+)\.(apk|ipk)", a["name"])
    if not m or not re.match(WANTED, m.group(1)):
        continue
    dest = os.path.join(repo, "full", a["name"])
    h = hashlib.sha256()
    if os.path.exists(dest) and os.path.getsize(dest) == a["size"]:
        h.update(open(dest, "rb").read())  # kept from an earlier, interrupted run
    if h.hexdigest() != (a.get("digest") or "").removeprefix("sha256:"):
        h = hashlib.sha256()
        req = urllib.request.Request(a["browser_download_url"], headers={"User-Agent": "LimCore"})
        with urllib.request.urlopen(req, timeout=120) as r, open(dest, "wb") as out:
            while chunk := r.read(1 << 20):
                h.update(chunk); out.write(chunk)
    size = os.path.getsize(dest)
    digest = (a.get("digest") or "").removeprefix("sha256:")
    if size != a["size"] or (digest and digest != h.hexdigest()):
        sys.exit("%s: size or checksum differs from GitHub's" % a["name"])
    files["%s.%s" % (m.group(1), m.group(2))] = {"file": "full/" + a["name"], "size": size, "sha256": h.hexdigest()}
    print("  " + a["name"])
if not files:
    sys.exit("no OpenWrt packages in " + tag)
path = repo + "/update.json"
manifest = json.load(open(path, encoding="utf-8"))
manifest["full"] = {"tag": tag, "date": rel["published_at"][:10], "files": files}
open(path, "w", encoding="utf-8", newline="\n").write(json.dumps(manifest, indent=2) + "\n")
PY

# files of older releases go
"$PY" - "$REPO" <<'PY'
import json, os, sys
repo = sys.argv[1]
keep = {f["file"].split("/", 1)[1] for f in json.load(open(repo + "/update.json", encoding="utf-8"))["full"]["files"].values()}
for n in os.listdir(repo + "/full"):
    if n not in keep:
        os.remove(os.path.join(repo, "full", n))
PY
git -C "$REPO" add -A
git -C "$REPO" commit -q -m "Full core $TAG" || true
# The host's rate limit (HTTP 429) can stop an upload: the next try skips what is already there.
for try in 1 2 3 4 5 6; do
    LIMCORE_SITE_REMOVE=1 bash "$ROOT/tools/publish-to-site.sh" "$REPO" core && break
    [ "$try" = 6 ] && exit 1
    sleep 60
done
echo "Published full core $TAG"
