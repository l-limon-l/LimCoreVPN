"""The version gate in a client's update.json (happ-desktop.md C10), for the publish scripts.

  min_version  versions below it must update before they connect («обновитесь, чтобы продолжить»);
  blocked      versions that may not connect at all («эта версия заблокирована»).

A release keeps the gate its snapshot's update.json already has, so an ordinary publish never drops
it. LIMCORE_MIN_VERSION sets min_version ("-" removes it); LIMCORE_BLOCKED_VERSIONS sets the blocked
list, comma separated ("-" removes it). Both reach the clients with the next publish.
"""
import json
import os
import re

VERSION = re.compile(r"^\d+(\.\d+){0,3}$")


def gate(repo):
    previous = {}
    try:
        with open(os.path.join(repo, "update.json"), encoding="utf-8") as f:
            previous = json.load(f)
    except (OSError, ValueError):
        pass
    result = {k: previous[k] for k in ("min_version", "blocked") if k in previous}
    minimum = os.environ.get("LIMCORE_MIN_VERSION", "").strip()
    if minimum == "-":
        result.pop("min_version", None)
    elif minimum:
        if not VERSION.match(minimum):
            raise SystemExit("LIMCORE_MIN_VERSION is a version like 2.7.16")
        result["min_version"] = minimum
    blocked = os.environ.get("LIMCORE_BLOCKED_VERSIONS", "").strip()
    if blocked == "-":
        result.pop("blocked", None)
    elif blocked:
        versions = [v.strip() for v in blocked.split(",") if v.strip()]
        if not all(VERSION.match(v) for v in versions):
            raise SystemExit("LIMCORE_BLOCKED_VERSIONS is a comma list of versions")
        result["blocked"] = versions
    return result
