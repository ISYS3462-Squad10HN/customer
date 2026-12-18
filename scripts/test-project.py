"""Offline checks for the Project 4 audit. No GitHub credentials needed."""

import runpy
import unittest
from pathlib import Path

audit = runpy.run_path(str(Path(__file__).with_name("check-project.py")))


def issue(body="", hours=None):
    return {"content": {"type": "Issue", "body": body}, "effort (hours)": hours}


class ProjectChecks(unittest.TestCase):
    def test_nested_rollup_and_shared_estimate(self):
        cards = {
            1: issue("Effort roll-up: #2, #3\r\n"),
            2: issue("Effort included in: #3"),
            3: issue(hours=5),
        }
        self.assertIsNone(audit["effort_error"](1, cards))
        cards[3]["effort (hours)"] = 0
        self.assertIn("#3", audit["effort_error"](1, cards))

    def test_invalid_rollups(self):
        for records in (
            {1: issue("Just a roll-up")},
            {1: issue("Effort included in: #2")},
            {1: issue("Effort roll-up: #2"), 2: issue("Effort included in: #1")},
            {1: issue("Effort roll-up: #2, #2"), 2: issue(hours=1)},
            {1: issue("Effort roll-up: #2", 3), 2: issue(hours=2)},
            {1: issue("Effort roll-up: #2"), 2: {"content": {"type": "PullRequest"}}},
        ):
            with self.subTest(records=records):
                self.assertIsNotNone(audit["effort_error"](1, records))

    def test_task_links(self):
        pr = {"closingIssuesReferences": []}
        for line in ("- Related #83, #96", "Refs #83", "Part of #83", "Tracks #83"):
            pr["body"] = line
            self.assertTrue(audit["linked_task"](pr, {83}, "org/repo"))
        for line in ("Related owner/other#83", "Unrelated #83", "<!-- Related #83 -->",
                     "Related #99", "Related https://github.com/other/repo/issues/83"):
            pr["body"] = line
            self.assertFalse(audit["linked_task"](pr, {83}, "org/repo"))
        pr["closingIssuesReferences"] = [{"number": 83, "url": "https://github.com/org/repo/issues/83"}]
        self.assertTrue(audit["linked_task"](pr, {83}, "org/repo"))
        self.assertFalse(audit["linked_task"](pr, {83}, "another/repo"))

    def test_review_evidence(self):
        review = {"state": "APPROVED", "author": {"login": "peer"}, "commit": {"oid": "head"}}
        pr = {"isDraft": False, "author": {"login": "owner"}, "headRefOid": "head", "reviews": [review]}
        self.assertTrue(audit["approved"](pr))
        self.assertFalse(audit["approved"]({**pr, "isDraft": True}))
        self.assertFalse(audit["approved"]({**pr, "headRefOid": "new"}))
        for name in ("owner", "app/bot", "example[bot]"):
            self.assertFalse(audit["approved"]({**pr, "reviews": [{**review, "author": {"login": name}}]}))
        for state in ("DISMISSED", "CHANGES_REQUESTED"):
            self.assertFalse(audit["approved"]({**pr, "reviews": [review, {**review, "state": state}]}))

    def test_active_task_cannot_skip_tracking(self):
        missing = audit["check_issue"]({"number": 1, "body": "", "labels": []}, {}, "Review", {1: issue()})
        self.assertIn("set assignees, deadline", missing)
        self.assertIn("set Peer reviewer", missing)
        self.assertIn("add a Definition of Done checklist", missing)
        self.assertIn("add an area label", missing)


if __name__ == "__main__":
    unittest.main()
