import tempfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

from hods_agent import runtime


class HodsAgentSecurityTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        runtime.ROOT = self.root
        runtime.STATE = self.root / "state"
        runtime.TOKEN_FILE = self.root / "client.token"
        runtime.EXPIRY_FILE = self.root / "client.expires"
        self.workspace = self.root / "project"
        self.workspace.mkdir()

    def tearDown(self):
        self.temp.cleanup()

    def test_workspace_rejects_path_traversal(self):
        with self.assertRaises(Exception):
            runtime.workspace("../outside")

    def test_file_path_rejects_parent_escape(self):
        with self.assertRaises(Exception):
            runtime.safe_file(self.workspace, "../secret.txt")

    def test_file_path_rejects_symlink_escape(self):
        outside = self.root / "outside"
        outside.mkdir()
        (self.workspace / "escape").symlink_to(outside, target_is_directory=True)
        with self.assertRaises(Exception):
            runtime.safe_file(self.workspace, "escape/secret.txt")

    def test_build_fails_closed_without_bubblewrap(self):
        (self.workspace / "gradlew").write_text("#!/bin/sh\nexit 0\n")
        with patch.object(runtime.shutil, "which", return_value=None):
            with self.assertRaisesRegex(RuntimeError, "sandbox is unavailable"):
                runtime.run_profile(self.workspace, "BUILD", 5, str(uuid.uuid4()))

    def test_agent_token_requires_unexpired_pairing(self):
        runtime.TOKEN_FILE.write_text("test-token")
        runtime.EXPIRY_FILE.write_text("1")
        self.assertEqual(runtime._token(), "")


if __name__ == "__main__":
    unittest.main()
