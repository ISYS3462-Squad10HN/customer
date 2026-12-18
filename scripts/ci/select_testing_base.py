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


if __name__ == "__main__":
    current = os.environ["GITHUB_SHA"]
    if not SHA.fullmatch(current) or os.environ["GITHUB_REPOSITORY"] != REPOSITORY:
        raise SystemExit("invalid CI repository/revision")
    base = ""
    if os.environ["GITHUB_EVENT_NAME"] == "push":
        if os.environ.get("ROOMSCANNER_TESTING_ENABLED") != "true":
            prev = os.environ.get("CI_PUSH_BEFORE", "")
            if SHA.fullmatch(prev) and ancestor(prev, current):
                base = prev
        elif os.environ.get("ROOMSCANNER_TESTING_FULL") != "true":
            api = Github(os.environ["CI_READ_TOKEN"])
            workflow = api.workflow_id()
            base = select(api, current, workflow, ancestor)
    # API/authentication errors fail CI instead of silently promoting a fallback.
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="ascii") as out:
        print(f"sha={base}", file=out)
