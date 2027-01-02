#!/usr/bin/env python3
"""Check shared AI sets before replacing either snapshot and service overlays in dev."""
import json
from pathlib import Path
import subprocess
import sys

OWN = "ai/claude_ip github github_ip steam steam_ip spotify spotify_ip aws aws_ip anydesk epicgames"
MIRRORS = ("anime cloudflare cloudfront digitalocean discord geoblock google_meet google_play hdrezka "
           "hetzner hodca meta news ovh porn roblox russia_inside telegram tiktok twitter youtube")
REFILTER = "refilter/ruleset-ip-refilter_ipsum"
TEXT = {"ai/claude_ip", "github_ip", "steam_ip", "spotify_ip", "aws_ip", REFILTER}
TEXT.update("itdoginfo/" + s for s in
            "cloudflare cloudfront digitalocean discord google_meet hetzner meta ovh roblox telegram twitter".split())

CHECKS = {
    "ai/chatgpt": ("chatgpt.com ws.chatgpt.com api.openai.com auth.openai.com persistent.oaistatic.com "
                   "files.oaiusercontent.com cdn.openaimerge.com ab.chatgpt.com chatgpt.site",
                   "claude.ai gemini.google.com cdn.auth0.com notchatgpt.com chatgpt.com.example.org"),
    "ai/claude": ("claude.ai api.anthropic.com code.claude.com example.livepreview.claude.app", "chatgpt.com"),
    "ai/gemini": ("gemini.google.com generativelanguage.googleapis.com geminiweb-pa.clients6.google.com",
                  "aistudio.google.com notebooklm.google.com meetings.clients6.google.com www.google.com"),
    "ai/microsoft_copilot": ("copilot.com www.copilot.com copilot.ai copilot.microsoft.com copilot.cloud.microsoft "
                             "sydney.bing.com edgeservices.bing.com",
                             "githubcopilot.com api.githubcopilot.com www.bing.com login.microsoftonline.com "
                             "microsoft.com notcopilot.com copilot.com.example.org"),
    "ai/github_copilot": ("api.individual.githubcopilot.com copilot-proxy.githubusercontent.com", "github.com"),
    "ai/grok": ("grok.x.com x.ai", "x.com"),
    "ai/jetbrains": ("api.jetbrains.ai grazie.ai api.app.prod.grazie.aws.intellij.net api.ai.jetbrains.com.cn",
                     "www.jetbrains.com account.jetbrains.com plugins.jetbrains.com"),
    "ai/aistudio": ("aistudio.google.com", "gemini.google.com"),
    "ai/notebooklm": ("notebooklm.google.com notebooklm-pa.googleapis.com", "gemini.google.com"),
    "ai/antigravity": ("daily-cloudcode-pa.googleapis.com", "gemini.google.com"),
    "spotify": ("open.spotify.com audio-ak-spotify-com.akamaized.net", "other.akamaized.net"),
    "github": ("github.com github-api.arkoselabs.com raw.githubusercontent.com",
               "other.s3.amazonaws.com api.individual.githubcopilot.com copilot-proxy.githubusercontent.com"),
    "itdoginfo/twitter": ("x.com help.x.com twitter.com 64.63.0.1", "grok.x.com"),
    "steam": ("store.steampowered.com", "cdn.steamcontent.com"),
    "epicgames": ("epicgames.com epicgames-download2.akamaized.net", "other.akamaized.net"),
    "itdoginfo/google_meet": ("meet.google.com meetings.clients6.google.com", "gemini.google.com"),
    "itdoginfo/discord": ("discord.gg discordstatus.com", "storage.googleapis.com"),
    "itdoginfo/roblox": ("roblox.com roblox-api.arkoselabs.com", "other.arkoselabs.com"),
    "itdoginfo/tiktok": ("tiktok.com tiktokrow-cdn.com", "other.edgekey.net"),
}


def check(binary, dist, channel="dev"):
    dev = channel == "dev"
    if dev:
        for obsolete in ["ai", "ai_all", "ai_ip", "google_ai", "itdoginfo/google_ai"]:
            if (dist / (obsolete + ".srs")).exists():
                raise ValueError(f"{obsolete}: combined AI list in dev")
    ai = json.loads((Path(__file__).resolve().parents[1] / "dev/ai.json").read_text(encoding="utf-8"))
    if len(ai) != 37:
        raise ValueError("review AI catalog changes in LuCI and routing_lists.uc")
    checks = {name: cases for name, cases in CHECKS.items() if dev or name.startswith("ai/")}
    for slug, rule in ai.items():
        checks.setdefault("ai/" + slug, (next(iter(rule.values()))[0], "www.google.com"))
    required = set(OWN.split()) | {"itdoginfo/" + n for n in MIRRORS.split()}
    if not dev:
        required.update(["ai", "ai_ip", "google_ai"])
    required.update("ai/" + slug for slug in ai)
    required |= {REFILTER, "refilter/ruleset-domain-refilter_domains"}
    for name in sorted(required):
        if (dist / (name + ".srs")).stat().st_size <= 8:
            raise ValueError(f"{name}: empty rule-set")
    actual = {f.relative_to(dist).with_suffix("").as_posix() for f in dist.rglob("*.txt")}
    expected_text = TEXT if dev else TEXT | {"ai_ip"}
    if actual != expected_text:
        raise ValueError(f"review the address catalog in routing_lists.uc: {sorted(actual ^ expected_text)}")
    for name in sorted(expected_text):
        path = dist / (name + ".txt")
        lines = [s for s in path.read_text().splitlines() if s and not s.startswith("#")]
        if not lines or path.stat().st_size > 4 * 1024 * 1024:
            raise ValueError(f"{name}: unusable address list")
        if name == "steam_ip" and not all(s.endswith(" tcp 27015-27050") for s in lines):
            raise ValueError("unrestricted Steam interception")
        if name == "itdoginfo/discord" and not all(" udp " in s and not s.endswith(" 1-65535") for s in lines):
            raise ValueError("unrestricted Discord interception")
        if name in {"ai/claude_ip", "aws_ip", "github_ip", "itdoginfo/telegram", "itdoginfo/meta",
                    "itdoginfo/twitter", "itdoginfo/google_meet", "itdoginfo/discord"}:
            if {":" in s.split()[0] for s in lines} != {False, True}:
                raise ValueError(f"{name}: incomplete IPv4/IPv6 list")
    tested = 0
    for name, (include, exclude) in checks.items():
        for expected, domains in ((True, include), (False, exclude)):
            for host in domains.split():
                result = subprocess.run([binary, "rule-set", "match", "-f", "binary", dist / (name + ".srs"),
                                         host], check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
                if ("match rules." in result.stdout) != expected:
                    raise ValueError(f"{name}: unexpected match result for {host}")
                tested += 1
    print(f"{channel}: {len(required)} required rule-sets, {len(expected_text)} address lists, {tested} matching checks passed")


if __name__ == "__main__":
    check(sys.argv[1], Path(sys.argv[2]), *sys.argv[3:])
