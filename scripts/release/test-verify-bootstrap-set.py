#!/usr/bin/env python3
"""Exercise the bootstrap selector entry point against fake GitHub transport."""

import base64
from contextlib import redirect_stderr, redirect_stdout
import datetime as dt
import hashlib
import io
import json
import os
import pathlib
import runpy
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

SELECTOR = pathlib.Path(__file__).with_name("verify-bootstrap-set.py")
REPO = "ISYS3462-Squad10HN/customer"
REPO_ID = 1464521760
SHA = "a" * 40
OTHER_SHA = "b" * 40
COMPONENTS = [
    "service-registry", "api-gateway", "identity-service", "discovery-service",
    "commerce-service", "event-service", "notification-service", "review-service", "web",
]
GH_STUB = """#!/usr/bin/env python3
import json
import os
import sys
import base64

if sys.argv[1] == "api":
    assert sys.argv[2:6] == ["--hostname", "github.com", "--method", "GET"]
    payload = json.load(open(os.environ["FAKE_GH_API"])).get(sys.argv[-1])
    if payload is None:
        sys.exit(1)
    if "bytes_base64" in payload:
        sys.stdout.buffer.write(base64.b64decode(payload["bytes_base64"]))
    else:
        print(json.dumps(payload))
elif sys.argv[1:3] == ["attestation", "verify"]:
    assert os.environ["GH_PROMPT_DISABLED"] == "1"
    uri, *opts = sys.argv[3:]
    with open(os.environ["FAKE_GH_TRACE"], "a") as trace:
        trace.write(json.dumps([uri, *opts]) + "\\n")
    if (expected := json.load(open(os.environ["FAKE_GH_PROVENANCE"])).get(uri)) != opts:
        sys.exit(1)
else:
    sys.exit(1)
"""


class LatestReleaseTests(unittest.TestCase):
    def test_selects_highest_stable_version_independently(self):
        select = runpy.run_path(str(SELECTOR))["latest_release_tags"]
        def release(tag, **kwargs):
            return dict(tag_name=tag, published_at="2026-12-20", draft=False,
                        prerelease=False) | kwargs
        self.assertEqual(select([
            release("web/v1.9.0"), release("web/v1.10.0"),
            release("web/v3.0.0", draft=True), release("web/v2.0.0", prerelease=True),
            release("web/v4.0.0-rc.1"), release("other/v5.0.0"),
            release("api-gateway/v1.0.1"), release("api-gateway/v1.1.0", published_at=None),
        ]), ["api-gateway/v1.0.1", "web/v1.10.0"])


class EntryPointTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.directory = pathlib.Path(self.tmp.name)
        gh = self.directory / "gh"
        gh.write_text(GH_STUB)
        gh.chmod(0o700)
        self.trace = self.directory / "trace"
        self.api_file = self.directory / "api.json"
        self.provenance_file = self.directory / "provenance.json"
        self.policy_file = self.directory / "policy.json"
        self.env = {
            **os.environ, "PATH": str(self.directory) + os.pathsep + os.environ["PATH"],
            "FAKE_GH_API": str(self.api_file), "FAKE_GH_TRACE": str(self.trace),
            "FAKE_GH_PROVENANCE": str(self.provenance_file),
        }
        self.policy = {
            "schema": 1, "repository": REPO, "commit": SHA,
            "expires_at": (dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=1)).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "components": {},
        }
        self.api = {
            self.key(f"compare/{SHA}...main?per_page=1"): {
                "status": "ahead", "merge_base_commit": {"sha": SHA}
            },
        }
        self.provenance = {}
        for i, component in enumerate(COMPONENTS, 1):
            digest = "sha256:" + format(i, "064x")
            tag = f"{component}/v0.0.2"
            uri = f"oci://ghcr.io/{REPO.lower()}-{component}@{digest}"
            self.policy["components"][component] = {
                "digest": digest, "version": "v0.0.2", "run_id": 10 + i, "artifact_id": 50 + i,
            }
            self.api[self.key(f"releases/tags/{tag.replace('/', '%2F')}")] = {
                "tag_name": tag, "draft": False, "prerelease": False, "published_at": "2026-12-19T00:00:00Z",
            }
            self.api[self.key(f"git/ref/tags/{tag}")] = {
                "ref": "refs/tags/" + tag, "object": {"type": "commit", "sha": SHA},
            }
            self.api[self.key(f"actions/runs/{10 + i}")] = {
                "head_branch": tag,
                "id": 10 + i, "head_sha": SHA, "event": "release", "path": ".github/workflows/release.yml",
                "status": "completed", "conclusion": "success",
                "repository": {"id": REPO_ID}, "head_repository": {"id": REPO_ID},
            }
            self.api[self.key(f"actions/artifacts/{50 + i}")] = {
                "id": 50 + i, "name": "release-" + component, "expired": False,
                "workflow_run": {"id": 10 + i, "head_sha": SHA, "repository_id": REPO_ID, "head_repository_id": REPO_ID},
            }
            self.archive(50 + i, "component-release.json", {
                "component": component, "version": "v0.0.2", "commit": SHA,
                "image": f"ghcr.io/{REPO.lower()}-{component}", "digest": digest,
            })
            self.provenance[uri] = [
                "--repo", REPO, "--signer-workflow", REPO + "/.github/workflows/release.yml",
                "--deny-self-hosted-runners", "--source-digest", SHA, "--source-ref", "refs/tags/" + tag,
            ]

    @staticmethod
    def key(path):
        return f"repos/{REPO}/{path}"

    def archive(self, num, name, content):
        import base64
        got = io.BytesIO()
        with zipfile.ZipFile(got, "w", compression=zipfile.ZIP_DEFLATED) as target:
            target.writestr(name, json.dumps(content))
        raw = got.getvalue()
        self.api[self.key(f"actions/artifacts/{num}/zip")] = {"bytes_base64": base64.b64encode(raw).decode()}
        self.api[self.key(f"actions/artifacts/{num}")].update(
            size_in_bytes=len(raw), digest="sha256:" + hashlib.sha256(raw).hexdigest()
        )

    def run_cli(self, mode=0o600, run=None, flags=None):
        for path, data in (
            (self.policy_file, self.policy), (self.api_file, self.api), (self.provenance_file, self.provenance)
        ):
            path.write_text(json.dumps(data))
        self.policy_file.chmod(mode)
        args = flags if flags is not None else ([str(self.policy_file)] if run is None else ["--service-run", str(run)])
        return subprocess.run(
            [sys.executable, str(SELECTOR), *args], env=self.env, text=True,
            stdin=subprocess.DEVNULL, capture_output=True, timeout=120
        )

    def refused(self, evidence, **kwargs):
        result = self.run_cli(**kwargs)
        self.assertEqual(result.returncode, 1, result)
        self.assertEqual(result.stdout, "", result)
        self.assertIn(evidence, result.stderr)

    def first_plan(self):
        old = "d" * 40
        releases = {name: {**self.policy["components"][name], "commit": SHA}
                    for name in ("identity-service", "api-gateway", "web")}
        # The approved ordinary scope is coordinated and may contain different source commits.
        gateway = releases["api-gateway"]
        gateway["commit"] = OTHER_SHA
        tag = "api-gateway/" + gateway["version"]
        record = {"component": "api-gateway", "version": gateway["version"], "commit": OTHER_SHA,
                  "image": f"ghcr.io/{REPO.lower()}-api-gateway", "digest": gateway["digest"]}
        self.api[self.key("git/ref/tags/" + tag)]["object"]["sha"] = OTHER_SHA
        self.api[self.key(f"actions/runs/{gateway['run_id']}")]["head_sha"] = OTHER_SHA
        self.api[self.key(f"actions/artifacts/{gateway['artifact_id']}")]["workflow_run"]["head_sha"] = OTHER_SHA
        self.archive(gateway["artifact_id"], "component-release.json", record)
        self.provenance[f"oci://{record['image']}@{record['digest']}"][-3] = OTHER_SHA
        self.api[self.key(f"compare/{OTHER_SHA}...main?per_page=1")] = {
            "status": "ahead", "merge_base_commit": {"sha": OTHER_SHA}}
        for commit in (SHA, OTHER_SHA):
            self.api[self.key(f"compare/{old}...{commit}?per_page=1")] = {
                "status": "ahead", "merge_base_commit": {"sha": old}}
        roles = {"backend-a": "identity-service", "backend-b": "identity-service",
                 "infra": "api-gateway", "web": "web"}
        self.policy = {"schema": 1, "repository": REPO, "baseline": "sign-in-route-absent",
                       "expires_at": self.policy["expires_at"], "review": {
                           "owner": "release-owner", "reviewer": "independent-reviewer",
                           "reference": f"https://github.com/{REPO}/issues/207#issuecomment-1"},
                       "releases": releases, "prior": {
                           role: {"component": component, "version": "v0.0.1", "commit": old,
                                  "image": f"ghcr.io/{REPO.lower()}-{component}",
                                  "digest": "sha256:" + "f" * 64}
                           for role, component in roles.items()}}
        return ["--first-sign-in-plan", str(self.policy_file)]

    def test_first_sign_in_plan_is_source_evidence_not_apply_or_review_authority(self):
        flags = self.first_plan()
        result = self.run_cli(flags=flags)
        self.assertEqual(result.returncode, 0, result)
        receipt = json.loads(result.stdout)
        self.assertEqual(receipt, {"schema": 1, "kind": "first-sign-in-plan-source-evidence",
                                   "repository": REPO, "plan_sha256": hashlib.sha256(
                                       self.policy_file.read_bytes()).hexdigest(), "verified_releases": 3,
                                   "approval_verified": False, "prior_state_verified": False,
                                   "apply_authorized": False})
        self.assertEqual(len(self.trace.read_text().splitlines()), 3)

    def test_first_sign_in_plan_refuses_wrong_scope_or_pins_before_provenance(self):
        flags = self.first_plan()
        original = json.dumps(self.policy)
        cases = [
            ("mature baseline", lambda p: p.update(baseline="authenticated"), "scope"),
            ("same reviewer", lambda p: p["review"].update(reviewer="RELEASE-OWNER"), "review"),
            ("missing target", lambda p: p["prior"].pop("backend-b"), "exactly"),
            ("wrong role", lambda p: p["prior"]["infra"].update(component="identity-service"), "prior"),
            ("mismatched prior replicas", lambda p: p["prior"]["backend-b"].update(digest="sha256:" + "e"*64),
             "mismatched prior Identity"),
            ("duplicate release pin", lambda p: p["releases"]["web"].update(
                run_id=p["releases"]["identity-service"]["run_id"]), "duplicate"),
        ]
        for label, change, reason in cases:
            with self.subTest(label=label):
                self.policy = json.loads(original)
                change(self.policy)
                self.refused(reason, flags=flags)
                self.assertFalse(self.trace.exists())

    def test_first_sign_in_plan_refuses_unsafe_policy_and_failed_provenance(self):
        flags = self.first_plan()
        self.refused("owner-only", flags=flags, mode=0o644)
        pin = self.policy["releases"]["web"]
        del self.provenance[f"oci://ghcr.io/{REPO.lower()}-web@{pin['digest']}"]
        self.refused("OCI provenance check", flags=flags)

    def test_complete_annotated_and_lightweight_set(self):
        tag = "service-registry/v0.0.2"
        tag_sha = "c" * 40
        self.api[self.key("git/ref/tags/" + tag)]["object"] = {"type": "tag", "sha": tag_sha}
        self.api[self.key("git/tags/" + tag_sha)] = {"sha": tag_sha, "object": {"type": "commit", "sha": SHA}}
        result = self.run_cli()
        self.assertEqual(result.returncode, 0, result)
        receipt = json.loads(result.stdout)
        self.assertIs(receipt["apply_authorized"], False)
        self.assertEqual(receipt["commit"], SHA)
        self.assertEqual([part["component"] for part in receipt["records"]], COMPONENTS)
        self.assertEqual(receipt["records"][2]["roles"], ["backend-a", "backend-b"])
        self.assertEqual(receipt["records"][7]["roles"], ["backend-a", "backend-b"])
        self.assertEqual(len(self.trace.read_text().splitlines()), 9)

    def test_incomplete_policy_never_calls_api(self):
        del self.policy["components"]["web"]
        self.refused("exactly all nine")
        self.assertFalse(self.trace.exists())

    def test_independent_service_runs_on_same_commit(self):
        for run, component in [(13, "identity-service"), (19, "web")]:
            self.api[self.key(f"actions/runs/{run}/artifacts?per_page=100")] = {
                "total_count": 1, "artifacts": [{"id": run + 40, "name": "release-" + component}]}
            result = self.run_cli(run=run)
            self.assertEqual(result.returncode, 0, result)
            receipt = json.loads(result.stdout)
            self.assertEqual(receipt["kind"], "service-release-candidate")
            self.assertIs(receipt["apply_authorized"], False)
            self.assertEqual(receipt["record"]["component"], component)
            self.assertEqual(receipt["record"]["commit"], SHA)
        self.assertEqual(len(self.trace.read_text().splitlines()), 2)

    def test_scheduled_reuses_only_fresh_same_attempt_main_evidence(self):
        helpers = runpy.run_path(str(SELECTOR))
        policy = helpers["candidate_policy_id"]()
        release = self.api[self.key("releases/tags/web%2Fv0.0.2")]
        self.api[self.key("releases?per_page=100")] = [[release]]
        source = self.api[self.key("actions/runs/19")]
        source["run_attempt"] = 2
        self.api[self.key("actions/workflows/release.yml/runs?event=release&branch=web%2Fv0.0.2&per_page=1")] = {
            "workflow_runs": [source]}
        name = f"service-candidate-19-2-{policy}"
        key = self.key(f"actions/artifacts?name={name}&per_page=20")
        artifact = {
            "name": name, "expired": False,
            "expires_at": (dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=7)).isoformat(),
            "workflow_run": {"id": 302, "head_sha": SHA, "head_branch": "main",
                             "repository_id": REPO_ID, "head_repository_id": REPO_ID}}
        producer = {
            "id": 302, "path": ".github/workflows/production-candidate.yml",
            "head_branch": "main", "head_sha": SHA, "event": "schedule",
            "status": "completed", "conclusion": "success",
            "repository": {"id": REPO_ID}, "head_repository": {"id": REPO_ID}}
        self.api[key] = {"artifacts": [artifact]}
        self.api[self.key("actions/runs/302")] = producer

        def selected(flag="--scheduled-runs"):
            result = self.run_cli(flags=[flag])
            self.assertEqual(result.returncode, 0, result.stderr)
            return json.loads(result.stdout)

        result = self.run_cli(flags=["--candidate-artifact-name", "19"])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), name)
        self.assertEqual(selected(), [])
        self.assertEqual(selected("--latest-runs"), [19])  # Explicit repair always rechecks.
        for obj, field, unsafe in (
            (artifact, "name", f"service-candidate-19-1-{policy}"),
            (artifact, "expired", True),
            (artifact, "expires_at", (dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=12)).isoformat()),
            (artifact["workflow_run"], "head_repository_id", 99),
            (artifact["workflow_run"], "head_sha", None),
            (producer, "path", ".github/workflows/other.yml"),
            (producer, "event", "pull_request"),
            (producer, "head_branch", "feature"),
            (producer, "conclusion", "failure"),
        ):
            with self.subTest(field=field, unsafe=unsafe):
                original = obj[field]
                obj[field] = unsafe
                self.assertEqual(selected(), [19])
                obj[field] = original
        source["run_attempt"] = 3
        self.api[self.key(f"actions/artifacts?name=service-candidate-19-3-{policy}&per_page=20")] = {"artifacts": []}
        self.assertEqual(selected(), [19])

    def test_ambiguous_service_artifact(self):
        self.api[self.key("actions/runs/19/artifacts?per_page=100")] = {
            "total_count": 2, "artifacts": [{"id": i, "name": "release-web"} for i in (59, 60)]}
        self.refused("ambiguous", run=19)

    def test_same_commit_wrong_service_run(self):
        self.api[self.key("actions/runs/11")]["head_branch"] = "web/v0.0.2"
        self.refused("not a successful matching")

    def test_policy_permissions(self):
        self.refused("owner-only", mode=0o644)

    def test_expired_policy(self):
        self.policy["expires_at"] = "1990-01-01T00:00:00Z"
        self.refused("policy expired")

    def test_not_on_main(self):
        self.api[self.key(f"compare/{SHA}...main?per_page=1")]["status"] = "diverged"
        self.refused("not on main")

    def test_git_tag_retargeted(self):
        self.api[self.key("git/ref/tags/api-gateway/v0.0.2")]["object"]["sha"] = OTHER_SHA
        self.refused("release tag does not resolve")

    def test_prerelease_is_not_stable(self):
        self.api[self.key("releases/tags/api-gateway%2Fv0.0.2")]["prerelease"] = True
        self.refused("not a published stable release")

    def test_wrong_workflow(self):
        self.api[self.key("actions/runs/11")]["path"] = ".github/workflows/ci.yml"
        self.refused("not a successful matching")

    def test_wrong_source_run(self):
        self.api[self.key("actions/runs/11")]["head_sha"] = OTHER_SHA
        self.refused("not a successful matching")

    def test_unfinished_run(self):
        self.api[self.key("actions/runs/11")]["status"] = "in_progress"
        self.refused("not a successful matching")

    def test_wrong_artifact_run(self):
        self.api[self.key("actions/artifacts/51")]["workflow_run"]["id"] = 99
        self.refused("not pinned")

    def test_expired_artifact(self):
        self.api[self.key("actions/artifacts/51")]["expired"] = True
        self.refused("not pinned")

    def test_archive_integrity(self):
        self.api[self.key("actions/artifacts/51")]["digest"] = "sha256:" + "f" * 64
        self.refused("checksum mismatch")

    def test_archive_member_must_be_exact(self):
        self.archive(51, "../component-release.json", {})
        self.refused("invalid release-record archive")

    def test_record_digest_mismatch(self):
        self.archive(51, "component-release.json", {
            "component": "service-registry", "version": "v0.0.2", "commit": SHA,
            "image": f"ghcr.io/{REPO.lower()}-service-registry", "digest": "sha256:" + "f" * 64,
        })
        self.refused("does not match its reviewed pin")

    def test_last_record_oci_failure_does_not_yield_partial_receipt(self):
        denied = next(uri for uri in self.provenance if "-web@" in uri)
        del self.provenance[denied]
        self.refused("OCI provenance check for web/v0.0.2 failed")
        self.assertEqual(len(self.trace.read_text().splitlines()), 9)

    def test_duplicate_run_pins(self):
        self.policy["components"]["web"]["run_id"] = self.policy["components"]["api-gateway"]["run_id"]
        self.refused("duplicate component run_id")


class PublicProvenanceTests(unittest.TestCase):
    image = f"ghcr.io/{REPO.lower()}-web"
    manifest = b'{"schemaVersion":2}'
    digest = "sha256:" + hashlib.sha256(manifest).hexdigest()
    approval_type = "https://github.com/ISYS3462-Squad10HN/customer/production-approval/v1"

    def entry(self, predicate="https://slsa.dev/provenance/v1", image=None, digest=None):
        statement = {"_type": "https://in-toto.io/Statement/v1", "predicateType": predicate,
                     "subject": [{"name": image or self.image,
                                  "digest": {"sha256": (digest or self.digest)[7:]}}]}
        bundle = {"verificationMaterial": {"certificate": {"rawBytes": "ZmFrZQ=="}},
                  "dsseEnvelope": {
                      "payloadType": "application/vnd.in-toto+json",
                      "payload": base64.b64encode(json.dumps(statement).encode()).decode("ascii"),
                      "signatures": [{"sig": "ZmFrZQ=="}]}}
        # The fake GH verifier stands in for cryptographic verification. Its strict
        # command expectation checks the real signer, source and tag policies.
        certificate = {"buildSignerURI": f"https://github.com/{REPO}/.github/workflows/release.yml@refs/tags/web/v0.0.2"}
        return {"attestation": {"bundle": bundle}, "verificationResult": {
            "statement": statement, "signature": {"certificate": certificate}}}

    def invoke(self, results, *, verified=True):
        fixture = EntryPointTests("test_independent_service_runs_on_same_commit")
        fixture.setUp()
        self.addCleanup(fixture.doCleanups)
        fixture.api[fixture.key("actions/runs/19/artifacts?per_page=100")] = {
            "total_count": 1, "artifacts": [{"id": 59, "name": "release-web"}]}
        fixture.archive(59, "component-release.json", {
            "component": "web", "version": "v0.0.2", "commit": SHA,
            "image": self.image, "digest": self.digest})
        target = fixture.directory / "verified-provenance.jsonl"
        selector = runpy.run_path(str(SELECTOR))
        main = selector["main"]
        calls = []

        def gh(*args, purpose):
            calls.append(args)
            if args[0] == "api":
                self.assertEqual(args[1:5], ("--hostname", "github.com", "--method", "GET"))
                self.assertIn(args[-1], fixture.api, "unexpected API lookup")
                response = fixture.api[args[-1]]
                if "bytes_base64" in response:
                    return base64.b64decode(response["bytes_base64"])
                return json.dumps(response).encode()
            self.assertEqual(args, ("attestation", "verify", f"oci://{self.image}@{self.digest}",
                                    "--repo", REPO, "--signer-workflow", REPO + "/.github/workflows/release.yml",
                                    "--deny-self-hosted-runners", "--source-digest", SHA,
                                    "--source-ref", "refs/tags/web/v0.0.2",
                                    "--predicate-type", "https://slsa.dev/provenance/v1", "--format", "json"))
            if not verified:
                raise selector["Refused"](purpose + " failed")
            return json.dumps(results).encode()

        stdout, stderr = io.StringIO(), io.StringIO()
        with patch.dict(main.__globals__, {"gh": gh}), patch.object(
                sys, "argv", [str(SELECTOR), "--service-run", "19", "--public-provenance-out", str(target)]), \
                redirect_stdout(stdout), redirect_stderr(stderr):
            code = main()
        self.assertEqual(sum(args[0] == "attestation" for args in calls), 1)
        self.assertFalse(any("/attestations/" in args[-1] for args in calls if args[0] == "api"))
        return code, stdout.getvalue(), stderr.getvalue(), target

    def refused_export(self, results, reason=None, **kwargs):
        code, output, error, target = self.invoke(results, **kwargs)
        self.assertEqual((code, output, target.exists()), (1, "", False))
        if reason:
            self.assertIn(reason, error)
        else:
            self.assertTrue(error)

    def test_public_candidate_archive_contains_exact_verified_provenance(self):
        entries = [self.entry(), self.entry()]
        code, output, error, target = self.invoke(entries)
        self.assertEqual((code, error), (0, ""))
        record = json.loads(output)
        self.assertIs(record["apply_authorized"], False)
        self.assertEqual(record["record"]["digest"], self.digest)
        self.assertEqual(record["record"]["image"], self.image)
        # Build the same publishable artifact paths, not just assert a workflow command.
        hash_value = self.digest[7:]
        file = io.BytesIO()
        with zipfile.ZipFile(file, "w") as archive:
            archive.writestr("candidate.json", output)
            archive.writestr(f"evidence/{hash_value}.manifest", self.manifest)
            archive.writestr(f"evidence/{hash_value}.jsonl", target.read_bytes())
        with zipfile.ZipFile(io.BytesIO(file.getvalue())) as archive:
            self.assertEqual(set(archive.namelist()), {"candidate.json", f"evidence/{hash_value}.manifest",
                                                       f"evidence/{hash_value}.jsonl"})
            manifest = archive.read(f"evidence/{hash_value}.manifest")
            self.assertEqual("sha256:" + hashlib.sha256(manifest).hexdigest(), self.digest)
            lines = archive.read(f"evidence/{hash_value}.jsonl").splitlines()
            self.assertEqual([json.loads(line) for line in lines],
                             [entry["attestation"]["bundle"] for entry in entries])
            self.assertNotIn(self.approval_type.encode(), archive.read(f"evidence/{hash_value}.jsonl"))

    def test_public_export_refuses_approval_bundle_without_partial_output(self):
        self.refused_export([self.entry(), self.entry(self.approval_type)], "non-provenance attestation")

    def test_public_export_refuses_wrong_image_or_digest(self):
        for entry in (self.entry(image="ghcr.io/other/customer-web"), self.entry(digest="sha256:" + "2" * 64)):
            with self.subTest(entry=entry):
                self.refused_export([self.entry(), entry], "different image or digest")

    def test_public_export_refuses_unverified_or_malformed_bundle(self):
        self.refused_export([self.entry()], "OCI provenance check for web/v0.0.2 failed", verified=False)
        entry = self.entry()
        del entry["verificationResult"]
        self.refused_export([self.entry(), entry], "unverified")
        entry = self.entry()
        del entry["verificationResult"]["signature"]
        self.refused_export([self.entry(), entry], "unverified")
        entry = self.entry()
        entry["verificationResult"]["statement"]["subject"][0]["name"] = "wrong"
        self.refused_export([entry], "different image or digest")
        entry = self.entry()
        entry["attestation"]["bundle"]["dsseEnvelope"]["payload"] = "not-base64"
        self.refused_export([entry])
        self.refused_export([], "verified release provenance is missing")

    def test_public_export_refuses_oversized_bundle_without_partial_output(self):
        entry = self.entry()
        entry["attestation"]["bundle"]["verificationMaterial"] = {"oversized": "a" * (4 * 1024 * 1024)}
        self.refused_export([self.entry(), entry], "oversized")

    def test_public_workflow_uses_same_verified_service_run(self):
        workflow = (SELECTOR.parents[2] / ".github/workflows/production-candidate.yml").read_text(encoding="utf-8")
        self.assertIn('--service-run "$RELEASE_RUN" --public-provenance-out verified-provenance.jsonl > candidate.json', workflow)
        self.assertIn('mv verified-provenance.jsonl "evidence/$hash.jsonl"', workflow)
        self.assertNotIn(".attestations[].bundle", workflow)


if __name__ == "__main__":
    unittest.main()
