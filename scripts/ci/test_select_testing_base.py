import os
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "release"))
from select_testing_base import select
from testing_source_mask import encode
from testing_poll import REPO_ID, REPOSITORY, WORKFLOW


class API:
    def runs(self, _, __):
        repo = {"id": REPO_ID, "full_name": REPOSITORY}
        common = {"status": "completed", "head_branch": "main", "run_attempt": 1,
                  "repository": repo, "head_repository": repo, "event": "push",
                  "workflow_id": 1, "path": WORKFLOW}
        return [{**common, "conclusion": "failure" if letter == "c" else "success",
                 "head_sha": letter * 40, "id": index}
                for index, letter in enumerate(("d", "c", "b", "a"), 1)]
    def jobs(self, run):
        return [{"name": "Testing source v2 / bootstrap / 511",
                 "conclusion": "success", "steps": [{"name": "Public source-only CI proof",
                                                      "conclusion": "success"}]}]


class Tests(unittest.TestCase):
    def test_ignores_unfinished_pending_failed_and_nonancestor(self):
        self.assertEqual(select(API(), "d" * 40, 1, lambda x, y: x == "a" * 40), "a" * 40)
    def test_no_trusted_ancestor_requires_full(self):
        self.assertEqual(select(API(), "d" * 40, 1, lambda x, y: False), "")
    def test_mask_matches_fixed_wire_order(self):
        self.assertEqual(encode({"java": [{"name": "commerce-service"}], "web": True}), 258)
        self.assertEqual(encode({"java": [], "web": False}), 0)
        with self.assertRaises(ValueError):
            encode({"java": [{"name": "provider-service"}], "web": False})


if __name__ == "__main__":
    unittest.main()
