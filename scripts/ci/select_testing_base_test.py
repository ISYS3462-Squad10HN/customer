import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from select_testing_base import choose_base, documentation_only, get_proof
from testing_poll import Refused


class WorkflowConcurrency(unittest.TestCase):
    def test_main_validation_groups_by_event_and_revision_before_classification(self):
        path = Path(__file__).resolve().parents[2] / ".github/workflows/main-validation.yml"
        workflow = path.read_text(encoding="utf-8")
        # Inspect the actual top-level scheduler key, not a job or an example.
        group = workflow.split("\nconcurrency:\n", 1)[1].split("\njobs:", 1)[0]
        self.assertIn(
            "  group: customer-main-validation-${{ github.event_name }}-${{ github.sha }}",
            group.splitlines(),
        )


class Routing(unittest.TestCase):
    def setUp(self):
        self.origin = os.getcwd()
        self.work = tempfile.TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.addCleanup(os.chdir, self.origin)
        os.chdir(self.work.name)
        self.git("init", "-q")
        self.git("config", "user.name", "Testing fixture")
        self.git("config", "user.email", "fixture@example.test")
        self.base = self.commit("apps/web/src/app.ts")
        self.env = {"GITHUB_EVENT_NAME": "push", "CI_PUSH_BEFORE": self.base,
                    "ROOMSCANNER_TESTING_ENABLED": "true", "ROOMSCANNER_TESTING_FULL": "true",
                    "CI_READ_TOKEN": "fixture-no-network"}

    def git(self, *args):
        return subprocess.check_output(["git", *args], text=True).strip()

    def commit(self, path):
        p = Path(path)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text((p.read_text() if p.exists() else "") + "change\n")
        self.git("add", "--", path)
        self.git("commit", "-qm", f"change {path}")
        return self.git("rev-parse", "HEAD")

    def never(self, *_):
        self.fail("network selector called for scope with no need for GitHub")

    def test_docs_skip_even_with_testing_force_full(self):
        docs = self.commit("docs/api/M2-Feature-Audit.md")
        self.assertEqual(choose_base(self.env, docs, self.never), (True, ""))
        self.env["ROOMSCANNER_TESTING_ENABLED"] = "false"
        self.assertEqual(choose_base(self.env, docs, self.never), (True, ""))

    def test_root_changelog_refresh_skips_only_the_reviewed_documentation_scope(self):
        changelog = self.commit("CHANGELOG.md")
        self.assertEqual(choose_base(self.env, changelog, self.never), (True, ""))
        self.env["ROOMSCANNER_TESTING_FULL"] = "false"
        self.assertEqual(choose_base(self.env, changelog, self.never), (True, ""))
        self.env["ROOMSCANNER_TESTING_ENABLED"] = "false"
        self.assertEqual(choose_base(self.env, changelog, self.never), (True, ""))
        self.env["GITHUB_EVENT_NAME"] = "workflow_dispatch"
        self.assertEqual(choose_base(self.env, changelog, self.never), (False, ""))

    def test_changelog_mixed_with_runtime_or_unknown_file_never_skips(self):
        self.commit("CHANGELOG.md")
        app = self.commit("apps/web/src/app.ts")
        self.assertFalse(documentation_only(self.base, app))
        self.assertEqual(choose_base(self.env, app, self.never), (False, ""))
        self.env["CI_PUSH_BEFORE"] = app
        self.commit("CHANGELOG.md")
        unknown = self.commit("unknown/CHANGELOG.md")
        self.assertFalse(documentation_only(app, unknown))

    def test_runtime_rename_into_changelog_cannot_hide_a_deletion(self):
        self.git("mv", "apps/web/src/app.ts", "CHANGELOG.md")
        self.git("commit", "-qm", "remove runtime input")
        self.assertFalse(documentation_only(self.base, self.git("rev-parse", "HEAD")))

    def test_real_app_or_workflow_changes_remain_forced_full(self):
        docs = self.commit("docs/api/M2-Feature-Audit.md")
        self.env["CI_PUSH_BEFORE"] = docs
        app = self.commit("apps/web/src/app.ts")
        self.assertEqual(choose_base(self.env, app, self.never), (False, ""))
        self.env["CI_PUSH_BEFORE"] = app
        pipeline = self.commit(".github/workflows/main-validation.yml")
        self.assertEqual(choose_base(self.env, pipeline, self.never), (False, ""))

    def test_rebound_uses_earlier_green_proof_not_skipped_docs_head(self):
        app_pending = self.commit("services/commerce-service/src/main/App.java")
        self.commit("docs/api/M2-Feature-Audit.md")
        docs_head = self.commit("CHANGELOG.md")
        self.env["CI_PUSH_BEFORE"] = app_pending
        self.assertEqual(choose_base(self.env, docs_head, self.never), (True, ""))
        rebound = self.commit("apps/web/src/app.ts")
        self.env["CI_PUSH_BEFORE"] = docs_head
        self.env["ROOMSCANNER_TESTING_FULL"] = "false"
        class Api:
            def workflow_id(self):
                return 42
            def runs(self, *_):
                def run(sha, id_):
                    repo = {"id": 1464521760, "full_name": "ISYS3462-Squad10HN/customer"}
                    return {"id": id_, "run_attempt": 1, "path": ".github/workflows/main-validation.yml",
                            "workflow_id": 42, "event": "push", "head_branch": "main", "status": "completed",
                            "conclusion": "success", "repository": repo, "head_repository": repo, "head_sha": sha}
                return [run(docs_head, 2), run(base, 1)]
            def jobs(self, row):
                if row["id"] == 2:
                    return [{"name": "Testing source v2 / bootstrap / ", "conclusion": "skipped"}]
                return [{"name": f"Testing source v2 / bootstrap / 511", "conclusion": "success",
                         "steps": [{"name": "Public source-only CI proof", "conclusion": "success"}]}]
        base = self.base
        with self.assertRaises(Refused):
            get_proof(Api(), {"id": 2}, required=True)
        self.assertIsNone(get_proof(Api(), {"id": 2}, required=False))
        self.assertEqual(choose_base(self.env, rebound, lambda _: Api()), (False, base))
        self.assertIn("services/commerce-service/src/main/App.java", self.git("diff", "--name-only", base, rebound))

    def test_missing_or_zero_before_never_suppresses_recovery(self):
        docs = self.commit("docs/report.md")
        for missing in ("", "0" * 40, "1" * 40, docs):
            self.assertFalse(documentation_only(missing, docs))
            self.env["CI_PUSH_BEFORE"] = missing
            self.assertEqual(choose_base(self.env, docs, self.never), (False, ""))

    def test_manual_and_unknown_file_type_are_never_skipped(self):
        unknown = self.commit("docs/script.py")
        self.assertEqual(choose_base(self.env, unknown, self.never), (False, ""))
        self.env["GITHUB_EVENT_NAME"] = "workflow_dispatch"
        self.assertEqual(choose_base(self.env, unknown, self.never), (False, ""))

    def test_rename_from_runtime_to_docs_is_not_a_docs_only_change(self):
        self.git("mv", "apps/web/src/app.ts", "moved.md")
        Path("docs").mkdir()
        self.git("mv", "moved.md", "docs/moved.md")
        self.git("commit", "-qm", "remove old runtime input")
        self.assertFalse(documentation_only(self.base, self.git("rev-parse", "HEAD")))


if __name__ == "__main__":
    unittest.main(verbosity=2)
