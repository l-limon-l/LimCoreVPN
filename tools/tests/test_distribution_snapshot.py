import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "push-distribution-snapshot.sh"
BASH = str(Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Git/bin/bash.exe") if os.name == "nt" else shutil.which("bash")


class DistributionSnapshotTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.remote = self.root / "l-limon-l/LimCore-Android.git"
        self.repo = self.root / "checkout"
        self.remote.parent.mkdir()
        self.env = dict(os.environ, GIT_AUTHOR_NAME="Test", GIT_COMMITTER_NAME="Test",
                        GIT_AUTHOR_EMAIL="test@example.invalid", GIT_COMMITTER_EMAIL="test@example.invalid")
        self.git("init", "--bare", "--initial-branch=main", self.remote.as_posix())
        self.git("clone", self.remote.as_posix(), self.repo.as_posix())
        self.commit("old")
        self.git("push", "-u", "origin", "main", cwd=self.repo)
        self.commit("current")

    def git(self, *args, cwd=None):
        return subprocess.check_output(["git", *args], cwd=cwd, env=self.env,
                                       stderr=subprocess.PIPE, text=True).strip()

    def commit(self, contents):
        (self.repo / "installer.bin").write_text(contents)
        self.git("add", ".", cwd=self.repo)
        self.git("commit", "-m", contents, cwd=self.repo)

    def snapshot(self):
        return subprocess.run([BASH, SCRIPT.as_posix(), self.repo.as_posix()],
                              env=self.env, capture_output=True, text=True)

    def test_keeps_tree_and_only_one_commit(self):
        tree = self.git("rev-parse", "HEAD^{tree}", cwd=self.repo)
        result = self.snapshot()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.git("rev-parse", "HEAD^{tree}", cwd=self.repo), tree)
        self.assertEqual(self.git("rev-list", "--count", "HEAD", cwd=self.repo), "1")
        self.assertEqual(self.git("status", "--porcelain", cwd=self.repo), "")

    def test_concurrent_remote_change_is_preserved(self):
        expected = self.git("rev-parse", "origin/main", cwd=self.repo)
        new = subprocess.check_output(["git", "commit-tree", self.git("rev-parse", "HEAD^{tree}", cwd=self.repo),
                                       "-p", expected, "-m", "another publisher"], cwd=self.repo,
                                      env=self.env, text=True).strip()
        self.git("push", "origin", f"{new}:refs/heads/main", cwd=self.repo)
        # Restore the stale tracking ref to simulate another machine publishing concurrently.
        self.git("update-ref", "refs/remotes/origin/main", expected, cwd=self.repo)
        self.assertNotEqual(self.snapshot().returncode, 0)
        self.assertEqual(self.git("ls-remote", "origin", "refs/heads/main", cwd=self.repo).split()[0], new)

    def test_unexpected_repository_is_never_rewritten(self):
        self.git("remote", "set-url", "origin", (self.root / "source-code.git").as_posix(), cwd=self.repo)
        result = self.snapshot()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Refusing to rewrite", result.stderr)


if __name__ == "__main__":
    unittest.main()
