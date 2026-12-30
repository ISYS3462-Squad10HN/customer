from datetime import datetime, timezone
from pathlib import Path
import re
import unittest

from production_approval import NotApproved, describe, statement

ROOT = Path(__file__).resolve().parents[2]
RECORD = {"component": "web", "version": "v0.0.3", "commit": "a" * 40, "digest": "sha256:" + "b" * 64,
          "image": "ghcr.io/isys3462-squad10hn/customer-web", "tag": "web/v0.0.3", "run_id": 7}
RUN = {"id": 7, "run_attempt": 2, "head_branch": "web/v0.0.3", "actor": {"login": "publisher"},
       "triggering_actor": {"login": "rerunner"}}
RELEASE = {"tag_name": "web/v0.0.3", "author": {"login": "drafter"},
           "body": "## Notes\r\nCompatibility: rolling-compatible\r\n"}
SHOWN = {"component": "web", "version": "v0.0.3", "commit": "a" * 40, "digest": "sha256:" + "b" * 64,
         "compatibility": "rolling-compatible", "release_run": {"id": 7, "attempt": 2},
         "publishers": ["drafter", "publisher", "rerunner"]}
NOW = datetime(2026, 12, 24, 5, 30, tzinfo=timezone.utc)
THIS_RUN = {"id": 9, "attempt": 1}


def environment(reviewers=("octocat", "publisher"), bypass=False, **rule):
    people = [{"type": "User", "reviewer": {"login": login}} for login in reviewers]
    return {"name": "production", "can_admins_bypass": bypass, "protection_rules": [
        {"type": "required_reviewers", "prevent_self_review": True, "reviewers": people, **rule}]}


def review(login="octocat", state="approved", name="production"):
    return {"state": state, "environments": [{"name": name}], "user": {"login": login}}


class Describe(unittest.TestCase):
    def test_shows_the_exact_release_with_its_run_and_publishers(self):
        self.assertEqual(SHOWN, describe(RECORD, RUN, RELEASE))

    def test_release_that_cannot_roll_out_alone_is_never_put_up_for_approval(self):
        for notes in (None, "", "Compatibility: coordinated", "Compatibility: rolling-compatible\nCompatibility: no"):
            with self.subTest(notes), self.assertRaisesRegex(NotApproved, "ompatib"):
                describe(RECORD, RUN, RELEASE | {"body": notes})

    def test_run_or_notes_of_another_release_are_refused(self):
        for run, release in ((RUN | {"id": 8}, RELEASE), (RUN | {"head_branch": "web/v0.0.4"}, RELEASE),
                             (RUN, RELEASE | {"tag_name": "web/v0.0.4"})):
            with self.subTest(run=run, release=release), self.assertRaises(NotApproved):
                describe(RECORD, run, release)


class Statement(unittest.TestCase):
    def refuse(self, reason, rules=None, reviews=None, this_run=None):
        reviews = [review()] if reviews is None else reviews
        with self.assertRaisesRegex(NotApproved, reason):
            statement(SHOWN, rules or environment(), reviews, this_run or THIS_RUN, NOW)

    def test_names_the_release_the_approver_and_both_runs(self):
        self.assertEqual({"schema": 1, "environment": "production", **SHOWN, "approver": "octocat",
                          "approval_run": THIS_RUN, "approved_at": "2026-12-24T05:30:00Z"},
                         statement(SHOWN, environment(), [review()], THIS_RUN, NOW))

    def test_run_without_an_approval_is_refused(self):
        for reviews in ([], [review(state="rejected")], [review(state="pending")], [review(name="staging")]):
            with self.subTest(reviews):
                self.refuse("nobody", reviews=reviews)

    def test_repeated_run_is_refused_because_its_approval_may_be_old(self):
        self.refuse("again", this_run={"id": 9, "attempt": 2})

    def test_publisher_cannot_approve(self):
        self.refuse("published", reviews=[review("publisher")])
        self.refuse("published", rules=environment(("rerunner",)), reviews=[review("rerunner")])

    def test_approver_must_be_a_listed_reviewer(self):
        self.refuse("reviewer", reviews=[review("stranger")])

    def test_unprotected_environment_is_refused(self):
        for rules in (environment(()), environment(bypass=True), environment(prevent_self_review=False),
                      environment(type="branch_policy"), {"name": "production", "protection_rules": []}):
            with self.subTest(rules):
                self.refuse("environment", rules=rules)


class Workflow(unittest.TestCase):
    """The servers trust this workflow's signature, so its order and permissions matter."""

    def setUp(self):
        self.text = (ROOT / ".github/workflows/production-approval.yml").read_text(encoding="utf-8")
        jobs = self.text.partition("\njobs:\n")[2]
        self.jobs = dict(re.findall(r"(?ms)^  ([\w-]+):\n(.*?)(?=^  [\w-]+:\n|\Z)", jobs))

    def test_only_a_successful_release_or_a_person_starts_it_once_the_policy_is_accepted(self):
        self.assertEqual(["workflow_run", "workflow_dispatch"],
                         re.findall(r"(?m)^  (\w+):$", self.text.partition("\npermissions:")[0]))
        self.assertIn("""    if: >-
      false &&
      github.ref == 'refs/heads/main' &&
      (github.event_name == 'workflow_dispatch' ||
       (github.event.workflow_run.event == 'release' &&
        github.event.workflow_run.conclusion == 'success' &&
        github.event.workflow_run.head_repository.id == github.event.repository.id))
""", self.jobs["describe"])
        self.assertIn("\n    needs: describe\n", self.jobs["approve"])
        self.assertNotIn("\n    if:", self.jobs["approve"])

    def test_only_the_job_behind_the_protected_environment_can_sign(self):
        self.assertEqual({"describe", "approve"}, set(self.jobs))
        self.assertIn("\n    environment: production\n", self.jobs["approve"])
        rights = {name: re.search(r"\n    permissions:\n((?: {6}.*\n)+)", job)[1].split("\n")[:-1]
                  for name, job in self.jobs.items()}
        self.assertEqual({
            "describe": ["      actions: read", "      attestations: read", "      contents: read",
                         "      packages: read"],
            "approve": ["      actions: read", "      attestations: write", "      contents: read",
                        "      id-token: write", "      packages: read"]}, rights)
        self.assertIn("\npermissions:\n  contents: read\n\nenv:", self.text)

    def test_no_code_of_the_release_tag_runs(self):
        self.assertEqual(["${{ github.sha }}"] * 2, re.findall(r"(?m)^ +ref: (.*)$", self.text))

    def test_what_is_signed_is_what_the_approver_saw(self):
        self.assertIn("GITHUB_STEP_SUMMARY", self.jobs["describe"])
        self.assertIn("""          bash scripts/release/describe-release.sh
          printf 'shown=%s\\n' "$(cat shown.json)" >> "$GITHUB_OUTPUT"
""", self.jobs["describe"])
        self.assertIn("      shown: ${{ steps.release.outputs.shown }}\n", self.jobs["describe"])
        self.assertIn("          SHOWN: ${{ needs.describe.outputs.shown }}\n", self.jobs["approve"])
        self.assertEqual(2, self.jobs["approve"].count("SHOWN"))
        self.assertEqual(2, self.text.count("bash scripts/release/describe-release.sh"))
        steps = self.jobs["approve"]
        order = [steps.index(step) for step in (
            "          bash scripts/release/describe-release.sh\n",
            '          [[ "$(cat shown.json)" == "$SHOWN" ]]\n',
            '          gh api "repos/$GITHUB_REPOSITORY/environments/production" > environment.json\n',
            '          gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/approvals" > reviews.json\n',
            "          python3 -B scripts/release/production_approval.py approve shown.json environment.json"
            " reviews.json > approval.json\n",
            "          image=$(jq -er '.record.image' candidate.json)\n",
            "          digest=$(jq -er '.record.digest' candidate.json)\n",
            "          hash=${digest#sha256:}\n",
            '--preserve-digests "docker://$image@$digest" dir:image\n',
            "          printf '%s  image/manifest.json\\n' \"$hash\" | sha256sum --check\n",
            '"artifact=production-image-$RELEASE_RUN-$(jq -er .run_attempt run.json)"', "actions/attest@",
            "          subject-name: ${{ steps.release.outputs.image }}\n",
            "          subject-digest: ${{ steps.release.outputs.digest }}\n",
            "          predicate-path: approval.json\n", "actions/upload-artifact@",
            "          path: |\n            candidate.json\n            evidence/\n"
            "            image/\n          if-no")]
        self.assertEqual(sorted(order), order)
        self.assertEqual(self.text.count("run: |"), self.text.count("set -euo pipefail"))

    def test_the_release_is_verified_before_it_is_described(self):
        script = (ROOT / "scripts/release/describe-release.sh").read_text(encoding="utf-8")
        self.assertEqual("""set -euo pipefail
: "${RELEASE_RUN:?}" "${GITHUB_REPOSITORY:?}"
[[ "$RELEASE_RUN" =~ ^[0-9]+$ ]]
python3 -B scripts/release/verify-bootstrap-set.py --service-run "$RELEASE_RUN" > candidate.json
gh api "repos/$GITHUB_REPOSITORY/actions/runs/$RELEASE_RUN" > run.json
gh api "repos/$GITHUB_REPOSITORY/releases/tags/$(jq -er .record.tag candidate.json)" > release.json
python3 -B scripts/release/production_approval.py describe candidate.json run.json release.json > shown.json
""", re.sub(r"(?m)^#.*\n", "", script))

    def test_the_signed_type_is_the_one_the_servers_accept(self):
        server = (ROOT / "scripts/deploy/production/apply.py").read_text(encoding="utf-8")
        kind = re.search(r'APPROVAL_TYPE = "([^"]+)"', server)[1]
        self.assertIn(f"predicate-type: {kind}\n", self.text)
        self.assertIn("evidence/$hash.approval.json", self.text)

    def test_approved_image_is_not_kept_longer_than_the_approval_counts(self):
        self.assertEqual(["1"], re.findall(r"retention-days: (\d+)", self.text))


if __name__ == "__main__":
    unittest.main()
