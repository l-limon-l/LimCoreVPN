#!/usr/bin/env python3
"""Remove completed build runs only after their installers are safe in Releases."""

import argparse
import json
import subprocess


REPOSITORY = "l-limon-l/LimCoreVPN"
RELEASES = {
    "Release": ("android-release", ("app-arm64-v8a-release.apk", "app-armeabi-v7a-release.apk",
                                     "app-x86_64-release.apk", "app-universal-release.apk")),
    "Windows": ("test-build", (".exe",)),
    "Linux": ("test-build-linux", (".AppImage", ".deb", ".rpm", "LimCore-decky.zip")),
}


class GitHub:
    def get(self, endpoint):
        result = subprocess.run(["gh", "api", f"repos/{REPOSITORY}/{endpoint}"],
                                check=True, capture_output=True, text=True)
        return json.loads(result.stdout)

    def pages(self, endpoint, key):
        page = 1
        while True:
            data = self.get(f"{endpoint}?per_page=100&page={page}")[key]
            yield from data
            if len(data) < 100:
                break
            page += 1

    def delete(self, endpoint):
        result = subprocess.run(["gh", "api", "--method", "DELETE", f"repos/{REPOSITORY}/{endpoint}"],
                                capture_output=True, text=True)
        # A newer cleanup may already have removed a completed run or an evicted cache.
        if result.returncode and "HTTP 404" not in result.stderr:
            raise RuntimeError(f"Unable to delete {endpoint}: {result.stderr.strip()}")


def cleanup(api, source_run_id, current_run_id, apply=False):
    source = api.get(f"actions/runs/{source_run_id}")
    name = source["name"]
    if (name not in RELEASES or source["status"] != "completed" or source["conclusion"] != "success"
            or source.get("head_branch") != "main" or source.get("event") == "pull_request"):
        print("No successful main-branch release to clean up.")
        return []

    tag, required = RELEASES[name]
    try:
        release = api.get(f"releases/tags/{tag}")
    except subprocess.CalledProcessError as error:
        if "HTTP 404" in (error.stderr or ""):
            print("Installer release is missing; keeping build history and artifacts.")
            return []
        raise
    assets = [a["name"] for a in release.get("assets", [])
              if a.get("state") == "uploaded" and a.get("size", 0) > 0]
    if (release.get("draft") or release.get("target_commitish") != source["head_sha"]
            or not all(any(asset.endswith(suffix) for asset in assets) for suffix in required)):
        print("Installer assets for this commit are not complete; keeping build history and artifacts.")
        return []

    # Scope cleanup to the platform which has just produced a release. The normal
    # Android Build workflow is safe to clean only once the release APKs also exist.
    workflows = list(api.pages("actions/workflows", "workflows"))
    names = {name, "Actions cleanup"}
    if name == "Release":
        names.add("Build")
    ids = {w["id"] for w in workflows if w["name"] in names}
    current = api.get(f"actions/runs/{current_run_id}")
    plan = []
    for workflow_id in sorted(ids):
        for run in api.pages(f"actions/workflows/{workflow_id}/runs", "workflow_runs"):
            # Never cancel active jobs or remove a newer build waiting to be published.
            cutoff = current if run["name"] == "Actions cleanup" else source
            if (run["status"] == "completed"
                    and (run["created_at"], run["id"]) <= (cutoff["created_at"], cutoff["id"])
                    and run["id"] != current_run_id):
                plan.append(f"actions/runs/{run['id']}")
    # Cache contents are disposable; release assets are never deleted by this tool.
    plan.extend(f"actions/caches/{cache['id']}" for cache in api.pages("actions/caches", "actions_caches"))
    for endpoint in plan:
        print(("Deleting " if apply else "Would delete ") + endpoint)
        if apply:
            api.delete(endpoint)
    print(f"{'Removed' if apply else 'Planned'} {len(plan)} entries; installer releases preserved.")
    return plan


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-run", type=int, required=True)
    parser.add_argument("--current-run", type=int, required=True)
    parser.add_argument("--apply", action="store_true", help="Delete the validated plan (default: dry run)")
    args = parser.parse_args()
    cleanup(GitHub(), args.source_run, args.current_run, args.apply)


if __name__ == "__main__":
    main()
