from datetime import datetime, timezone
from pathlib import Path
import re
import unittest

from production_approval import NotApproved, statement

ROOT = Path(__file__).resolve().parents[2]
RECORD = {"component": "web", "version": "v0.0.3", "commit": "a" * 40, "digest": "sha256:" + "b" * 64,
          "image": "ghcr.io/isys3462-squad10hn/customer-web", "tag": "web/v0.0.3"}
NOW = datetime(2026, 12, 24, 5, 30, tzinfo=timezone.utc)
PROTECTED = {"name": "production", "protection_rules": [{"type": "required_reviewers", "reviewers": [{}]}]}


def review(state="approved", environment="production", login="octocat"):
    return {"state": state, "environments": [{"name": environment}], "user": {"login": login}}


class Statement(unittest.TestCase):
    def test_names_the_exact_release_and_the_approver(self):
        self.assertEqual({"schema": 1, "environment": "production", "component": "web", "version": "v0.0.3",
                          "commit": "a" * 40, "digest": "sha256:" + "b" * 64, "approvers": ["octocat"],
                          "approved_at": "2026-12-24T05:30:00Z"}, statement(RECORD, PROTECTED, [review()], NOW))

    def test_a_rejection_can_be_followed_by_an_approval_in_any_order(self):
        reviews = [review("rejected", login="first"), review(login="second")]
        for order in (reviews, reviews[::-1]):
            self.assertEqual(["second"], statement(RECORD, PROTECTED, order, NOW)["approvers"])

    def test_run_without_an_approval_is_refused(self):
        for reviews in ([], [review("rejected")], [review("pending")], [review(environment="staging")]):
            with self.subTest(reviews), self.assertRaises(NotApproved):
                statement(RECORD, PROTECTED, reviews, NOW)

    def test_environment_without_reviewers_is_refused(self):
        for rules in ([], [{"type": "branch_policy"}], [{"type": "required_reviewers", "reviewers": []}]):
            with self.subTest(rules), self.assertRaises(NotApproved):
                statement(RECORD, {"name": "production", "protection_rules": rules}, [review()], NOW)


class Workflow(unittest.TestCase):
    """The servers trust this workflow's signature, so its order and permissions matter."""

    def setUp(self):
        self.text = (ROOT / ".github/workflows/production-approval.yml").read_text(encoding="utf-8")
        jobs = self.text.partition("\njobs:\n")[2]
        self.jobs = dict(re.findall(r"(?ms)^  ([\w-]+):\n(.*?)(?=^  [\w-]+:\n|\Z)", jobs))

    def test_only_a_successful_release_starts_it_once_the_policy_is_accepted(self):
        self.assertEqual(["workflow_run"], re.findall(r"(?m)^  (\w+):$", self.text.partition("\npermissions:")[0]))
        self.assertIn("""    if: >-
      false &&
      github.event.workflow_run.event == 'release' &&
      github.event.workflow_run.conclusion == 'success' &&
      github.event.workflow_run.head_repository.id == github.event.repository.id
""", self.jobs["describe"])
        self.assertIn("\n    needs: describe\n", self.jobs["approve"])
        self.assertNotIn("\n    if:", self.jobs["approve"])

    def test_only_the_job_behind_the_protected_environment_can_sign(self):
        self.assertEqual({"describe", "approve"}, set(self.jobs))
        self.assertIn("\n    environment: production\n", self.jobs["approve"])
        for right in ("id-token", "write"):
            self.assertNotIn(right, self.jobs["describe"])

    def test_no_code_of_the_release_tag_runs(self):
        self.assertEqual(["${{ github.sha }}"] * 2, re.findall(r"(?m)^ +ref: (.*)$", self.text))

    def test_what_is_signed_is_what_the_approver_saw(self):
        self.assertIn("GITHUB_STEP_SUMMARY", self.jobs["describe"])
        steps = self.jobs["approve"]
        order = [steps.index(step) for step in (
            '          [[ "$(jq -cS .record candidate.json)" == "$SHOWN" ]]\n',
            "          python3 -B scripts/release/production_approval.py candidate.json environment.json reviews.json"
            " > approval.json\n", "skopeo copy", "actions/attest@", "          predicate-path: approval.json\n",
            "actions/upload-artifact@")]
        self.assertEqual(sorted(order), order)
        self.assertEqual(self.text.count("run: |"), self.text.count("set -euo pipefail"))

    def test_the_signed_type_is_the_one_the_servers_accept(self):
        server = (ROOT / "scripts/deploy/production/apply.py").read_text(encoding="utf-8")
        kind = re.search(r'APPROVAL_TYPE = "([^"]+)"', server)[1]
        self.assertIn(f"predicate-type: {kind}\n", self.text)
        self.assertIn("evidence/$hash.approval.json", self.text)


if __name__ == "__main__":
    unittest.main()
