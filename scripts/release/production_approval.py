"""Turn the approval of this workflow run into the statement that production-approval.yml signs.

The production servers trust that signature, so this refuses a run that nobody approved.
"""
from datetime import datetime, timezone
import json
from pathlib import Path
import sys

ENVIRONMENT = "production"


class NotApproved(Exception):
    pass


def statement(record, environment, reviews, now):
    # GitHub creates a missing environment by itself, without reviewers, and then runs the job at once.
    if not any(rule["type"] == "required_reviewers" and rule.get("reviewers")
               for rule in environment["protection_rules"]):
        raise NotApproved(f"the {ENVIRONMENT} environment has no required reviewers")
    # The list also holds reviews of earlier attempts. GitHub only starts this job once this attempt is approved.
    approvers = sorted({row["user"]["login"] for row in reviews if row["state"] == "approved"
                        and any(item["name"] == ENVIRONMENT for item in row["environments"])})
    if not approvers:
        raise NotApproved("nobody approved this run")
    return {"schema": 1, "environment": ENVIRONMENT,
            **{key: record[key] for key in ("component", "version", "commit", "digest")},
            "approvers": approvers, "approved_at": now.strftime("%Y-%m-%dT%H:%M:%SZ")}


def main():
    candidate, environment, reviews = (json.loads(Path(path).read_text(encoding="utf-8")) for path in sys.argv[1:])
    try:
        print(json.dumps(statement(candidate["record"], environment, reviews, datetime.now(timezone.utc))))
    except NotApproved as error:
        print(f"production approval refused: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
