"""Check active RoomScanner cards without modifying GitHub. Run with Python 3.10+."""

import argparse
import json
import math
import re
import subprocess
import time

ORG = "ISYS3462-Squad10HN"
PROJECT = "4"
ITEM_LIMIT = "1000"
REVIEW_STAGES = {"Review", "Staging", "Deployment"}
OPEN_STAGES = REVIEW_STAGES | {
    "Product Backlog", "Sprint Backlog", "In-Progress", "Documentation",
}
STARTED_STAGES = REVIEW_STAGES | {"In-Progress", "Done"}
CHECKBOX = re.compile(r"(?m)^[ \t]*[-*]\s+\[[ xX]\]\s+")
RELATED = re.compile(r"(?im)^[ \t]*(?:[-*+][ \t]+)?(?:related|part of|tracks|refs)\b[^\n]*")
REFERENCE = re.compile(r"(?<![\w/])#(\d+)\b")
EFFORT = re.compile(r"^Effort (roll-up|included in): (#\d+(?:, #\d+)*)$", re.M)
# A qualified number such as "PMS #14" or "API Contract #35" belongs to another repository.
OTHER_REPOSITORY = {
    "customer": r"PMS|PP|Provider(?: Portal)?|API(?: Contract)?",
    "api-contract": r"PMS|PP|Provider(?: Portal)?|Customer|CP",
}
LINK = re.compile(r"\[([^\]]*)\]\((https?://[^)\s]+)\)")
SIZES = (1, 2, 3, 5, 8)
CYCLES = {  # Milestone 2 cycle option: first and last day of its window
    "Sprint 1 · Dec 8–21": ("2026-12-08", "2026-12-21"),
    "Sprint 2 · Dec 22–Jan 4": ("2026-12-22", "2027-01-04"),
    "Release · Jan 5–13": ("2027-01-05", "2027-01-13"),
}
STRETCH = "Stretch · after core acceptance"


def github(*args):
    for attempt in range(3):
        try:
            return json.loads(subprocess.check_output(["gh", *args], encoding="utf-8"))
        except (subprocess.CalledProcessError, json.JSONDecodeError):
            if attempt == 2:
                raise
            time.sleep(3 * (attempt + 1))


def has_estimate(card):
    for key in ("effort (hours)", "estimate"):
        try:
            hours = float(card.get(key))
        except (TypeError, ValueError, OverflowError):
            continue
        if math.isfinite(hours) and hours > 0:
            return True
    return False


def effort_error(number, cards, path=(), leaves=None, shared=False):
    """A parent cannot bypass estimation by merely calling itself a roll-up.

    LEAVES records each estimated leaf reached in one roll-up. An "included in" reference shares a leaf
    that is estimated elsewhere and cannot double count it."""
    leaves = {} if leaves is None else leaves
    if number in path:
        return f"circular effort reference to #{number}"
    card = cards.get(number)
    if not card or card["content"]["type"] != "Issue":
        return f"effort reference #{number} must be an issue on this board in the same repo"
    body = (card["content"].get("body") or "").replace("\r", "")
    refs = EFFORT.findall(body)
    if refs:
        if has_estimate(card) or len(refs) != 1:
            return f"choose one effort source on #{number} to avoid double counting"
        kind, targets = refs[0]
        children = [int(x) for x in REFERENCE.findall(targets)]
        if len(set(children)) != len(children) or (kind == "included in" and len(children) != 1):
            return f"invalid effort allocation on #{number}"
        for child in children:
            error = effort_error(child, cards, path + (number,), leaves, kind == "included in")
            if error:
                return error
        return None
    if not has_estimate(card):
        return f"set effort (hours) or estimate on #{number}"
    if shared:
        leaves.setdefault(number, "shared")
    elif leaves.get(number) == "claimed":
        return f"#{number} is counted twice in one roll-up"
    else:
        leaves[number] = "claimed"
    return None


def rollup_children(number, cards):
    body = ((cards.get(number) or {}).get("content") or {}).get("body") or ""
    refs = EFFORT.findall(body.replace("\r", ""))
    return [int(n) for n in REFERENCE.findall(refs[0][1])] if refs and refs[0][0] == "roll-up" else []


def started_children(number, cards):
    """Children of a roll-up whose work has started."""
    return [n for n in rollup_children(number, cards)
            if (cards.get(n) or {}).get("stage") in STARTED_STAGES
            or (cards.get(n) or {}).get("status") in {"In Progress", "Done"}]


def size_error(card):
    """Estimate is the largest size that does not exceed the planned hours."""
    try:
        hours = float(card.get("effort (hours)"))
    except (TypeError, ValueError, OverflowError):
        return None
    if not math.isfinite(hours) or hours < SIZES[0]:
        return f"planned hours must be finite and at least {SIZES[0]}h (current {hours:g})"
    try:
        estimate = float(card.get("estimate"))
    except (TypeError, ValueError, OverflowError):
        return None
    wanted = max(size for size in SIZES if size <= hours)
    return None if estimate == wanted else f"set estimate {wanted:g} for {hours:g}h (current {estimate:g})"


def cycle_error(issue, card):
    """A Milestone 2 task with planned hours sits in the cycle that contains its deadline."""
    if "milestone-2" not in {label["name"] for label in issue["labels"]}:
        return None
    cycle, deadline = card.get("m2 Cycle"), (card.get("deadline") or "")[:10]
    if cycle == STRETCH:
        return None
    if not cycle:
        try:
            hours = float(card.get("effort (hours)"))
        except (TypeError, ValueError, OverflowError):
            return None
        return "set M2 Cycle from the deadline" if deadline and hours > 0 else None
    if cycle not in CYCLES:
        return f"unknown M2 Cycle {cycle}"
    start, end = CYCLES[cycle]
    if deadline and not start <= deadline <= end:
        return f"M2 Cycle {cycle} does not contain deadline {deadline}"
    return None


def has_checklist(body):
    """Check explicit completion sections, with a heuristic for unstructured cards."""
    text = re.sub(r"<!--.*?-->", "", body, flags=re.S)
    visible_lines = []
    fence = None
    for line in text.splitlines():
        if fence is not None:
            if fence.fullmatch(line):
                fence = None
            continue
        opener = re.match(r"^ {0,3}(`{3,}|~{3,})(.*)$", line)
        if opener and not (opener[1][0] == "`" and "`" in opener[2]):
            marker = opener[1]
            fence = re.compile(r" {0,3}" + marker[0] + "{%d,}" % len(marker) + r"[ \t]*")
            continue
        visible_lines.append(line)
    text = "\n".join(visible_lines)
    headings = list(re.finditer(r"(?m)^(#{1,6})[ \t]+(.+)$", text))
    for heading in headings:
        if re.match(r"definition of done\b", heading[2].strip("* \r"), re.I):
            end = next((h.start() for h in headings if h.start() > heading.start()
                        and len(h[1]) <= len(heading[1])), len(text))
            return bool(CHECKBOX.search(text[heading.end():end]))
    return bool(CHECKBOX.search(text))


def retrospective(issue, stage):
    return (
        stage == "Retrospective Meeting"
        and "pull_request" not in issue and "isDraft" not in issue
        and issue.get("title", "").startswith("[RETROSPECTIVE]")
        and any(label["name"] == "documentation" for label in issue["labels"])
        and all(marker in (issue.get("body") or "") for marker in (
            "**Scheduled retrospective**", "**Attendance**", "**Decisions and action owners**"
        ))
    )


def check_issue(issue, card, stage, cards):
    problems = []
    labels = {label["name"] for label in issue["labels"]}
    if not labels:
        problems.append("add an area label")
    if retrospective(issue, stage):
        return [] if card.get("assignees") else ["assign a meeting owner"]
    if "standup" in labels:
        return [] if stage == "Documentation" else ["put the stand-up in Documentation"]
    if stage in {"Product Backlog", "Sprint Backlog"}:
        problems.extend(f"roll-up parent is in {stage} while child #{n} has started"
                        for n in started_children(issue["number"], cards))
    if stage == "Product Backlog":
        return problems
    missing = [name for name in ("assignees", "deadline") if not card.get(name)]
    if missing:
        problems.append(f"set {', '.join(missing)}")
    error = effort_error(issue["number"], cards)
    if error:
        problems.append(error)
    problems += [p for p in (size_error(card), cycle_error(issue, card)) if p]
    if not has_checklist(issue["body"] or ""):
        problems.append("add a Definition of Done checklist")
    if stage in REVIEW_STAGES and not card.get("peer reviewer"):
        problems.append("set Peer reviewer")
    return problems


def local_numbers(text, repo, kind):
    """Numbers of this repository's issues or pull requests that TEXT names.

    A markdown link counts by its target and resource type, never by its caption. A qualified number such
    as "PMS #14" belongs to another repository. A bare #N is local shorthand."""
    target = re.compile(rf"https://github\.com/{re.escape(repo)}/(issues|pull)/(\d+)(?:[/#?][^\s]*)?",
                        re.IGNORECASE)

    def resolve(match):
        found = target.match(match[2].rstrip(".,;"))
        return f" #{found[2]} " if found and found[1].lower() == kind else " "

    text = LINK.sub(resolve, text or "")
    other = OTHER_REPOSITORY.get(repo.rpartition("/")[2], "PMS")
    return {int(n) for n in REFERENCE.findall(re.sub(rf"\b(?:{other}) #\d+\b", "", text))}


def task_links(pr, open_issues, repo):
    """Open tasks in this repository that the PR names by closing reference or link line."""
    links = {link["number"] for link in pr["closingIssuesReferences"]
             if link.get("number") in open_issues
             and link.get("url", "").startswith(f"https://github.com/{repo}/issues/")}
    body = visible(pr["body"])
    links.update(n for line in RELATED.findall(body) for n in local_numbers(line, repo, "issues"))
    return links & open_issues


def visible(text):
    return re.sub(r"<!--.*?-->", "", text or "", flags=re.S)


def mirror_problems(tag, entry, card):
    """GitHub feeds milestone, labels and assignees to the Project until one side is edited."""
    problems = []
    for name, repository, project in (
        ("milestone", (entry.get("milestone") or {}).get("title"),
         (card.get("milestone") or {}).get("title")),
        ("labels", sorted(label["name"] for label in entry["labels"]), sorted(card.get("labels") or [])),
        ("assignees", sorted(a["login"] for a in entry.get("assignees") or []),
         sorted(card.get("assignees") or [])),
    ):
        if repository != project:
            problems.append(f"{tag} {name} differ between GitHub ({repository}) and the Project ({project})")
    return problems


def check_pr(pr, card, tasks, repo):
    stage = card.get("stage")
    problems = []
    if stage in {"Product Backlog", "Sprint Backlog"}:
        problems.append("an open PR has started; use In-Progress or a later Stage")
    links = task_links(pr, set(tasks), repo)
    if not links:
        problems.append("needs a linked task or an open Related issue")
    for number in sorted(links):
        if pr["number"] not in local_numbers(visible(tasks[number]["body"]), repo, "pull"):
            problems.append(f"issue #{number} does not link this PR back")
    if stage in {"Staging", "Deployment"} and not approved(pr):
        problems.append(f"needs independent current-head approval before {stage}")
    stale = stale_approval(pr)
    if stale:
        problems.append(f"approval covers {stale}, not head {pr['headRefOid'][:7]}")
    return problems


def latest_reviews(pr):
    """Each human reviewer's latest approval, change request or dismissal. The author and bots do not count."""
    author = (pr.get("author") or {}).get("login")
    latest = {}
    for review in pr["reviews"]:
        login = (review.get("author") or {}).get("login", "")
        if not login or login == author or login.startswith("app/") or login.endswith("[bot]"):
            continue
        if review["state"] in {"APPROVED", "CHANGES_REQUESTED", "DISMISSED"}:
            latest[login] = review
    return latest


def approved(pr):
    latest = latest_reviews(pr)
    return (not pr["isDraft"]
            and not any(r["state"] == "CHANGES_REQUESTED" for r in latest.values())
            and any(r["state"] == "APPROVED"
                    and (r.get("commit") or {}).get("oid") == pr["headRefOid"]
                    for r in latest.values()))


def stale_approval(pr):
    """The short revision of a human approval when none covers the head."""
    revisions = [(r.get("commit") or {}).get("oid") for r in latest_reviews(pr).values()
                 if r["state"] == "APPROVED"]
    if pr["headRefOid"] in revisions or not revisions:
        return ""
    return (revisions[-1] or "")[:7]


def check_repo(repo, items):
    cards = {
        item["content"]["number"]: item for item in items
        if item.get("repository") == f"https://github.com/{repo}"
        and item["content"]["type"] in {"Issue", "PullRequest"}
    }
    issues = [
        item for page in github("api", f"repos/{repo}/issues?state=open&per_page=100",
                                "--paginate", "--slurp")
        for item in page if "pull_request" not in item
    ]
    prs = github(
        "pr", "list", "--repo", repo, "--state", "open", "--limit", ITEM_LIMIT, "--json",
        "number,url,body,isDraft,closingIssuesReferences,headRefOid,author,reviews,milestone,"
        "labels,assignees",
    )
    if len(prs) == int(ITEM_LIMIT):
        raise SystemExit("The open PR list may be incomplete.")
    tasks = {issue["number"]: issue for issue in issues}
    problems = []
    for entry in issues + prs:
        num = entry["number"]
        tag = f"{repo}#{num}"
        card = cards.get(num)
        if card is None:
            problems.append(f"{tag} missing from Project {PROJECT}")
            continue
        stage = card.get("stage")
        meeting = retrospective(entry, stage)
        if stage not in OPEN_STAGES and not meeting:
            problems.append(f"{tag} needs an open Stage (current: {stage})")
        else:
            expected = {"In Progress", "Todo"} if meeting or stage == "Documentation" else (
                {"Todo"} if stage in {"Product Backlog", "Sprint Backlog"} else {"In Progress"}
            )
            if card.get("status") not in expected:
                problems.append(f"{tag} Status disagrees with {stage}")
        if not card.get("labels") and "isDraft" in entry:
            problems.append(f"{tag} needs an area label")
        if not entry.get("milestone"):
            problems.append(f"{tag} needs a milestone")
        problems.extend(mirror_problems(tag, entry, card))
        if "isDraft" not in entry:
            problems.extend(f"{tag}: {p}" for p in check_issue(entry, card, stage, cards))
            continue
        problems.extend(f"{tag}: {p}" for p in check_pr(entry, card, tasks, repo))
    for problem in problems:
        print(problem)
    print(f"{repo}: {len(issues)} open issues, {len(prs)} open PRs, {len(problems)} findings")
    return len(problems)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--include-api", action="store_true", help="also check api-contract")
    args = parser.parse_args()
    items = github("project", "item-list", PROJECT, "--owner", ORG, "--limit", ITEM_LIMIT,
                   "--format", "json")
    if items["totalCount"] != len(items["items"]):
        raise SystemExit("The Project response was incomplete.")
    repos = ["customer", "api-contract"] if args.include_api else ["customer"]
    return int(bool(sum(check_repo(f"{ORG}/{name}", items["items"]) for name in repos)))


if __name__ == "__main__":
    raise SystemExit(main())
