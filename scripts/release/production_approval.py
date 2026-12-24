"""Describe a release for its approver, then turn the approval into the statement that production-approval.yml signs.

The production servers trust that signature, so this refuses whatever they should not deploy.
"""
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import sys

from production_poll import rolls_out_alone

ENVIRONMENT = "production"


class NotApproved(Exception):
    pass


def require(value, reason):
    if not value:
        raise NotApproved(reason)


def describe(record, run, release):
    """List what the approver sees and the servers check. A later difference voids the approval."""
    require(run["id"] == record["run_id"] and record["tag"] == run["head_branch"] == release["tag_name"],
            "the build run or the notes belong to another release")
    require(rolls_out_alone(release["body"]), "the notes do not say 'Compatibility: rolling-compatible'")
    # The draft, its publication and the latest build can come from three people. None of them may approve it.
    return {**{key: record[key] for key in ("component", "version", "commit", "digest")},
            "compatibility": "rolling-compatible", "release_run": {"id": run["id"], "attempt": run["run_attempt"]},
            "publishers": sorted({release["author"]["login"], run["actor"]["login"], run["triggering_actor"]["login"]})}


def statement(shown, environment, reviews, this_run, now):
    # GitHub lists the approvals of all attempts together, without dates.
    require(this_run["attempt"] == 1, "a repeated run may hold an old approval, so start the workflow again instead")
    # GitHub creates a missing environment by itself, without protection, and then runs the job at once.
    rule = next((rule for rule in environment["protection_rules"] if rule["type"] == "required_reviewers"), {})
    reviewers = {row["reviewer"]["login"] for row in rule.get("reviewers", []) if row["type"] == "User"}
    require(reviewers and rule.get("prevent_self_review") is True and environment.get("can_admins_bypass") is False,
            f"the {ENVIRONMENT} environment needs named reviewers, no self-review and no administrator bypass")
    approver = next((row["user"]["login"] for row in reviews if row["state"] == "approved"
                     and any(item["name"] == ENVIRONMENT for item in row["environments"])), None)
    require(approver, "nobody approved this run")
    require(approver in reviewers, f"{approver} is not a reviewer of the {ENVIRONMENT} environment")
    require(approver not in shown["publishers"], f"{approver} published this release")
    return {"schema": 1, "environment": ENVIRONMENT, **shown, "approver": approver, "approval_run": this_run,
            "approved_at": now.strftime("%Y-%m-%dT%H:%M:%SZ")}


def main():
    command, *paths = sys.argv[1:]
    first, second, third = (json.loads(Path(path).read_text(encoding="utf-8")) for path in paths)
    try:
        if command == "describe":
            result = describe(first["record"], second, third)
        else:
            this_run = {"id": int(os.environ["GITHUB_RUN_ID"]), "attempt": int(os.environ["GITHUB_RUN_ATTEMPT"])}
            result = statement(first, second, third, this_run, datetime.now(timezone.utc))
    except NotApproved as error:
        print(f"production approval refused: {error}", file=sys.stderr)
        return 1
    print(json.dumps(result, sort_keys=True, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
