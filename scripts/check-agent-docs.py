"""Offline contributor guide checks. Never fetch links or execute text from a PR."""

import posixpath
import re
import subprocess
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
GUIDE = "docs/M2-Agent-Workflow.md"
FORM = ".github/ISSUE_TEMPLATE/task_request.yml"
TEMPLATE = ".github/pull_request_template.md"
REQUIRED = ("AGENTS.md", "CLAUDE.md", "GEMINI.md", ".github/copilot-instructions.md",
            GUIDE, FORM, TEMPLATE)
ORDER = ["Assignment", "Contracts and decisions", "Issues and tasks", "Ownership", "Links", "Board and labels"]
SUPERSEDED_ORG = "ISYS3462-Group10HN/"
TEXT_SUFFIXES = {".md", ".yml", ".yaml", ".json", ".py", ".txt", ".xml", ".properties", ".toml"}
SELF = {"scripts/check-agent-docs.py", "scripts/test-agent-docs.py"}


def superseded_org(files, read):
    """The organization was renamed. Old links redirect until another owner takes the name."""
    return [f"{path}: use the current organization name in place of {SUPERSEDED_ORG.rstrip('/')}"
            for path in sorted(files - SELF)
            if Path(path).suffix in TEXT_SUFFIXES and SUPERSEDED_ORG in read(path)]


def check(files, read):
    missing = set(REQUIRED) - files
    if missing:
        return [f"Missing {path}" for path in sorted(missing)]
    errors = superseded_org(files, read)
    for entry in REQUIRED[1:4]:
        if "AGENTS.md" not in read(entry):
            errors.append(f"{entry} must route to AGENTS.md")
    if GUIDE not in read("AGENTS.md"):
        errors.append("Link the workflow from AGENTS.md")
    workflow = read(GUIDE)
    steps = re.findall(r"^\d+\. \*\*(.+?)\.\*\*", workflow, re.M)
    if steps[:len(ORDER)] != ORDER:
        errors.append("Restore the assignment-to-board preflight order")
    for term in ("Modern Web Guidance", "Taste", "independent reviewer", "Definition of Done", "rollback"):
        if term not in workflow or term not in read(TEMPLATE):
            errors.append(f"Missing workflow or PR evidence prompt: {term}")
    for owner in ("@Quang6574", "@giabaoo420"):
        if owner not in workflow or owner not in read(TEMPLATE):
            errors.append(f"Keep both Provider Portal contacts in review instructions: {owner}")
    form = re.split(r"^  - type:", read(FORM), flags=re.M)
    for name in ("requirement-ids", "ownership", "deadline", "effort", "dod"):
        if not any(re.search(rf"(?m)^    id: {name}\s*$", field)
                   and re.search(r"(?m)^      required: true\s*$", field) for field in form):
            errors.append(f"Missing required issue field: {name}")
    folders = {p.as_posix() for f in files for p in Path(f).parents}
    for path in sorted(files):
        if not (path in REQUIRED or Path(path).name in {"AGENTS.md", "CONTEXT.md"}
                or path.startswith("apps/web/src/shared/ui/README")):
            continue
        for target in re.findall(r"\]\(([^)\s]+)\)", read(path)):
            url = urlsplit(target)
            if url.scheme or url.netloc or not url.path:
                continue
            rel = posixpath.normpath(posixpath.join(posixpath.dirname(path), unquote(url.path)))
            if rel not in files and rel not in folders:
                errors.append(f"{path}: missing tracked target {target}")
    return errors


if __name__ == "__main__":
    tracked = set(subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT)
                  .decode("utf-8").split("\0")) - {""}

    def read(path):
        try:
            return (ROOT / path).read_text(encoding="utf-8")
        except UnicodeDecodeError:
            return ""

    errors = check(tracked, read)
    if errors:
        raise SystemExit("\n".join(errors))
    print("Contributor routing, preflight order, issue fields, review prompts, organization name "
          "and tracked links passed.")
