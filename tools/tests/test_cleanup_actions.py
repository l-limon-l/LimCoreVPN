import copy
import importlib.util
from pathlib import Path
import subprocess
import unittest

spec = importlib.util.spec_from_file_location("cleanup_actions", Path(__file__).resolve().parents[1] / "cleanup-actions.py")
cleanup = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cleanup)


def run(run_id, name, date="2026-10-20T10:00:00Z", status="completed", conclusion="success"):
    return {"id": run_id, "name": name, "created_at": date, "status": status, "conclusion": conclusion,
            "head_branch": "main", "head_sha": "a" * 40, "event": "workflow_dispatch"}


class FakeGitHub:
    def __init__(self):
        self.source = run(100, "Release")
        self.current = run(900, "Actions cleanup", "2026-10-20T10:05:00Z", "in_progress", None)
        self.release = {"target_commitish": "a" * 40, "draft": False, "assets": [
            {"name": name, "size": 123, "state": "uploaded"} for name in cleanup.RELEASES["Release"][1]]}
        self.workflows = [{"id": i, "name": name} for i, name in enumerate(
            ["Release", "Build", "Windows", "Actions cleanup", "Linux"], start=1)]
        self.runs = {
            1: [self.source, run(99, "Release", conclusion="failure"),
                run(101, "Release", "2026-10-20T11:00:00Z"), run(102, "Release", status="in_progress"),
                run(103, "Release")],
            2: [run(50, "Build"), run(51, "Build", status="queued")],
            3: [run(70, "Windows")],
            4: [run(899, "Actions cleanup"), self.current, run(901, "Actions cleanup", status="queued")],
            5: [run(80, "Linux")],
        }
        self.deleted = []

    def get(self, endpoint):
        if endpoint == "actions/runs/100":
            return self.source
        if endpoint == "actions/runs/900":
            return self.current
        if endpoint.startswith("releases/tags/"):
            return self.release
        raise AssertionError(endpoint)

    def pages(self, endpoint, key):
        if endpoint == "actions/workflows":
            return iter(self.workflows)
        if endpoint == "actions/caches":
            return iter([{"id": 1}, {"id": 2}])
        return iter(self.runs[int(endpoint.split("/")[2])])

    def delete(self, endpoint):
        self.deleted.append(endpoint)


class CleanupTest(unittest.TestCase):
    def test_only_saved_platform_and_android_debug_history_are_removed(self):
        api = FakeGitHub()
        cleanup.cleanup(api, 100, 900, apply=True)
        self.assertEqual(set(api.deleted), {"actions/runs/100", "actions/runs/99", "actions/runs/50",
                                           "actions/runs/899", "actions/caches/1", "actions/caches/2"})

    def test_dry_run_does_not_delete(self):
        api = FakeGitHub()
        self.assertTrue(cleanup.cleanup(api, 100, 900))
        self.assertEqual(api.deleted, [])

    def test_missing_empty_unfinished_or_other_commit_assets_keep_everything(self):
        original = FakeGitHub().release
        variants = []
        for change in [lambda r: r["assets"].pop(), lambda r: r["assets"][0].update(size=0),
                       lambda r: r["assets"][0].update(state="new"), lambda r: r.update(draft=True),
                       lambda r: r.update(target_commitish="b" * 40)]:
            release = copy.deepcopy(original)
            change(release)
            variants.append(release)
        for release in variants:
            api = FakeGitHub()
            api.release = release
            self.assertEqual(cleanup.cleanup(api, 100, 900, apply=True), [])
            self.assertEqual(api.deleted, [])

    def test_failed_running_branch_or_pull_request_build_is_never_cleaned(self):
        for change in [{"conclusion": "failure"}, {"status": "in_progress"}, {"head_branch": "work"},
                       {"event": "pull_request"}, {"name": "OpenWrt"}]:
            api = FakeGitHub()
            api.source.update(change)
            self.assertEqual(cleanup.cleanup(api, 100, 900, apply=True), [])
            self.assertEqual(api.deleted, [])

    def test_windows_and_linux_do_not_remove_android_runs(self):
        for name in ["Windows", "Linux"]:
            api = FakeGitHub()
            api.source["name"] = name
            api.runs[3 if name == "Windows" else 5].append(api.source)
            tag, suffixes = cleanup.RELEASES[name]
            api.release["assets"] = [{"name": "installer" + suffix, "size": 10, "state": "uploaded"}
                                     for suffix in suffixes]
            cleanup.cleanup(api, 100, 900, apply=True)
            self.assertNotIn("actions/runs/50", api.deleted)
            self.assertIn("actions/runs/100", api.deleted)
            self.assertIn("actions/runs/70" if name == "Windows" else "actions/runs/80", api.deleted)

    def test_missing_release_does_not_delete(self):
        api = FakeGitHub()
        original = api.get

        def get(endpoint):
            if endpoint.startswith("releases/tags/"):
                raise subprocess.CalledProcessError(1, ["gh"], stderr="gh: Not Found (HTTP 404)")
            return original(endpoint)

        api.get = get
        self.assertEqual(cleanup.cleanup(api, 100, 900, apply=True), [])
        self.assertEqual(api.deleted, [])


if __name__ == "__main__":
    unittest.main()
