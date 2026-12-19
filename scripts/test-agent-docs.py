import runpy
import unittest
from pathlib import Path

rules = runpy.run_path(str(Path(__file__).with_name("check-agent-docs.py")))


class ContributorGuideTest(unittest.TestCase):
    def setUp(self):
        self.files = {p: (rules["ROOT"] / p).read_text(encoding="utf-8") for p in rules["REQUIRED"]}

    def errors(self):
        return rules["check"](set(self.files), self.files.__getitem__)

    def test_broken_nested_link(self):
        path = "apps/web/CONTEXT.md"
        self.files[path] = "[missing](../../broken-example.md)"
        self.assertTrue(any(path in error for error in self.errors()))

    def test_order(self):
        guide = rules["GUIDE"]
        self.files[guide] = self.files[guide].replace("**Assignment.**", "**Scope.**")
        self.assertIn("Restore the assignment-to-board preflight order", self.errors())

    def test_required_field(self):
        form = rules["FORM"]
        self.files[form] = self.files[form].replace("required: true", "required: false")
        self.assertIn("Missing required issue field: requirement-ids", self.errors())

    def test_superseded_organization_link(self):
        path = "docs/design/History.md"
        self.files[path] = "[board](https://github.com/orgs/ISYS3462-Group10HN/projects/4)"
        self.assertIn(f"{path}: use the current organization name", "\n".join(self.errors()))
        self.files[path] = self.files[path].replace(rules["SUPERSEDED_ORG"], "ISYS3462-Squad10HN/")
        self.assertFalse(any(path in error for error in self.errors()))


    def test_pp_review_requires_both_contacts(self):
        for path, owner in ((rules["GUIDE"], "@Quang6574"), (rules["TEMPLATE"], "@giabaoo420")):
            self.files[path] = self.files[path].replace(owner, "")
            self.assertIn(f"Keep both Provider Portal contacts in review instructions: {owner}", self.errors())


if __name__ == "__main__":
    unittest.main()
