"""Offline checks for the Project 4 audit. No GitHub credentials needed."""

import runpy
import unittest
from pathlib import Path

audit = runpy.run_path(str(Path(__file__).with_name("check-project.py")))


def issue(body="", hours=None):
    return {"content": {"type": "Issue", "body": body}, "effort (hours)": hours}


class ProjectChecks(unittest.TestCase):
    def test_retrospective_requires_an_owned_meeting_record(self):
        meeting = {"title": "[RETROSPECTIVE] Sprint 1", "labels": [{"name": "documentation"}],
                   "body": "**Scheduled retrospective** **Attendance** **Decisions and action owners**"}
        stage = "Retrospective Meeting"
        self.assertEqual(audit["check_issue"](meeting, {"assignees": ["owner"]}, stage, {}), [])
        self.assertTrue(audit["check_issue"](meeting, {}, stage, {}))
        for change in ({"title": "Fix checkout"}, {"body": ""}, {"isDraft": False}, {"labels": []}):
            self.assertFalse(audit["retrospective"]({**meeting, **change}, stage))
        self.assertFalse(audit["retrospective"](meeting, "Review"))

    def test_bad_rows_do_not_stop_later_checks(self):
        cycle = next(iter(audit["CYCLES"]))
        cards = {
            i: {**issue(hours=h), "estimate": 1, "assignees": ["owner"],
                "deadline": "2026-12-18", "m2 Cycle": label}
            for i, (h, label) in enumerate([(0.5, cycle), (2, "Renamed sprint"), (1, cycle)], 1)
        }
        results = {}
        for number, card in cards.items():
            task = {"number": number, "labels": [{"name": "milestone-2"}], "body": "- [ ] Test"}
            results[number] = audit["check_issue"](task, card, "In-Progress", cards)
        self.assertIn("at least 1h", " ".join(results[1]))
        self.assertIn("unknown M2 Cycle Renamed sprint", results[2])
        self.assertEqual(results[3], [])

    def test_nonfinite_hours_without_an_estimate(self):
        for value in ("NaN", "inf", "-inf"):
            self.assertIn("finite", audit["size_error"](issue(hours=value)))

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
        pr = {"number": 9, "closingIssuesReferences": []}
        for line in ("- Related #83, #96", "Refs #83", "Part of #83", "Tracks #83"):
            pr["body"] = line
            self.assertIn(83, audit["task_links"](pr, {83}, "org/repo"))
        for line in ("Related owner/other#83", "Unrelated #83", "<!-- Related #83 -->",
                     "Related #99", "Related https://github.com/other/repo/issues/83"):
            pr["body"] = line
            self.assertEqual(audit["task_links"](pr, {83}, "org/repo"), set())
        pr["closingIssuesReferences"] = [{"number": 83, "url": "https://github.com/org/repo/issues/83"}]
        self.assertIn(83, audit["task_links"](pr, {83}, "org/repo"))
        self.assertNotIn(83, audit["task_links"](pr, {83}, "another/repo"))

    def test_other_repositories_are_not_tasks(self):
        pr = {"number": 9, "closingIssuesReferences": [], "body": (
            "Related #83 and [#96](https://github.com/org/customer/issues/96). "
            "[PMS #14](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/14) is proposed. "
            "API Contract #35 is stacked. PMS #16 stays.\n")}
        self.assertEqual(audit["task_links"](pr, {83, 96, 14, 16, 35}, "org/customer"), {83, 96})
        api = {"number": 9, "closingIssuesReferences": [], "body": "Tracks API Contract #11 and Customer #98."}
        self.assertEqual(audit["task_links"](api, {11, 98}, "org/api-contract"), {11})

    def test_links_resolve_by_target(self):
        base = "https://github.com/org/customer/"
        pr = {"number": 9, "closingIssuesReferences": [], "isDraft": False, "reviews": [],
              "author": {"login": "owner"}, "headRefOid": "head", "body": (
                  f"Related [#249]({base}issues/250), [#96]({base}issues/96#issuecomment-1) and #83.\n"
                  f"Related [#83]({base}pull/83), [#14](https://github.com/org/api-contract/issues/14) "
                  "and [PMS #16](https://github.com/RMIT/pms-master/pull/16).\n")}
        self.assertEqual(audit["task_links"](pr, {83, 96, 249, 250, 14, 16}, "org/customer"), {250, 96, 83})
        tasks = {
            83: {"body": f"[#9]({base}pull/9) and the [review]({base}pull/9#pullrequestreview-1)"},
            96: {"body": "[API #9](https://github.com/org/api-contract/pull/9)"},
            250: {"body": f"[#9]({base}issues/9)"},
        }
        self.assertEqual(audit["check_pr"](pr, {"stage": "In-Progress"}, tasks, "org/customer"),
                         ["issue #96 does not link this PR back", "issue #250 does not link this PR back"])

    def test_a_leaf_counts_once_in_one_rollup(self):
        cards = {1: issue("Effort roll-up: #2, #3"), 2: issue("Effort roll-up: #4"),
                 3: issue("Effort roll-up: #4"), 4: issue(hours=5)}
        self.assertEqual(audit["effort_error"](1, cards), "#4 is counted twice in one roll-up")
        cards[3]["content"]["body"] = "Effort included in: #4"
        self.assertIsNone(audit["effort_error"](1, cards))

    def test_rollup_leaves_backlog_with_its_children(self):
        cards = {1: issue("Effort roll-up: #2, #3"), 2: issue(hours=2), 3: issue(hours=3)}
        cards[1].update(stage="Product Backlog", status="Todo")
        cards[2].update(stage="Sprint Backlog", status="Todo")
        cards[3].update(stage="Product Backlog", status="Todo")
        entry = {"number": 1, "body": "- [ ] deliver", "labels": [{"name": "backend"}]}
        self.assertEqual(audit["check_issue"](entry, cards[1], "Product Backlog", cards), [])
        cards[2].update(stage="In-Progress", status="In Progress")
        self.assertEqual(audit["check_issue"](entry, cards[1], "Product Backlog", cards),
                         ["roll-up parent is in Product Backlog while child #2 has started"])

    def test_open_pr_stage_and_backlink(self):
        pr = {"number": 9, "body": "Related #83", "closingIssuesReferences": [],
              "isDraft": True, "author": {"login": "owner"}, "headRefOid": "head", "reviews": []}
        tasks = {83: {"body": "Working PR: #9"}}
        self.assertEqual(audit["check_pr"](pr, {"stage": "In-Progress"}, tasks, "org/repo"), [])
        self.assertIn("later Stage", audit["check_pr"](pr, {"stage": "Sprint Backlog"}, tasks, "org/repo")[0])
        tasks[83]["body"] = "Working PR: <!-- #9 -->"
        self.assertEqual(audit["check_pr"](pr, {"stage": "In-Progress"}, tasks, "org/repo"),
                         ["issue #83 does not link this PR back"])
        tasks[83]["body"] = ""
        self.assertIn("before Staging", audit["check_pr"](pr, {"stage": "Staging"}, tasks, "org/repo")[-1])

    def test_estimate_size_follows_planned_hours(self):
        for hours, size in ((1, 1), (2, 2), (3, 3), (4, 3), (5, 5), (7, 5), (8, 8), (9, 8)):
            with self.subTest(hours=hours):
                self.assertIsNone(audit["size_error"]({"effort (hours)": hours, "estimate": size}))
                self.assertIn(f"set estimate {size} for {hours}h",
                              audit["size_error"]({"effort (hours)": hours, "estimate": size + 1}))
        for card in ({"estimate": 5}, {"effort (hours)": 5}, {"effort (hours)": "3 to 4"}):
            self.assertIsNone(audit["size_error"](card))

    def test_cycle_contains_the_deadline(self):
        task = {"number": 1, "body": "- [ ] deliver", "labels": [{"name": "milestone-2"}]}
        for cycle, deadline in (("Sprint 1 · Dec 8–21", "2026-12-20"),
                                ("Sprint 2 · Dec 22–Jan 4", "2027-01-04T00:00:00Z"),
                                ("Release · Jan 5–13", "2027-01-13"),
                                ("Stretch · after core acceptance", "2027-01-10")):
            with self.subTest(cycle=cycle):
                self.assertIsNone(audit["cycle_error"](task, {"m2 Cycle": cycle, "deadline": deadline}))
        self.assertEqual(audit["cycle_error"](task, {"m2 Cycle": "Sprint 1 · Dec 8–21", "deadline": "2027-01-04"}),
                         "M2 Cycle Sprint 1 · Dec 8–21 does not contain deadline 2027-01-04")
        self.assertEqual(audit["cycle_error"](task, {"deadline": "2027-01-04", "effort (hours)": 5}),
                         "set M2 Cycle from the deadline")
        for card in ({"deadline": "2027-01-04", "estimate": 5}, {"effort (hours)": 5},
                     {"m2 Cycle": "Sprint 2 · Dec 22–Jan 4"}):
            self.assertIsNone(audit["cycle_error"](task, card))
        task["labels"] = []
        self.assertIsNone(audit["cycle_error"](task, {"deadline": "2027-01-04", "effort (hours)": 5}))

    def test_board_mirrors_github(self):
        entry = {"milestone": {"title": "M2"}, "labels": [{"name": "backend"}], "assignees": [{"login": "a"}]}
        card = {"milestone": {"title": "M2"}, "labels": ["backend"], "assignees": ["a"]}
        self.assertEqual(audit["mirror_problems"]("org/repo#1", entry, card), [])
        card.update(labels=[], milestone=None)
        self.assertEqual(audit["mirror_problems"]("org/repo#1", entry, card), [
            "org/repo#1 milestone differ between GitHub (M2) and the Project (None)",
            "org/repo#1 labels differ between GitHub (['backend']) and the Project ([])",
        ])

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

    def test_stale_approval(self):
        def review(login, state, revision):
            return {"state": state, "author": {"login": login}, "commit": {"oid": revision}}

        pr = {"number": 9, "body": "", "closingIssuesReferences": [], "isDraft": False,
              "author": {"login": "owner"}, "headRefOid": "abcdef123456",
              "reviews": [review("peer", "APPROVED", "abcdef123456")]}

        def checks():
            return audit["check_pr"](pr, {"stage": "Review"}, {}, "org/customer")

        self.assertEqual(checks(), ["needs a linked task or an open Related issue"])
        pr["reviews"].append(review("other", "CHANGES_REQUESTED", "abcdef123456"))
        self.assertEqual(checks(), ["needs a linked task or an open Related issue"])
        pr["headRefOid"] = "0abcdef12345"
        self.assertEqual(checks(), ["needs a linked task or an open Related issue",
                                    "approval covers abcdef1, not head 0abcdef"])

    def test_unrelated_checkbox_cannot_satisfy_definition_of_done(self):
        check = audit["has_checklist"]
        body = "- [x] setup\n## Definition of Done\n{}\n## Notes\n- [ ] ask owner"
        self.assertFalse(check(body.format("Pending")))
        self.assertFalse(check(body.format("<!--\n- [x] template\n-->")))
        self.assertFalse(check(body.format("```md\n- [x] sample\n```")))
        self.assertTrue(check(body.format("### Verification\n- [ ] verify on staging")))
        self.assertTrue(check("- [ ] unstructured legacy issue"))

    def test_fenced_checkboxes_do_not_count(self):
        check = audit["has_checklist"]
        heading = "## Definition of Done\n"
        for marker in ("`", "~"):
            opening = marker * 4 + "markdown\n"
            for invalid in (marker * 3, marker * 4 + "text", "    " + marker * 4,
                            "~" * 5 if marker == "`" else "`" * 5):
                example = heading + opening + invalid + "\n- [ ] example only\n"
                self.assertFalse(check(example))
                self.assertFalse(check(example + marker * 3 + "\n" + marker * 4))
                self.assertTrue(check(example + "  " + marker * 5 + "  \n- [ ] real work"))

    def test_active_task_cannot_skip_tracking(self):
        missing = audit["check_issue"]({"number": 1, "body": "", "labels": []}, {}, "Review", {1: issue()})
        self.assertIn("set assignees, deadline", missing)
        self.assertIn("set Peer reviewer", missing)
        self.assertIn("add a Definition of Done checklist", missing)
        self.assertIn("add an area label", missing)


if __name__ == "__main__":
    unittest.main()
