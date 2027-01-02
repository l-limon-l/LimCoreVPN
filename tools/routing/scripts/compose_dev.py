#!/usr/bin/env python3
"""Compile individual AI sets for both channels and apply extra service overlays in dev."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile

DEV = Path(__file__).resolve().parents[1] / "dev"


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def merge(rule, extra):
    for key, names in extra.items():
        if key not in {"domain", "domain_suffix", "domain_regex"} or not isinstance(names, list):
            raise ValueError(f"invalid domain addition: {key}")
        old = rule.get(key, [])
        rule[key] = sorted(set(names).union([old] if isinstance(old, str) else old))


def check_ownership(services, google):
    # A parent suffix belongs to all its children. Exact names do not own children.
    owners = {}
    for slug, rule in services.items():
        if not slug.isidentifier() or not rule or set(rule) - {"domain", "domain_suffix"}:
            raise ValueError(f"{slug}: invalid AI source")
        for key, names in rule.items():
            for name in names:
                if not name or name in owners or name != name.lower().strip(".") or "." not in name:
                    raise ValueError(f"{slug}: duplicate or invalid domain {name}")
                owners[name] = (slug, key)
    for name, (slug, _) in owners.items():
        labels = name.split(".")
        for i in range(1, len(labels)):
            other, mode = owners.get(".".join(labels[i:]), (None, None))
            if mode == "domain_suffix":
                raise ValueError(f"{slug}: {name} is already covered by {other}")
    # Never assign unreviewed shared Google services to a particular VPN.
    shared = {"clients6.google.com", "firebaseinstallations.googleapis.com"}
    upstream = set(load(google)["rules"][0]["domain_suffix"])
    old = load(DEV.parent / "ai" / "domain.json")["rules"][0]
    missing = ((upstream - shared) | set(old["domain"]) | set(old["domain_suffix"])) - owners.keys()
    if missing:
        raise ValueError(f"review new AI domains in dev/ai.json: {sorted(missing)}")
    if shared & owners.keys():
        raise ValueError("shared Google names cannot be assigned to an AI service")
    print(f"AI: {len(owners)} unique domain entries in {len(services)} AI services")


def separate(rule, excluded):
    # Exclude AI subdomains of github.com, githubusercontent.com and x.com.
    # Keep IPs at the top level, where the firewall exporter can read them.
    addresses = rule.pop("ip_cidr", None)
    if set(rule) - {"domain", "domain_suffix"}:
        raise ValueError("review updated rule before separating AI traffic")
    # In 1.11.15 a failed logical match can leave a cached domain hit for a
    # following IP rule. Test bare addresses first (regression: grok.x.com).
    result = [{"ip_cidr": addresses}] if addresses else []
    result.append({"type": "logical", "mode": "and", "rules": [rule, {"domain": excluded, "invert": True}]})
    return result


def compose(binary, dist, google, channel="dev"):
    services = load(DEV / "ai.json")
    check_ownership(services, google)
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp) / "set.json"

        def write(name, data):
            src.write_text(json.dumps(data), encoding="utf-8")
            subprocess.run([binary, "rule-set", "compile", "-o", dist / (name + ".srs"), src], check=True)

        for slug, rule in services.items():
            write("ai/" + slug, {"version": 1, "rules": [rule]})

        if channel == "release":
            return
        additions = load(DEV / "services.json")
        additions["itdoginfo/twitter"] = {}
        for name, extra in additions.items():
            subprocess.run([binary, "rule-set", "decompile", "-o", src, dist / (name + ".srs")], check=True)
            data = load(src)
            # Do not broaden restricted addresses (e.g. Discord voice).
            rule = next((r for r in data["rules"] if "domain_suffix" in r and
                         set(r) <= {"domain", "domain_suffix", "domain_regex", "ip_cidr"}), None)
            if rule is None:
                raise ValueError(f"{name}: no plain domain rule")
            merge(rule, extra)
            if name in {"github", "itdoginfo/twitter"}:
                owner = services["github_copilot" if name == "github" else "grok"]
                rule["domain_suffix"] = sorted(set(rule["domain_suffix"]) - set(owner["domain_suffix"]))
                at = data["rules"].index(rule)
                data["rules"][at:at + 1] = separate(rule, owner["domain"])
            write(name, data)


if __name__ == "__main__":
    compose(sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3]), *sys.argv[4:])
