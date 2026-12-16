import os
import tempfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

# Import the service with isolated paths; CI runners need not have /var/lib permissions.
_IMPORT_STATE = tempfile.TemporaryDirectory()
os.environ["HODS_STATE_DIR"] = str(Path(_IMPORT_STATE.name) / "state")
os.environ["HODS_WORKSPACE_ROOT"] = str(Path(_IMPORT_STATE.name) / "workspaces")
os.environ["HODS_TOKEN_FILE"] = str(Path(_IMPORT_STATE.name) / "state" / "client.token")
os.environ["HODS_PAIRING_CODE_FILE"] = str(Path(_IMPORT_STATE.name) / "state" / "pairing.code")

from fastapi import HTTPException
from hods_agent import runtime


class HodsAgentSecurityTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        runtime.ROOT = self.root / "workspaces"
        runtime.ROOT.mkdir()
        runtime.STATE = self.root / "state"
        runtime.TOKEN_FILE = runtime.STATE / "client.token"
        runtime.EXPIRY_FILE = runtime.STATE / "client.expires"
        runtime.PAIR_FILE = runtime.STATE / "pairing.code"
        self.workspace = runtime.ROOT / str(uuid.uuid4())
        self.workspace.mkdir(parents=True)
        runtime.PROCESSES.clear()
        runtime.CANCEL_REQUESTED.clear()

    def tearDown(self):
        self.temp.cleanup()

    def request(self, action="CODE_CHANGE", parameters=None, approval="GENERATE"):
        approval = str(uuid.uuid4()) if approval == "GENERATE" else approval
        return runtime.Execution(
            schema_version=1,
            execution_id=str(uuid.uuid4()),
            task_id=str(uuid.uuid4()),
            project_id=str(uuid.uuid4()),
            operation_id=str(uuid.uuid4()),
            trace_id="trace-" + str(uuid.uuid4()),
            parent_operation_id=str(uuid.uuid4()),
            conversation_id="conversation-42",
            request_id="request-42",
            agent_id=runtime.AGENT_ID,
            action=action,
            workspace_ref=self.workspace.name,
            parameters=parameters or {},
            timeout_seconds=30,
            policy_snapshot={
                "policy_id": "project-policy",
                "policy_version": "1",
                "allowed_actions": [action],
                "approval_id": approval
            }
        )

    def test_workspace_rejects_path_traversal(self):
        with self.assertRaises(HTTPException):
            runtime.workspace("../outside")

    def test_file_path_rejects_parent_escape_and_dot(self):
        with self.assertRaises(HTTPException):
            runtime.safe_file(self.workspace, "../secret.txt")
        with self.assertRaises(HTTPException):
            runtime.safe_file(self.workspace, ".")

    def test_file_path_rejects_symlink_escape(self):
        outside = self.root / "outside"
        outside.mkdir()
        (self.workspace / "escape").symlink_to(outside, target_is_directory=True)
        with self.assertRaises(HTTPException):
            runtime.safe_file(self.workspace, "escape/secret.txt")

    def test_code_change_requires_approval(self):
        request = self.request(approval=None)
        with self.assertRaises(HTTPException) as raised:
            runtime.validate(request)
        self.assertEqual(403, raised.exception.status_code)

    def test_build_fails_closed_without_bubblewrap(self):
        (self.workspace / "gradlew").write_text("#!/bin/sh\\nexit 0\\n")
        with patch.object(runtime.shutil, "which", return_value=None):
            with self.assertRaisesRegex(RuntimeError, "sandbox is unavailable"):
                runtime.run_profile(self.workspace, "BUILD", 5, str(uuid.uuid4()))

    def test_code_change_records_real_diff_and_file(self):
        request = self.request(parameters={"edits": [{"path": "src/Hello.kt", "content": "fun hello() = 42\\n"}]})
        workspace = runtime.validate(request)
        runtime.execute(request, workspace)
        written = (workspace / "src" / "Hello.kt").read_text()
        self.assertEqual("fun hello() = 42\\n", written)
        with runtime.database() as conn:
            row = conn.execute("SELECT result,state FROM executions WHERE id=?", (request.execution_id,)).fetchone()
        result = __import__("json").loads(row["result"])
        self.assertEqual("SUCCEEDED", row["state"])
        self.assertEqual("SUCCEEDED", result["final_state"])
        self.assertEqual(request.trace_id, result["trace_id"])
        self.assertEqual(request.parent_operation_id, result["parent_operation_id"])
        self.assertEqual("conversation-42", result["conversation_id"])
        self.assertEqual("request-42", result["request_id"])
        self.assertEqual("src/Hello.kt", result["metrics"]["files"][0]["path"])
        self.assertIn("+fun hello()", result["metrics"]["files"][0]["diff"])
        self.assertTrue((runtime.STATE / "audit.jsonl").is_file())


if __name__ == "__main__":
    unittest.main()
