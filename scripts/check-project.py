"""Report Customer Portal Project mismatches using the authenticated GitHub CLI."""

import json
import re
import subprocess


ORG = "ISYS3462-Squad10HN"
REPO = f"{ORG}/customer"
PROJECT = "4"
ITEM_LIMIT = "1000"
REVIEW_STAGES = {"Review", "Staging", "Deployment"}
OPEN_STAGES = REVIEW_STAGES | {
    "Product Backlog", "Sprint Backlog", "In-Progress", "Documentation",
}
CHECKBOX = re.compile(r"(?m)^\s*[-*]\s+\[[ xX]\]\s+")
RELATED = re.compile(r"(?im)^[ \t]*(?:related|part of|tracks)\b[^\n]*")
ISSUE_REFERENCE = re.compile(r"(?<![\w/])#(\d+)\b")


def github(*args):
    output = subprocess.check_output(["gh", *args], encoding="utf-8")
    return json.loads(output)


def check_issue(issue, card, stage):
    if "standup" in {label["name"] for label in issue["labels"]}:
        return [] if stage == "Documentation" else ["put the stand-up in Documentation"]
    if stage == "Product Backlog":
        return []

    fields = {name.strip().casefold(): value for name, value in card.items()}
    missing = [name for name in ("assignees", "deadline") if not fields.get(name)]
    if not (fields.get("effort (hours)") or fields.get("estimate")):
        missing.append("effort (hours) or estimate")
    problems = [f"set {', '.join(missing)}"] if missing else []
    if not CHECKBOX.search(issue["body"] or ""):
        problems.append("add a Definition of Done checklist")
    if stage in REVIEW_STAGES and not card.get("peer reviewer"):
        problems.append("set Peer reviewer")
    return problems


def main():
    items = github("project", "item-list", PROJECT, "--owner", ORG, "--limit", ITEM_LIMIT, "--format", "json")
    if items["totalCount"] > len(items["items"]):
        raise SystemExit("The Project response was incomplete.")
    cards = {
        item["content"]["number"]: item for item in items["items"]
        if item.get("repository") == f"https://github.com/{REPO}"
        and item["content"]["type"] in {"Issue", "PullRequest"}
    }
    issues = [
        item
        for page in github("api", f"repos/{REPO}/issues?state=open&per_page=100", "--paginate", "--slurp")
        for item in page
        if "pull_request" not in item
    ]
    prs = github(
        "pr", "list", "--repo", REPO, "--state", "open", "--limit", ITEM_LIMIT, "--json",
        "number,url,body,isDraft,closingIssuesReferences,headRefOid,reviews,milestone",
    )
    if len(prs) == int(ITEM_LIMIT):
        raise SystemExit("The open PR list may be incomplete.")
    open_issues = {issue["number"] for issue in issues}
    problems = []
    for entry in issues + prs:
        number = entry["number"]
        card = cards.get(number)
        if card is None:
            problems.append(f"#{number} is missing from Project {PROJECT}")
            continue
        stage = card.get("stage")
        if stage not in OPEN_STAGES:
            problems.append(f"#{number} needs an open Stage (current: {stage})")
            continue
        expected = {"In Progress", "Todo"} if stage == "Documentation" else (
            {"Todo"} if stage in {"Product Backlog", "Sprint Backlog"} else {"In Progress"}
        )
        if card.get("status") not in expected:
            problems.append(f"#{number} Status disagrees with {stage}")
        if not entry.get("milestone"):
            problems.append(f"#{number} needs a milestone")
        if "isDraft" not in entry:
            problems.extend(f"#{number}: {problem}" for problem in check_issue(entry, card, stage))
            continue

        native_links = entry["closingIssuesReferences"]
        related = {
            int(reference)
            for line in RELATED.findall(entry["body"] or "")
            for reference in ISSUE_REFERENCE.findall(line)
        }
        if not native_links and not related.intersection(open_issues):
            problems.append(f"#{number} needs a linked task or an open Related issue")
        if stage in {"Staging", "Deployment"}:
            latest = {
                review["author"]["login"]: review for review in entry["reviews"]
                if review["author"] and review["state"] in {"APPROVED", "CHANGES_REQUESTED", "DISMISSED"}
            }
            approved = any(
                review["state"] == "APPROVED"
                and (review["commit"] or {}).get("oid") == entry["headRefOid"]
                for review in latest.values()
            )
            if entry["isDraft"] or not approved:
                problems.append(f"#{number} needs approval of the current revision before {stage}")

    for problem in problems:
        print(problem)
    if problems:
        return 1
    print(f"Project {PROJECT}: checked {len(issues)} open issues and {len(prs)} open pull requests.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
