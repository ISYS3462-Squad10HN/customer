"""Pick the most recent suitable green ancestor, never a failed push."""
import os
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "release"))
from testing_poll import Github, REPOSITORY, SHA, get_proof, valid_run  # noqa: E402


def select(github, current, workflow, ancestor):
    # One bounded run page is enough: absence becomes a safe full build.
    for run in github.runs(workflow, None):
        sha = run["head_sha"]
        if sha == current or not SHA.fullmatch(sha):
            continue
        if not valid_run(run, workflow) or not ancestor(sha, current):
            continue
        if get_proof(github, run, required=False):
            return sha
    return ""


def ancestor(base, head):
    return subprocess.run(["git", "merge-base", "--is-ancestor", base, head],
                          check=False, stdout=subprocess.DEVNULL,
                          stderr=subprocess.DEVNULL).returncode == 0


def documentation_only(before, current):
    """Only skip an exact, known push containing report/documentation edits."""
    if (not SHA.fullmatch(before) or before == current or not ancestor(before, current)):
        return False
    changed = subprocess.run(
        ["git", "diff", "--no-ext-diff", "--no-renames", "--name-only", "-z", before, current, "--"],
        check=False, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
    )
    if changed.returncode or not changed.stdout.endswith(b"\0"):
        return False
    names = changed.stdout[:-1].split(b"\0")
    # The generated root changelog and Markdown in these known documentation
    # trees are safe to suppress. Unknown paths, moves involving runtime, and
    # mixed runtime changes still build normally.
    return all(p == b"CHANGELOG.md" or
               (p.startswith((b"docs/", b"architecture/", b"verification/"))
                and p.endswith(b".md")) for p in names)


def choose_base(env, current, open_api=Github):
    if env["GITHUB_EVENT_NAME"] != "push":
        return False, ""
    before = env.get("CI_PUSH_BEFORE", "")
    if documentation_only(before, current):
        return True, ""
    if env.get("ROOMSCANNER_TESTING_ENABLED") != "true":
        if SHA.fullmatch(before) and before != current and ancestor(before, current):
            return False, before
    elif env.get("ROOMSCANNER_TESTING_FULL") != "true":
        api = open_api(env["CI_READ_TOKEN"])
        return False, select(api, current, api.workflow_id(), ancestor)
    return False, ""


if __name__ == "__main__":
    current = os.environ["GITHUB_SHA"]
    if not SHA.fullmatch(current) or os.environ["GITHUB_REPOSITORY"] != REPOSITORY:
        raise SystemExit("invalid CI repository/revision")
    docs_only, base = choose_base(os.environ, current)
    # API/authentication errors fail CI instead of silently promoting a fallback.
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="ascii") as out:
        print(f"sha={base}", file=out)
        print(f"docs_only={str(docs_only).lower()}", file=out)
