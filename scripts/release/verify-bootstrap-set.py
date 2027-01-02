#!/usr/bin/env python3
"""Read-only evidence for a reviewed bootstrap set or one completed service release."""

import argparse
import base64
import datetime as dt
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import zipfile
from urllib.parse import quote

REPO = "ISYS3462-Squad10HN/customer"
REPO_ID = 1464521760
WORKFLOW = ".github/workflows/release.yml"
CANDIDATE_WORKFLOW = ".github/workflows/production-candidate.yml"
CANDIDATE_EVENTS = {"push", "workflow_run", "workflow_dispatch", "schedule"}
ROLES = {
    "service-registry": ("infra",),
    "api-gateway": ("infra",),
    "identity-service": ("backend-a", "backend-b"),
    "discovery-service": ("backend-a",),
    "commerce-service": ("backend-a",),
    "event-service": ("backend-b",),
    "notification-service": ("backend-b",),
    "review-service": ("backend-a", "backend-b"),
    "web": ("web",),
}
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
VERSION = re.compile(r"v(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)")
ARCHIVE_LIMIT = 32 * 1024
PLAINTEXT_LIMIT = 8 * 1024
PUBLIC_PROVENANCE_TYPE = "https://slsa.dev/provenance/v1"
PUBLIC_EVIDENCE_LIMIT = 4 * 1024 * 1024


class Refused(ValueError):
    pass


def require(condition, reason):
    if not condition:
        raise Refused(reason)


def json_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "duplicate JSON field")
        result[key] = value
    return result


def decode(raw):
    return json.loads(raw, object_pairs_hook=json_object)


def matches(regex, value):
    return isinstance(value, str) and regex.fullmatch(value) is not None


def exact_keys(value, keys):
    return isinstance(value, dict) and set(value) == set(keys)


def valid_id(value):
    return type(value) is int and value > 0


def private_policy_bytes(path):
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
    with os.fdopen(os.open(path, flags), "rb") as stream:
        info = os.fstat(stream.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid()
                and stat.S_IMODE(info.st_mode) == 0o600, "reviewed policy must be owner-only (0600)")
        raw = stream.read(ARCHIVE_LIMIT + 1)
    require(len(raw) <= ARCHIVE_LIMIT, "reviewed policy is oversized")
    return raw


def checked_policy(path):
    data = decode(private_policy_bytes(path))
    require(exact_keys(data, {"schema", "repository", "commit", "expires_at", "components"})
            and type(data["schema"]) is int and data["schema"] == 1 and data["repository"] == REPO
            and matches(SHA, data["commit"]), "invalid bootstrap policy")
    ensure_policy_unexpired(data["expires_at"])
    units = data["components"]
    require(exact_keys(units, ROLES), "policy must pin exactly all nine Production components")
    for component, unit in units.items():
        require(exact_keys(unit, {"version", "digest", "run_id", "artifact_id"})
                and matches(VERSION, unit["version"]) and len(unit["version"]) <= 40
                and matches(DIGEST, unit["digest"]) and valid_id(unit["run_id"])
                and valid_id(unit["artifact_id"]), "invalid component pin: " + component)
    for field in ("run_id", "artifact_id"):
        require(len({unit[field] for unit in units.values()}) == len(ROLES), "duplicate component " + field)
    return data


def first_sign_in_plan(path):
    """Read-only intake of the exact ordinary first-sign-in scope; never an approval."""
    raw = private_policy_bytes(path)
    plan = decode(raw)
    roles = {"backend-a": "identity-service", "backend-b": "identity-service",
             "infra": "api-gateway", "web": "web"}
    require(exact_keys(plan, {"schema", "repository", "baseline", "review", "expires_at",
                              "releases", "prior"}) and type(plan["schema"]) is int
            and plan["schema"] == 1 and plan["repository"] == REPO
            and plan["baseline"] == "sign-in-route-absent", "invalid first-sign-in plan scope")
    ensure_policy_unexpired(plan["expires_at"])
    review = plan["review"]
    actor = re.compile(r"[A-Za-z0-9][A-Za-z0-9-]{0,38}")
    review_ref = re.compile(r"https://github\.com/" + re.escape(REPO)
                            + r"/(?:issues/207#issuecomment-[1-9][0-9]*|pull/[1-9][0-9]*#pullrequestreview-[1-9][0-9]*)")
    require(exact_keys(review, {"owner", "reviewer", "reference"})
            and matches(actor, review["owner"]) and matches(actor, review["reviewer"])
            and review["owner"].casefold() != review["reviewer"].casefold()
            and matches(review_ref, review["reference"]), "independent review reference required")
    releases, prior = plan["releases"], plan["prior"]
    require(exact_keys(releases, set(roles.values())) and exact_keys(prior, roles),
            "first-sign-in plan must pin exactly the three releases and four guest roles")
    for component, pin in releases.items():
        require(exact_keys(pin, {"commit", "version", "digest", "run_id", "artifact_id"})
                and matches(SHA, pin["commit"]) and matches(VERSION, pin["version"])
                and len(pin["version"]) <= 40 and matches(DIGEST, pin["digest"])
                and valid_id(pin["run_id"]) and valid_id(pin["artifact_id"]), "invalid release pin: " + component)
    for key in ("run_id", "artifact_id"):
        require(len({pin[key] for pin in releases.values()}) == len(releases), "duplicate release " + key)
    for role, component in roles.items():
        record, pin = prior[role], releases[component]
        require(exact_keys(record, {"component", "version", "commit", "image", "digest"})
                and record["component"] == component and record["image"] == f"ghcr.io/{REPO.lower()}-{component}"
                and matches(VERSION, record["version"]) and len(record["version"]) <= 40
                and matches(SHA, record["commit"]) and matches(DIGEST, record["digest"])
                and tuple(map(int, record["version"][1:].split("."))) < tuple(map(int, pin["version"][1:].split(".")))
                and record["digest"] != pin["digest"], "invalid prior release record: " + role)
    require(prior["backend-a"] == prior["backend-b"], "reconcile mismatched prior Identity releases first")
    # This is source and artifact evidence, not verification of the target's running baseline or the review reference.
    for component, pin in releases.items():
        verify_main(pin["commit"])
        expected = next(prior[role] for role, name in roles.items() if name == component)
        ancestry = api(f"compare/{expected['commit']}...{pin['commit']}?per_page=1", "prior-release ancestry check")
        require(ancestry.get("status") in {"ahead", "identical"}
                and (ancestry.get("merge_base_commit") or {}).get("sha") == expected["commit"],
                "candidate does not descend from planned prior release: " + component)
        verify_release(component, pin, pin["commit"])
    ensure_policy_unexpired(plan["expires_at"])
    return {"schema": 1, "kind": "first-sign-in-plan-source-evidence", "repository": REPO,
            "plan_sha256": hashlib.sha256(raw).hexdigest(), "verified_releases": len(releases),
            "approval_verified": False, "prior_state_verified": False, "apply_authorized": False}


def ensure_policy_unexpired(expiry):
    require(isinstance(expiry, str) and re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", expiry),
            "invalid policy expiry")
    require(dt.datetime.strptime(expiry, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc)
            > dt.datetime.now(dt.timezone.utc), "bootstrap policy expired")


def gh(*args, purpose):
    # No token in argv or logged stderr. The caller supplies its read-only credentials.
    env = {**os.environ, "GH_HOST": "github.com", "GH_PROMPT_DISABLED": "1", "GH_NO_UPDATE_NOTIFIER": "1"}
    result = subprocess.run(["gh", *args], stdin=subprocess.DEVNULL, capture_output=True,
                            timeout=30, env=env, check=False)
    require(result.returncode == 0, purpose + " failed")
    return result.stdout


def api(path, purpose, binary=False):
    result = gh("api", "--hostname", "github.com", "--method", "GET",
                "repos/" + REPO + "/" + path, purpose=purpose)
    return result if binary else decode(result)


def verified_public_provenance(results, image, digest):
    """Export only the exact bundle(s) authenticated by the release verifier."""
    require(isinstance(results, list) and results, "verified release provenance is missing")
    subject = {"name": image, "digest": {"sha256": digest[7:]}}
    lines = []
    size = 0
    for result in results:
        entry = result.get("attestation") if isinstance(result, dict) else None
        verification = result.get("verificationResult") if isinstance(result, dict) else None
        bundle = entry.get("bundle") if isinstance(entry, dict) else None
        verified = verification.get("statement") if isinstance(verification, dict) else None
        signature = verification.get("signature") if isinstance(verification, dict) else None
        certificate = signature.get("certificate") if isinstance(signature, dict) else None
        envelope = bundle.get("dsseEnvelope") if isinstance(bundle, dict) else None
        require(isinstance(envelope, dict) and isinstance(verified, dict) and isinstance(certificate, dict)
                and certificate
                and envelope.get("payloadType") == "application/vnd.in-toto+json"
                and isinstance(envelope.get("payload"), str), "malformed or unverified release-provenance bundle")
        statement = decode(base64.b64decode(envelope["payload"], validate=True))
        require(isinstance(statement, dict)
                and statement.get("predicateType") == PUBLIC_PROVENANCE_TYPE
                and verified.get("predicateType") == PUBLIC_PROVENANCE_TYPE,
                "public candidate contains a non-provenance attestation")
        require(statement.get("subject") == [subject] and verified.get("subject") == [subject],
                "release provenance names a different image or digest")
        # The trusted CLI provides the bundle and its verified statement from the same
        # verification. Check the payload as well before publication, not another API result.
        line = json.dumps(bundle, separators=(",", ":"), allow_nan=False) + "\n"
        size += len(line)
        require(size <= PUBLIC_EVIDENCE_LIMIT, "public release provenance is oversized")
        lines.append(line)
    return "".join(lines)


def verify_main(commit):
    comp = api(f"compare/{commit}...main?per_page=1", "default-branch ancestry check")
    require(comp.get("status") in {"ahead", "identical"}
            and (comp.get("merge_base_commit") or {}).get("sha") == commit,
            "source is not on main")


def verify_tag(tag, commit):
    encoded = quote(tag, safe="")
    release = api("releases/tags/" + encoded, "published-release check")
    require(release.get("tag_name") == tag and release.get("draft") is False
            and release.get("prerelease") is False and release.get("published_at"),
            "not a published stable release: " + tag)
    value = api("git/ref/tags/" + quote(tag, safe="/"), "git tag check")
    require(value.get("ref") == "refs/tags/" + tag, "unexpected tag ref: " + tag)
    obj = value.get("object") or {}
    for _ in range(4):
        if obj.get("type") != "tag":
            break
        sha = obj.get("sha")
        require(matches(SHA, sha), "invalid annotated tag object")
        annotated = api("git/tags/" + sha, "annotated tag check")
        require(annotated.get("sha") == sha, "annotated tag object changed")
        obj = annotated.get("object") or {}
    require(obj.get("type") == "commit" and obj.get("sha") == commit,
            "release tag does not resolve to the pinned commit: " + tag)


def service_candidate(run_id, provenance_out=None):
    require(valid_id(run_id), "invalid run ID")
    run = api(f"actions/runs/{run_id}", "service run lookup")
    component, _, version = run.get("head_branch", "").partition("/")
    commit = run.get("head_sha")
    require(component in ROLES and matches(VERSION, version) and len(version) <= 40
            and matches(SHA, commit), "invalid service release tag or revision")
    verify_main(commit)
    artifacts = api(f"actions/runs/{run_id}/artifacts?per_page=100", "release artifacts")
    items = artifacts["artifacts"]
    ids = [a["id"] for a in items if a["name"] == "release-" + component]
    require(len(items) == artifacts["total_count"] and len(ids) == 1 and valid_id(ids[0]),
            "missing or ambiguous service artifact")
    return verify_release(component, {"version": version, "run_id": run_id,
                                      "artifact_id": ids[0]}, commit, candidate=True, provenance_out=provenance_out)


def latest_release_tags(releases):
    latest = {}
    for release in releases:
        component, _, version = release["tag_name"].partition("/")
        if (component not in ROLES or not matches(VERSION, version) or len(version) > 40
                or release.get("draft") is not False or release.get("prerelease") is not False
                or not release.get("published_at")):
            continue
        number = tuple(map(int, version[1:].split(".")))
        if component not in latest or number > latest[component][0]:
            latest[component] = (number, release["tag_name"])
    return [latest[component][1] for component in ROLES if component in latest]


def candidate_policy_id():
    root = Path(__file__).resolve().parents[2]
    policy = hashlib.sha256()
    for path in (CANDIDATE_WORKFLOW, "scripts/release/verify-bootstrap-set.py",
                 "scripts/release/verify-image.sh"):
        policy.update(hashlib.sha256((root / path).read_bytes()).digest())
    return policy.hexdigest()


def candidate_artifact_name(run, policy):
    if not (valid_id(run.get("id")) and valid_id(run.get("run_attempt"))):
        return None
    return f"service-candidate-{run['id']}-{run['run_attempt']}-{policy}"


def candidate_evidence_current(name, now):
    # A name match alone is not evidence: other workflows can upload same-named artifacts.
    records = api("actions/artifacts?name=" + quote(name, safe="") + "&per_page=20",
                  "candidate evidence lookup")
    for artifact in records["artifacts"]:
        origin = artifact.get("workflow_run") or {}
        if (artifact.get("name") != name or artifact.get("expired") is not False
                or origin.get("repository_id") != REPO_ID
                or origin.get("head_repository_id") != REPO_ID
                or origin.get("head_branch") != "main" or not matches(SHA, origin.get("head_sha"))
                or not valid_id(origin.get("id"))):
            continue
        try:
            expiry = dt.datetime.fromisoformat(artifact["expires_at"].replace("Z", "+00:00"))
        except (AttributeError, KeyError, TypeError, ValueError):
            continue
        if expiry.tzinfo is None or expiry <= now + dt.timedelta(days=1):
            continue
        run = api(f"actions/runs/{origin['id']}", "candidate evidence producer")
        if (run.get("id") == origin["id"] and run.get("path") == CANDIDATE_WORKFLOW
                and run.get("head_branch") == "main" and run.get("head_sha") == origin.get("head_sha")
                and (run.get("repository") or {}).get("id") == REPO_ID
                and (run.get("head_repository") or {}).get("id") == REPO_ID
                and run.get("status") == "completed" and run.get("conclusion") == "success"
                and run.get("event") in CANDIDATE_EVENTS):
            return True
    return False


def latest_release_runs(*, only_missing=False):
    policy = candidate_policy_id() if only_missing else None
    now = dt.datetime.now(dt.timezone.utc)
    pages = decode(gh("api", "--hostname", "github.com", "--method", "GET",
                      "--paginate", "--slurp", "repos/" + REPO + "/releases?per_page=100",
                      purpose="published release search"))
    selected = []
    for tag in latest_release_tags(release for page in pages for release in page):
        runs = api("actions/workflows/release.yml/runs?event=release&branch="
                   + quote(tag, safe="") + "&per_page=1", "latest release run lookup")
        for run in runs["workflow_runs"]:
            if (run.get("head_branch") == tag and run.get("conclusion") == "success"
                    and run.get("status") == "completed" and valid_id(run.get("id"))):
                name = candidate_artifact_name(run, policy)
                if not only_missing or not name or not candidate_evidence_current(name, now):
                    selected.append(run["id"])
    return selected


def verify_release(component, approved, commit, *, candidate=False, provenance_out=None):
    version = approved["version"]
    tag = f"{component}/{version}"
    run_id, artifact_id = approved["run_id"], approved["artifact_id"]
    verify_tag(tag, commit)
    run = api(f"actions/runs/{run_id}", "release-run check")
    require(run.get("id") == run_id and run.get("head_sha") == commit and run.get("head_branch") == tag
            and run.get("event") == "release" and run.get("path") == WORKFLOW
            and run.get("status") == "completed" and run.get("conclusion") == "success"
            and (run.get("repository") or {}).get("id") == REPO_ID
            and (run.get("head_repository") or {}).get("id") == REPO_ID,
            "release run is not a successful matching Customer workflow: " + tag)

    artifact = api(f"actions/artifacts/{artifact_id}", "release-record metadata check")
    origin = artifact.get("workflow_run") or {}
    size = artifact.get("size_in_bytes")
    require(artifact.get("id") == artifact_id and artifact.get("name") == "release-" + component
            and artifact.get("expired") is False and valid_id(size) and size <= ARCHIVE_LIMIT
            and matches(DIGEST, artifact.get("digest"))
            and origin.get("id") == run_id and origin.get("head_sha") == commit
            and origin.get("repository_id") == REPO_ID and origin.get("head_repository_id") == REPO_ID,
            "release record artifact is not pinned to its matching run: " + tag)
    archive = api(f"actions/artifacts/{artifact_id}/zip", "release-record transfer", binary=True)
    require(len(archive) == size and "sha256:" + hashlib.sha256(archive).hexdigest() == artifact["digest"],
            "release record archive checksum mismatch: " + tag)
    with zipfile.ZipFile(io.BytesIO(archive)) as zipped:
        members = zipped.infolist()
        require(len(members) == 1 and members[0].filename == "component-release.json"
                and members[0].flag_bits & 1 == 0 and members[0].file_size <= PLAINTEXT_LIMIT, "invalid release-record archive contents: " + tag)
        with zipped.open(members[0]) as member:
            plain = member.read(PLAINTEXT_LIMIT + 1)
    require(len(plain) <= PLAINTEXT_LIMIT, "release record too large: " + tag)
    record = decode(plain)
    require(isinstance(record, dict) and matches(DIGEST, record.get("digest")), "invalid record digest")
    expected = {
        "component": component, "version": version, "commit": commit,
        "image": f"ghcr.io/{REPO.lower()}-{component}",
        "digest": record["digest"] if candidate else approved["digest"],
    }
    require(record == expected, "release record does not match its reviewed pin: " + tag)

    output = ("--predicate-type", PUBLIC_PROVENANCE_TYPE, "--format", "json") if provenance_out is not None else ()
    verified = gh("attestation", "verify", f"oci://{record['image']}@{record['digest']}",
                  "--repo", REPO, "--signer-workflow", REPO + "/" + WORKFLOW,
                  "--deny-self-hosted-runners", "--source-digest", commit,
                  "--source-ref", "refs/tags/" + tag, *output, purpose="OCI provenance check for " + tag)
    if provenance_out is not None:
        lines = verified_public_provenance(decode(verified), record["image"], record["digest"])
        # Do not create any output until every verified bundle passes the public boundary.
        with provenance_out.open("x", encoding="utf-8", newline="\n") as stream:
            stream.write(lines)
    return {
        **record, "tag": tag, "roles": list(ROLES[component]),
        "run_id": run_id, "artifact_id": artifact_id,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("reviewed_policy", nargs="?", help="Trusted local policy file, regular and mode 0600")
    source.add_argument("--service-run", type=int, help="Verify one candidate without granting apply rights")
    source.add_argument("--first-sign-in-plan", type=Path, help="Check source evidence for a manual plan only")
    source.add_argument("--latest-runs", action="store_true", help="Select successful latest stable service release runs")
    source.add_argument("--scheduled-runs", action="store_true", help="Select latest stable runs missing current evidence")
    source.add_argument("--candidate-artifact-name", type=int, help="Name evidence for this release attempt and verifier policy")
    parser.add_argument("--public-provenance-out", type=Path, help="Export authenticated bundles from --service-run")
    args = parser.parse_args()
    try:
        require(args.public_provenance_out is None or args.service_run is not None,
                "public provenance output requires a verified service run")
        if args.latest_runs or args.scheduled_runs:
            print(json.dumps(latest_release_runs(only_missing=args.scheduled_runs), separators=(",", ":")))
            return 0
        if args.candidate_artifact_name is not None:
            run_id = args.candidate_artifact_name
            require(valid_id(run_id), "invalid run ID")
            run = api(f"actions/runs/{run_id}", "release attempt lookup")
            name = candidate_artifact_name(run, candidate_policy_id())
            require(name and run.get("id") == run_id and run.get("status") == "completed"
                    and run.get("conclusion") == "success", "release attempt is not successful")
            print(name)
            return 0
        if args.first_sign_in_plan is not None:
            print(json.dumps(first_sign_in_plan(args.first_sign_in_plan), separators=(",", ":")))
            return 0
        if args.service_run is not None:
            record = service_candidate(args.service_run, args.public_provenance_out)
            print(json.dumps({"schema": 1, "kind": "service-release-candidate", "repository": REPO,
                              "record": record, "apply_authorized": False}))
            return 0
        reviewed = checked_policy(args.reviewed_policy)
        verify_main(reviewed["commit"])
        records = [
            verify_release(component, reviewed["components"][component], reviewed["commit"])
            for component in ROLES
        ]
        ensure_policy_unexpired(reviewed["expires_at"])
    except Refused as error:
        print("PRODUCTION_BOOTSTRAP_SET_REFUSED: " + str(error), file=sys.stderr)
        return 1
    except (OSError, ValueError, TypeError, KeyError, AttributeError, RuntimeError, subprocess.SubprocessError, zipfile.BadZipFile):
        print("PRODUCTION_BOOTSTRAP_SET_REFUSED: malformed input or an unavailable verification tool", file=sys.stderr)
        return 1
    print(json.dumps({
        "schema": 1, "kind": "verified-production-bootstrap-intake",
        "repository": REPO, "commit": reviewed["commit"], "records": records,
        "policy_expires_at": reviewed["expires_at"],
        "apply_authorized": False,
    }, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
