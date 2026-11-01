#!/usr/bin/env python3
"""The full release history of each platform, kept in changelog/<platform>.json (newest first).

The publish scripts call `add`; it replaces an entry of the same version instead of adding
another one (a publication run twice used to leave duplicates in CHANGELOG.md), then writes
the release snapshot's changelog.json (read by limcore.org/changelog/) and CHANGELOG.md.

  tools/changelog.py add <android|windows|linux|openwrt> <version> <notes-ru.md> <notes-en.md> <snapshot dir>
  tools/changelog.py render <platform> <snapshot dir>     # snapshot files from the JSON as it is
  tools/changelog.py check                                # the JSON files are well formed

Entry: {"version", "date" (YYYY-MM-DD), "ru", "en"}; Decky plugin releases in linux.json also
carry "product": "decky". Notes are the release-notes/*.md text: "- " items or one sentence.
"""
import datetime
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PLATFORMS = ("android", "windows", "linux", "openwrt")
VERSION = re.compile(r"^\d+(\.\d+)+$")
DATE = re.compile(r"^\d{4}-\d\d-\d\d$")


def path(platform):
    return os.path.join(ROOT, "changelog", f"{platform}.json")


def load(platform):
    with open(path(platform), encoding="utf-8") as f:
        return json.load(f)


def dump(data, file):
    with open(file, "w", encoding="utf-8", newline="\n") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")


def validate(platform, entries):
    seen = set()
    for e in entries:
        key = (e.get("product"), e.get("version"))
        if not VERSION.match(e.get("version", "")) or not DATE.match(e.get("date", "")):
            raise SystemExit(f"{platform}: bad version or date in {e!r:.120}")
        if not e.get("ru", "").strip() or not e.get("en", "").strip():
            raise SystemExit(f"{platform} {e['version']}: ru and en notes are both required")
        if key in seen:
            raise SystemExit(f"{platform} {e['version']}: listed twice")
        seen.add(key)


def render(platform, snapshot):
    entries = load(platform)
    validate(platform, entries)
    dump(entries, os.path.join(snapshot, "changelog.json"))
    out = ["# Изменения", ""]
    for e in entries:
        name = f"Decky {e['version']}" if e.get("product") == "decky" else e["version"]
        out += [f"## {name} — {e['date']}", "", e["ru"].strip(), ""]
    with open(os.path.join(snapshot, "CHANGELOG.md"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(out))


def add(platform, version, notes_ru, notes_en, snapshot):
    if not VERSION.match(version):
        raise SystemExit(f"bad version: {version}")
    with open(notes_ru, encoding="utf-8") as f:
        ru = f.read().strip()
    with open(notes_en, encoding="utf-8") as f:
        en = f.read().strip()
    entries = load(platform) if os.path.exists(path(platform)) else []
    entry = {"version": version, "date": datetime.date.today().isoformat(), "ru": ru, "en": en}
    old = [i for i, e in enumerate(entries) if not e.get("product") and e["version"] == version]
    if old:
        entries[old[0]] = entry  # republished: same place, new text and date
        entries = [e for i, e in enumerate(entries) if i not in old[1:]]
    else:
        entries.insert(0, entry)
    validate(platform, entries)
    dump(entries, path(platform))
    render(platform, snapshot)


def main(argv):
    if len(argv) >= 2 and argv[1] in ("add", "render") and len(argv) >= 3 and argv[2] not in PLATFORMS:
        raise SystemExit(f"unknown platform: {argv[2]}")
    if len(argv) == 7 and argv[1] == "add":
        add(*argv[2:])
    elif len(argv) == 4 and argv[1] == "render":
        render(argv[2], argv[3])
    elif len(argv) == 2 and argv[1] == "check":
        for p in PLATFORMS:
            validate(p, load(p))
        print("changelog: ok")
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main(sys.argv)
