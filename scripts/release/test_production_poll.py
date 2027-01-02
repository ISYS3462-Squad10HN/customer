from contextlib import contextmanager
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import sys
from tempfile import TemporaryDirectory
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
from urllib.error import URLError
from zipfile import ZipFile

import production_poll
from production_poll import HOSTS, ApplyFailed, PrivateCandidate, Refused, SshServers, alert, poll, published_releases
from testing_poll import REPO_ID, REPOSITORY

COMMIT, MAIN, DEPLOYED = "a" * 40, "b" * 40, "0" * 40
BLOBS = {"sha256:" + hashlib.sha256(data).hexdigest(): data for data in (b"config", b"layer one", b"layer two")}
CONFIG, *LAYERS = [{"digest": digest, "size": len(data)} for digest, data in BLOBS.items()]
MANIFEST = json.dumps({"config": CONFIG, "layers": [*LAYERS, LAYERS[0]]}).encode()
DIGEST = "sha256:" + hashlib.sha256(MANIFEST).hexdigest()
REPO = {"id": REPO_ID, "full_name": REPOSITORY}


def release(tag, **changes):
    return {"tag_name": tag, "draft": False, "prerelease": False,
            "body": "## Notes\r\nCompatibility: rolling-compatible\r\n", **changes}


class API:
    """GitHub metadata plus fixtures for a separately supplied private source."""

    def __init__(self, *tags):
        self.releases = [release(tag) for tag in tags]
        self.run_changes, self.candidate_changes, self.producer_changes, self.artifact_changes = {}, {}, {}, {}
        self.descends = {(COMMIT, MAIN), (DEPLOYED, COMMIT)}
        self.built = self.verified = True
        self.files = {}
        self.reruns = 0
        self.downloads = []
        self.archive_bytes = {}

    def data(self, endpoint):
        if endpoint.startswith("/releases?"):
            return self.releases if endpoint.endswith("page=1") else []
        if endpoint.startswith("/actions/runs/90"):
            return {"id": int(endpoint.rpartition("/")[2]), "path": ".github/workflows/production-approval.yml",
                    "event": "workflow_run", "head_branch": "main", "head_sha": MAIN, "status": "completed",
                    "conclusion": "success", "repository": REPO, "head_repository": REPO,
                    "run_attempt": 1} | self.producer_changes
        raise AssertionError(endpoint)

    def release_runs(self, tag):
        if not self.built:
            return []
        run = {"id": 7, "head_sha": COMMIT, "path": ".github/workflows/release.yml",
               "event": "release", "head_branch": tag, "repository": REPO, "head_repository": REPO,
               "status": "completed", "conclusion": "success", "run_attempt": 1}
        self.tag = tag
        return [run | self.run_changes]

    def branch(self):
        return MAIN

    def ancestor(self, base, head):
        return (base, head) in self.descends

    def private_receipts(self, run_id, attempt):
        assert (run_id, attempt) == (7, 1), (run_id, attempt)
        if not self.verified or self.artifact_changes.get("expired"):
            return []
        archive = self.archive()
        digest = "sha256:" + hashlib.sha256(archive).hexdigest()
        self.archive_bytes[digest] = archive
        return [PrivateCandidate(run_id, attempt, 900 + number, DIGEST, digest, len(archive))._replace(
            **self.artifact_changes) for number in range(self.reruns + 1)]

    def archive(self):
        component, _, version = self.tag.partition("/")
        record = {"component": component, "version": version, "commit": COMMIT, "digest": DIGEST,
                  "image": f"ghcr.io/isys3462-squad10hn/customer-{component}", "tag": self.tag}
        name = DIGEST[7:]
        files = {"candidate.json": json.dumps({"record": record | self.candidate_changes}).encode(),
                 f"evidence/{name}.manifest": MANIFEST, f"evidence/{name}.jsonl": b"attestation",
                 f"evidence/{name}.approval.json": b"approval",
                 **{f"image/{digest[7:]}": data for digest, data in BLOBS.items()}, **self.files}
        output = io.BytesIO()
        with ZipFile(output, "w") as out:
            for path, data in files.items():
                if data is not None:
                    out.writestr(path, data)
        return output.getvalue()

    def stage_candidate(self, receipt, dest):
        self.downloads.append((self.tag, receipt.approval_run - 900))
        dest.write_bytes(self.archive_bytes[receipt.archive_digest])
        dest.chmod(0o600)

    def download(self, *_):
        raise AssertionError("public download must not be used")

    def candidates(self, *_):
        raise AssertionError("public candidate discovery must not be used")


class PrivateSource:
    """Local source test double, intentionally separate from GitHub."""
    def __init__(self, fixtures):
        self.fixtures = fixtures

    def candidates(self, run, attempt):
        return self.fixtures.private_receipts(run, attempt)

    def stage(self, receipt, destination):
        return self.fixtures.stage_candidate(receipt, destination)


class Servers:
    def __init__(self, version="v0.0.2"):
        self.state = {role: {"halted": None, "services": {
            c: {"version": version, "commit": DEPLOYED, "failed": None} for c in components}}
            for role, components in HOSTS.items()}
        self.applied, self.requests = [], []
        self.unreachable, self.rejecting, self.halting = set(), set(), set()

    def service(self, role, component):
        return self.state[role]["services"][component]

    def current(self, role):
        if role in self.unreachable:
            raise OSError("unreachable")
        return self.state[role]

    @staticmethod
    def read(part):
        with part.open() as source:
            return source.read()

    def apply(self, role, parts):
        request, signature, manifest, attestation, approval, *blobs = sent = [
            self.read(part) for part in parts]
        assert (signature, manifest, attestation, approval) == (b"signed", MANIFEST, b"attestation", b"approval")
        assert blobs == list(BLOBS.values())
        assert [part.size for part in parts] == [len(data) for data in sent]
        request = json.loads(request)
        self.requests.append(request)
        self.applied.append((role, request["component"], request["version"]))
        if role in self.halting:
            self.state[role]["halted"] = "rollback was not verified"
        if role in self.halting | self.rejecting:
            raise ApplyFailed(f"{role} did not accept it")
        self.service(role, request["component"]).update(version=request["version"], commit=request["commit"])


class ProductionPoll(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.state = Path(temp.name)
        # The installed controller runs on Linux. Windows fixture runs still exercise the real
        # file fsync; only the unsupported directory-descriptor operation is substituted.
        if sys.platform == "win32":
            directory_sync = patch.object(production_poll, "sync_directory")
            directory_sync.start()
            self.addCleanup(directory_sync.stop)

    def tick(self, api, servers, **options):
        def sign(_key, _data, signature):
            signature.write_bytes(b"signed")
        result = poll(api, servers, self.state, Path("key"), sign, options.pop("public_check", lambda: None),
                      private_source=PrivateSource(api), **options)
        self.assertEqual([], list(self.state.glob("release-*")), "downloads must be cleaned up")
        return result

    def test_public_journey_brackets_each_replica(self):
        servers = Servers()
        observed = []
        self.assertTrue(self.tick(API("identity-service/v0.0.3"), servers,
                                  public_check=lambda: observed.append(len(servers.applied)))[1])
        self.assertEqual([0, 0, 1, 1, 2], observed)
        self.assertFalse((self.state / "public-smoke.halted").exists())

    def test_public_precheck_failure_prevents_every_download_and_release_and_hides_secrets(self):
        api, servers = API("identity-service/v0.0.3", "web/v0.0.3"), Servers()
        def fail():
            raise RuntimeError("private password")
        for _ in range(5):
            messages, healthy = self.tick(api, servers, public_check=fail)
            self.assertFalse(healthy)
            self.assertIn("before deployment candidate staging", " ".join(messages))
            self.assertNotIn("private password", str(messages))
        self.assertEqual([], api.downloads)
        self.assertEqual([], servers.applied)
        self.assertFalse((self.state / "public-smoke.halted").exists())

    def test_public_precheck_after_download_still_prevents_the_apply(self):
        api, servers = API("web/v0.0.3"), Servers()
        inspected = []
        def fail_after_download():
            inspected.append(len(api.downloads))
            if api.downloads:
                raise RuntimeError("portal became unavailable")
        messages, healthy = self.tick(api, servers, public_check=fail_after_download)
        self.assertFalse(healthy)
        self.assertIn("before deployment", " ".join(messages))
        self.assertEqual([0, 1], inspected)
        self.assertEqual([], servers.applied)
        self.assertFalse((self.state / "public-smoke.halted").exists())

    def test_public_postcheck_failure_holds_all_releases_across_later_ticks(self):
        servers = Servers()
        api = API("identity-service/v0.0.3", "web/v0.0.3")
        def fail_after_apply():
            if servers.applied:
                raise RuntimeError("private token")
        messages, healthy = self.tick(api, servers, public_check=fail_after_apply)
        self.assertFalse(healthy)
        self.assertIn("after deployment", " ".join(messages))
        self.assertNotIn("private token", str(messages))
        self.assertEqual([("backend-a", "identity-service", "v0.0.3")], servers.applied)
        self.assertTrue((self.state / "public-smoke.halted").is_file())
        self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual(1, len(servers.applied))

    def test_guest_rollback_finishes_before_mandatory_public_recovery_check(self):
        servers = Servers()
        servers.rejecting = {"backend-a"}
        observed = []
        current = servers.current
        def report(role):
            observed.append(("current", role))
            return current(role)
        servers.current = report
        def probe():
            observed.append(("public", len(servers.applied)))
            if servers.applied:
                raise RuntimeError("failed public recovery")
        self.assertFalse(self.tick(API("commerce-service/v0.0.3", "web/v0.0.3"),
                                   servers, public_check=probe)[1])
        self.assertEqual([("public", 0), ("current", "backend-a"), ("public", 1)], observed[-3:])
        self.assertTrue((self.state / "public-smoke.halted").exists())
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)

    def test_pending_hold_is_durable_before_sending_the_request(self):
        servers = Servers()
        marker = self.state / "public-smoke.halted"
        original = servers.apply
        seen = []
        def sync_file(_fd):
            self.assertTrue(marker.is_file())
            seen.append("file")
        def sync_directory(directory):
            self.assertEqual(self.state, directory)
            seen.append("directory")
        def apply(role, parts):
            self.assertEqual(["file", "directory"], seen)
            self.assertEqual({"role": role, "component": "web",
                              "previous": {"version": "v0.0.2", "commit": DEPLOYED},
                              "candidate": {"version": "v0.0.3", "commit": COMMIT, "digest": DIGEST}},
                             json.loads(marker.read_text()))
            original(role, parts)
        servers.apply = apply
        with patch.object(production_poll.os, "fsync", side_effect=sync_file), \
             patch.object(production_poll, "sync_directory", side_effect=sync_directory):
            self.assertTrue(self.tick(API("web/v0.0.3"), servers)[1])
        self.assertEqual(["file", "directory", "directory"], seen)
        self.assertFalse(marker.exists())

    def test_persistence_failure_never_sends_this_or_any_other_release(self):
        marker = self.state / "public-smoke.halted"
        api = API("commerce-service/v0.0.3", "web/v0.0.3")
        for target in ("file", "directory", "creation"):
            with self.subTest(target=target):
                marker.unlink(missing_ok=True)
                servers = Servers()
                original = Path.open
                def failing_open(path, *args, **kwargs):
                    if path == marker:
                        raise OSError("private detail")
                    return original(path, *args, **kwargs)
                context = (patch.object(production_poll.os, "fsync", side_effect=OSError("private detail"))
                           if target == "file" else
                           patch.object(production_poll, "sync_directory", side_effect=OSError("private detail"))
                           if target == "directory" else patch.object(Path, "open", failing_open))
                with context:
                    messages, healthy = self.tick(api, servers)
                self.assertFalse(healthy)
                self.assertIn("no release sent", str(messages))
                self.assertNotIn("private detail", str(messages))
                self.assertEqual([], servers.applied)
                self.assertEqual(target != "creation", marker.exists())

    def test_held_poll_only_reconciles_previously_authorized_guest_recovery(self):
        marker = self.state / "public-smoke.halted"
        marker.write_text("prior pending verification")
        servers = Servers()
        api = API("web/v0.0.3")
        servers.state["backend-a"]["halted"] = "rollback was not verified"
        observed = []
        original = servers.current
        def current(role):
            observed.append(role)
            return original(role)
        servers.current = current
        with patch.object(api, "data", side_effect=AssertionError("must not inspect releases")):
            messages, healthy = self.tick(api, servers, public_check=lambda: self.fail("not an authorized clearance"))
            self.assertFalse(healthy)
            self.assertIn("rollback was not verified", str(messages))
            self.assertEqual(list(HOSTS), observed)
            # Model the operator fixing the guest stop. No controller permission has changed.
            servers.state["backend-a"]["halted"] = None
            observed.clear()
            messages, healthy = self.tick(api, servers, public_check=lambda: self.fail("no automatic clearance"))
            self.assertFalse(healthy)
            self.assertIn("pending operator review", str(messages))
            self.assertEqual(list(HOSTS), observed)
        self.assertTrue(marker.exists())
        self.assertEqual([], servers.applied)

    def test_unexpected_recovery_revision_remains_held_even_when_guest_is_not_stopped(self):
        servers = Servers()
        original = servers.apply
        servers.rejecting = {"backend-a"}
        def replace_with_unexpected_revision(role, parts):
            servers.service(role, "commerce-service").update(version="v0.0.9", commit="e" * 40)
            original(role, parts)
        servers.apply = replace_with_unexpected_revision
        observed = []
        messages, healthy = self.tick(API("commerce-service/v0.0.3", "web/v0.0.3"), servers,
                                      public_check=lambda: observed.append(True))
        self.assertFalse(healthy)
        self.assertIn("guest recovery is unverified", str(messages))
        self.assertEqual([True, True], observed)
        self.assertTrue((self.state / "public-smoke.halted").exists())

    def test_interrupted_apply_cannot_forget_public_check(self):
        servers = Servers()
        api = API("web/v0.0.3")
        def interrupted(*_):
            self.assertTrue((self.state / "public-smoke.halted").is_file())
            raise KeyboardInterrupt()
        servers.apply = interrupted
        with self.assertRaises(KeyboardInterrupt):
            self.tick(api, servers)
        self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual([], servers.applied)

    def test_approved_release_is_deployed(self):
        servers = Servers()
        messages, healthy = self.tick(API("commerce-service/v0.0.3"), servers)
        self.assertTrue(healthy, messages)
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)
        self.assertEqual({"schema": 2, "target": "roomscanner-production", "role": "backend-a",
                          "component": "commerce-service", "version": "v0.0.3", "commit": COMMIT,
                          "image": "ghcr.io/isys3462-squad10hn/customer-commerce-service",
                          "digest": DIGEST}, servers.requests[0])

    def test_release_reaches_every_server_running_the_service_with_one_download(self):
        api, servers = API("identity-service/v0.0.3"), Servers()
        self.tick(api, servers)
        self.assertEqual(["backend-a", "backend-b"], [role for role, _, _ in servers.applied])
        self.assertEqual(1, len(api.downloads))

    def test_nothing_is_downloaded_when_everything_is_current(self):
        api, servers = API("web/v0.0.2"), Servers()
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual(([], []), (servers.applied, api.downloads))

    def test_an_older_release_never_replaces_a_newer_version(self):
        servers = Servers(version="v0.0.9")
        self.tick(API("web/v0.0.3"), servers)
        self.assertEqual([], servers.applied)

    def test_newest_means_highest_version_number(self):
        api = API("web/v0.0.9", "web/v0.0.10", "web/v0.0.2")
        servers = Servers()
        self.tick(api, servers)
        self.assertEqual([("web", "web", "v0.0.10")], servers.applied)

    def test_drafts_prereleases_and_foreign_tags_are_ignored(self):
        api = API("unknown/v1.0.0", "web/latest", "v9.9.9")
        api.releases += [release("web/v3.0.0", draft=True), release("web/v2.0.0", prerelease=True)]
        self.assertEqual({}, published_releases(api))

    # Releases that depend on each other

    def test_release_without_one_clear_compatibility_line_needs_a_reviewed_rollout(self):
        for body in (None, "", "Compatibility: coordinated", "Not rolling-compatible",
                     "Compatibility: rolling-compatible\nCompatibility: coordinated",
                     "Compatibility: rolling-compatible\nCompatibility: coordinated with api-gateway",
                     "Compatibility: rolling-compatible after web"):
            with self.subTest(body):
                api, servers = API("web/v0.0.3"), Servers()
                api.releases[0]["body"] = body
                api.releases.append(release("commerce-service/v0.0.3"))
                messages, healthy = self.tick(api, servers)
                self.assertFalse(healthy)
                self.assertTrue(any("by hand" in line for line in messages), messages)
                self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)

    def test_newer_release_cannot_skip_over_a_coordinated_one(self):
        api, servers = API("web/v0.0.3", "web/v0.0.4"), Servers()
        api.releases[0]["body"] = "Compatibility: coordinated"
        messages, _ = self.tick(api, servers)
        self.assertIn("v0.0.3", messages[0])
        self.assertEqual([], servers.applied)
        servers.service("web", "web")["version"] = "v0.0.3"
        self.tick(api, servers)
        self.assertEqual([("web", "web", "v0.0.4")], servers.applied)

    def test_second_signature_failure_stops_before_discovery(self):
        api, servers = API("identity-service/v0.0.3", "discovery-service/v0.0.3"), Servers()

        def sign(_key, request, signature):
            if json.loads(request.read_text())["role"] == "backend-b":
                raise OSError("private signer error")
            signature.write_bytes(b"signed")

        messages, healthy = poll(api, servers, self.state, Path("key"), sign, lambda: None, private_source=PrivateSource(api))
        self.assertFalse(healthy)
        self.assertNotIn("private signer error", str(messages))
        self.assertEqual([("backend-a", "identity-service", "v0.0.3")], servers.applied)
        self.assertTrue(any("different versions of identity-service" in m for m in messages))

    def test_failure_on_the_second_server_holds_every_other_service(self):
        api, servers = API("identity-service/v0.0.3", "web/v0.0.3"), Servers()
        servers.rejecting = {"backend-b"}
        marker = self.state / "public-smoke.halted"
        for _ in range(2):
            messages, healthy = self.tick(api, servers)
            self.assertFalse(healthy)
            self.assertTrue(marker.exists(), messages)
        self.assertNotIn("web", [component for _, component, _ in servers.applied])
        servers.rejecting = set()
        api.releases.append(release("identity-service/v0.0.4"))
        # Simulate an authorized operator's independent recovery verification and clearance.
        marker.unlink()
        self.tick(api, servers)
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual([("backend-a", "identity-service", "v0.0.4"), ("backend-b", "identity-service", "v0.0.4"),
                          ("web", "web", "v0.0.3")], servers.applied[-3:])

    def test_unfinished_release_build_waits_without_failing(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.run_changes = {"status": "in_progress", "conclusion": None}
        messages, healthy = self.tick(api, servers)
        self.assertTrue(healthy)
        self.assertIn("web v0.0.3", messages[0])
        self.assertEqual([], servers.applied)

    def test_release_without_a_build_yet_waits(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.built = False
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual([], servers.applied)

    def test_release_published_during_a_deployment_is_picked_up_next_time(self):
        api, servers = API("web/v0.0.3"), Servers()
        original = servers.apply
        def publish_during_apply(role, parts):
            api.releases.append(release("web/v0.0.4"))
            original(role, parts)
        servers.apply = publish_during_apply
        self.tick(api, servers)
        servers.apply = original
        self.tick(api, servers)
        self.assertEqual(["v0.0.3", "v0.0.4"], [version for _, _, version in servers.applied])

    def test_deleted_release_does_not_bring_back_the_one_before(self):
        servers = Servers()
        self.tick(API("web/v0.0.3", "web/v0.0.4"), servers)
        self.assertEqual([], self.tick(API("web/v0.0.3"), servers)[0])
        self.assertEqual([("web", "web", "v0.0.4")], servers.applied)

    def test_private_staging_failure_changes_nothing(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.stage_candidate = lambda *_: (_ for _ in ()).throw(URLError("https://storage.example/?sig=secret"))
        messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertNotIn("secret", messages[0])
        self.assertEqual([], servers.applied)

    def test_failed_or_foreign_release_build_is_refused(self):
        for change in ({"conclusion": "failure"}, {"event": "workflow_dispatch"},
                       {"path": ".github/workflows/other.yml"}, {"head_repository": {"id": 1, "full_name": "x/y"}}):
            with self.subTest(change):
                api, servers = API("web/v0.0.3"), Servers()
                api.run_changes = change
                self.assertFalse(self.tick(api, servers)[1])
                self.assertEqual([], servers.applied)

    def test_release_outside_reviewed_main_is_refused(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.descends.remove((COMMIT, MAIN))
        self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual([], servers.applied)

    def test_a_version_that_already_failed_is_not_retried(self):
        api, servers = API("web/v0.0.3"), Servers()
        servers.service("web", "web")["failed"] = "v0.0.3"
        messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertIn("publish a newer release", messages[0])
        self.assertEqual(([], []), (servers.applied, api.downloads))

    def test_a_release_after_a_failed_one_is_deployed(self):
        servers = Servers()
        servers.service("web", "web")["failed"] = "v0.0.3"
        self.assertTrue(self.tick(API("web/v0.0.4"), servers)[1])
        self.assertEqual([("web", "web", "v0.0.4")], servers.applied)

    def test_failure_on_the_first_server_protects_the_second(self):
        servers = Servers()
        servers.rejecting = {"backend-a"}
        self.assertFalse(self.tick(API("review-service/v0.0.3"), servers)[1])
        self.assertEqual([("backend-a", "review-service", "v0.0.3")], servers.applied)

    def test_a_failed_service_on_one_server_is_not_started_on_the_other(self):
        servers = Servers()
        servers.service("backend-b", "review-service")["failed"] = "v0.0.3"
        self.assertFalse(self.tick(API("review-service/v0.0.3"), servers)[1])
        self.assertEqual([], servers.applied)

    def test_release_waits_for_its_approval_in_github(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.verified = False
        messages, healthy = self.tick(api, servers)
        self.assertTrue(healthy)
        self.assertIn("authorized private candidate", messages[0])
        self.assertEqual([], servers.applied)

    def test_approval_that_a_person_asked_for_again_counts(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.producer_changes = {"event": "workflow_dispatch"}
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual([("web", "web", "v0.0.3")], servers.applied)

    def test_newest_copy_of_a_candidate_is_used(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.reruns = 1
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual([("web/v0.0.3", 1)], api.downloads)

    def test_candidate_from_another_workflow_is_refused(self):
        for change in ({"path": ".github/workflows/ci.yml"}, {"path": ".github/workflows/production-candidate.yml"},
                       {"event": "pull_request"}, {"event": "push"}, {"head_branch": "feature"}, {"run_attempt": 2},
                       {"status": "in_progress"}, {"id": 901},
                       {"conclusion": "failure"}, {"head_sha": "d" * 40},
                       {"head_repository": {"id": 1, "full_name": "x/y"}}):
            with self.subTest(change):
                api, servers = API("web/v0.0.3"), Servers()
                api.producer_changes = change
                self.tick(api, servers)
                self.assertEqual(([], []), (servers.applied, api.downloads))

    def test_expired_candidate_waits_for_a_new_one(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.artifact_changes = {"expired": True}
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual([], servers.applied)

    def test_receipt_must_bind_exact_release_attempt_and_image_digest(self):
        for change in ({"release_run": 8}, {"release_attempt": 2}, {"image_digest": "sha256:" + "1" * 64},
                       {"archive_size": 1}, {"archive_digest": "sha256:" + "2" * 64}):
            with self.subTest(change=change):
                api, servers = API("web/v0.0.3"), Servers()
                api.artifact_changes = change
                self.tick(api, servers)
                self.assertEqual([], servers.applied)

    def test_modified_bytes_or_unprotected_file_never_reach_a_guest(self):
        for change in ("checksum", "mode", "symlink", "hardlink"):
            with self.subTest(change=change):
                api, servers = API("web/v0.0.3"), Servers()
                stage = api.stage_candidate
                def damage(receipt, dest):
                    stage(receipt, dest)
                    if change == "checksum":
                        content = dest.read_bytes()
                        dest.write_bytes(bytes([content[0] ^ 1]) + content[1:])
                    elif change == "mode":
                        dest.chmod(0o644)
                    else:
                        alias = dest.with_name("alias")
                        dest.rename(alias)
                        if change == "symlink":
                            dest.symlink_to(alias)
                        else:
                            os.link(alias, dest)
                api.stage_candidate = damage
                messages, healthy = self.tick(api, servers)
                self.assertFalse(healthy)
                self.assertEqual([], servers.applied)

    def test_snapshot_is_not_changed_by_a_retained_same_inode_writer(self):
        api, servers = API("web/v0.0.3"), Servers()
        stage = api.stage_candidate
        writers = []
        observed = []

        def stage_with_open_writer(receipt, dest):
            stage(receipt, dest)
            writer = dest.open("r+b")
            self.addCleanup(writer.close)
            writers.append(writer)

        def mutate_source_then_parse(snapshot):
            writer = writers[0]
            source_info = os.fstat(writer.fileno())
            snapshot_info = os.fstat(snapshot.fileno())
            self.assertNotEqual((source_info.st_dev, source_info.st_ino),
                                (snapshot_info.st_dev, snapshot_info.st_ino))
            self.assertEqual(0, snapshot_info.st_nlink)
            writer.seek(0)
            writer.write(b"overwritten after verification")
            writer.flush()
            writer.seek(0)
            observed.append(writer.read(30))
            return ZipFile(snapshot)

        api.stage_candidate = stage_with_open_writer
        with patch.object(production_poll, "ZipFile", side_effect=mutate_source_then_parse):
            self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual([b"overwritten after verification"], observed)
        self.assertEqual([("web", "web", "v0.0.3")], servers.applied)

    def test_partial_source_during_snapshot_copy_is_refused(self):
        api, servers = API("web/v0.0.3"), Servers()
        original_stat = os.fstat
        writers = []
        stage = api.stage_candidate

        def stage_with_open_writer(receipt, dest):
            stage(receipt, dest)
            writer = dest.open("r+b")
            self.addCleanup(writer.close)
            writers.append(writer)

        def truncate_after_initial_stat(fd):
            info = original_stat(fd)
            if writers and not writers[0].closed:
                writer = writers[0]
                source_info = original_stat(writer.fileno())
                if (source_info.st_dev, source_info.st_ino) == (info.st_dev, info.st_ino):
                    writer.truncate(info.st_size // 2)
                    writer.close()
            return info

        api.stage_candidate = stage_with_open_writer
        with patch.object(production_poll.os, "fstat", side_effect=truncate_after_initial_stat):
            messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertIn("private candidate archive checksum mismatch", " ".join(messages))
        self.assertEqual([], servers.applied)

    def test_production_cannot_use_the_inherited_public_download(self):
        with patch.object(production_poll.Github, "download") as inherited:
            with self.assertRaisesRegex(Refused, "public deployment archive download is forbidden"):
                production_poll.ReleaseGithub("not-a-real-token").download({}, Path("unused"))
        inherited.assert_not_called()

    def test_conflicting_receipts_with_same_approval_run_are_refused(self):
        api, servers = API("web/v0.0.3"), Servers()
        def duplicates(run, attempt):
            receipt = original(run, attempt)[0]
            return [receipt, receipt._replace(image_digest="sha256:" + "1" * 64)]
        original = api.private_receipts
        api.private_receipts = duplicates
        messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertIn("conflicting private receipts", " ".join(messages))
        self.assertEqual(([], []), (servers.applied, api.downloads))

    def test_no_receipt_means_no_public_fallback(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.private_receipts = Mock(return_value=[])
        api.candidates = Mock(side_effect=AssertionError("public discovery"))
        api.download = Mock(side_effect=AssertionError("public download"))
        self.tick(api, servers)
        self.assertEqual([], servers.applied)
        api.candidates.assert_not_called()
        api.download.assert_not_called()

    def test_candidate_must_match_the_tag_and_commit(self):
        for change in ({"component": "api-gateway"}, {"version": "v0.0.4"}, {"commit": "c" * 40},
                       {"image": "ghcr.io/other/web"}, {"digest": "latest"}, {"digest": "sha256:" + "e" * 64}):
            with self.subTest(change):
                api, servers = API("web/v0.0.3"), Servers()
                api.candidate_changes = change
                self.assertFalse(self.tick(api, servers)[1])
                self.assertEqual([], servers.applied)

    def test_incomplete_or_oversized_candidate_is_refused(self):
        for change in ({"candidate.json": b"x" * 9000}, {f"evidence/{DIGEST[7:]}.manifest": b"{}"},
                       {f"evidence/{DIGEST[7:]}.jsonl": None},
                       {f"evidence/{DIGEST[7:]}.approval.json": None}, {f"image/{LAYERS[0]['digest'][7:]}": None},
                       {f"image/{LAYERS[0]['digest'][7:]}": b"longer than the manifest says"}):
            with self.subTest(list(change)):
                api, servers = API("web/v0.0.3"), Servers()
                api.files = change
                self.assertFalse(self.tick(api, servers)[1])
                self.assertEqual([], servers.applied)

    def test_release_must_descend_from_the_deployed_commit(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.descends.remove((DEPLOYED, COMMIT))
        messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertIn("does not include", messages[0])
        self.assertEqual(([], []), (servers.applied, api.downloads))

    def test_two_versions_of_the_same_commit_can_follow_each_other(self):
        api, servers = API("web/v0.0.3"), Servers()
        servers.service("web", "web")["commit"] = COMMIT
        self.assertTrue(self.tick(api, servers)[1])

    def test_damaged_private_archive_does_not_block_the_others(self):
        api, servers = API("commerce-service/v0.0.3", "web/v0.0.3"), Servers()
        original = api.stage_candidate
        def damage_commerce(artifact, dest):
            original(artifact, dest)
            if "commerce" in api.tag:
                dest.write_bytes(b"not a zip")
        api.stage_candidate = damage_commerce
        self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual([("web", "web", "v0.0.3")], servers.applied)

    def test_nothing_deploys_while_a_server_is_halted(self):
        servers = Servers()
        servers.state["backend-b"]["halted"] = "rollback of event-service was not verified"
        messages, healthy = self.tick(API("web/v0.0.3"), servers)
        self.assertFalse(healthy)
        self.assertIn("event-service", " ".join(messages))
        self.assertEqual([], servers.applied)

    def test_nothing_deploys_while_a_server_cannot_say_that_it_is_not_halted(self):
        servers = Servers()
        servers.unreachable = {"backend-b"}
        self.assertFalse(self.tick(API("web/v0.0.3"), servers)[1])
        self.assertEqual([], servers.applied)

    def test_baseline_rejection_before_a_guest_journal_cannot_clear_hold(self):
        api, servers = API("commerce-service/v0.0.3", "web/v0.0.3"), Servers()
        # A failed local digest/readiness/authentication check can reject before a guest journal
        # is written, leaving the saved prior revision and no guest stop flag. Public sign-in
        # can still succeed (e.g. the affected service is Commerce). Neither result proves it.
        servers.rejecting = {"backend-a"}
        observed = []
        messages, healthy = self.tick(api, servers, public_check=lambda: observed.append(True))
        self.assertFalse(healthy)
        self.assertIn("local recovery needs operator verification", str(messages))
        self.assertEqual([True, True, True], observed)
        self.assertEqual(DEPLOYED, servers.service("backend-a", "commerce-service")["commit"])
        self.assertIsNone(servers.state["backend-a"]["halted"])
        self.assertTrue((self.state / "public-smoke.halted").is_file())
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)
        self.assertFalse(self.tick(api, servers, public_check=lambda: observed.append(True))[1])
        self.assertEqual([True, True, True], observed)
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)

    def test_failed_apply_holds_without_retries_even_for_a_newer_release(self):
        api, servers = API("commerce-service/v0.0.3", "web/v0.0.3"), Servers()
        servers.rejecting = {"backend-a"}
        self.tick(api, servers)
        api.releases.append(release("commerce-service/v0.0.4"))
        with patch.object(production_poll, "RETRY_SECONDS", 0):
            messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertIn("pending operator review", str(messages))
        self.assertEqual(1, len(api.downloads))
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)

    def test_only_the_chosen_service_deploys_during_a_rehearsal(self):
        servers = Servers()
        messages, _ = self.tick(API("commerce-service/v0.0.3", "web/v0.0.3"), servers, only="web")
        self.assertIn("only web", messages[0])
        self.assertEqual([("web", "web", "v0.0.3")], servers.applied)

    def test_server_that_goes_silent_after_a_failure_ends_the_check(self):
        servers = Servers()
        servers.rejecting = {"backend-a"}
        original = servers.apply
        def lose_server(role, parts):
            servers.unreachable.add(role)
            original(role, parts)
        servers.apply = lose_server
        self.assertFalse(self.tick(API("commerce-service/v0.0.3", "web/v0.0.3"), servers)[1])
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)

    def test_failed_rollback_ends_the_check_before_the_next_service(self):
        servers = Servers()
        servers.halting = {"backend-a"}
        api = API("commerce-service/v0.0.3", "web/v0.0.3")
        for _ in range(2):
            self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)

    def test_operator_verified_rollback_lets_the_next_check_deploy_the_others(self):
        servers = Servers()
        servers.rejecting = {"backend-a"}
        api = API("commerce-service/v0.0.3", "web/v0.0.3")
        self.tick(api, servers)
        servers.service("backend-a", "commerce-service")["failed"] = "v0.0.3"
        marker = self.state / "public-smoke.halted"
        self.assertFalse(self.tick(api, servers)[1])
        self.assertTrue(marker.exists())
        # Fixture stands for the authorized operator's external, positive digest, readiness
        # and both authenticated checks. A saved failure/rollback revision alone did not clear it.
        marker.unlink()
        self.tick(api, servers)
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3"), ("web", "web", "v0.0.3")], servers.applied)

    def test_registry_goes_first_and_web_last(self):
        servers = Servers()
        self.tick(API("web/v0.0.3", "api-gateway/v0.0.3", "event-service/v0.0.3", "service-registry/v0.0.3"), servers)
        self.assertEqual(["service-registry", "event-service", "api-gateway", "web"],
                         [component for _, component, _ in servers.applied])


class DurableDirectory(unittest.TestCase):
    def test_file_creation_requires_directory_descriptor_sync_and_close(self):
        with patch.object(production_poll.os, "open", return_value=123) as opened, \
             patch.object(production_poll.os, "fsync") as synced, patch.object(production_poll.os, "close") as closed:
            production_poll.sync_directory(Path("state"))
            opened.assert_called_once_with(Path("state"), production_poll.os.O_RDONLY |
                                           getattr(production_poll.os, "O_DIRECTORY", 0))
            synced.assert_called_once_with(123)
            closed.assert_called_once_with(123)
            synced.side_effect = OSError("sync failed")
            with self.assertRaises(OSError):
                production_poll.sync_directory(Path("state"))
            self.assertEqual(2, closed.call_count)


class Alerts(unittest.TestCase):
    URL = "https://chat.example/secret"

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.state, self.sent = Path(temp.name), []
        if sys.platform == "win32":
            directory_sync = patch.object(production_poll, "sync_directory")
            directory_sync.start()
            self.addCleanup(directory_sync.stop)

    def alert(self, *messages, healthy=False):
        def send(request, timeout):
            self.sent.append(json.loads(request.data)["content"])
            return io.BytesIO()
        with patch("production_poll.urlopen", send):
            return alert(self.state, self.URL, messages, healthy)

    def test_operator_hears_once_about_each_problem_and_its_end(self):
        self.alert("every service is current", healthy=True)
        self.assertEqual([], self.sent)
        for _ in range(3):
            self.alert("deployed web v0.0.3 to web", "refused: identity-service v0.0.3: reason")
        self.alert("refused: identity-service v0.0.3: reason")
        self.assertEqual(1, len(self.sent))
        self.assertIn("identity-service v0.0.3: reason", self.sent[0])
        self.alert("backend-a: stopped: rollback was not verified")
        self.alert(healthy=True)
        self.alert(healthy=True)
        self.assertEqual(3, len(self.sent))
        self.assertIn("working again", self.sent[2])

    def test_order_of_the_same_problems_does_not_matter(self):
        self.alert("refused: a", "held: b")
        self.alert("held: b", "refused: a")
        self.assertEqual(1, len(self.sent))

    def test_waiting_release_does_not_count_as_repaired(self):
        self.alert("refused: web v0.0.3: reason")
        self.alert("waiting: web v0.0.4: its build is still running", healthy=True)
        self.assertEqual(1, len(self.sent))
        self.alert("deployed web v0.0.4 to web", healthy=True)
        self.assertEqual(2, len(self.sent))

    def test_unusable_address_is_not_shown(self):
        with patch("sys.stderr", new_callable=io.StringIO) as errors:
            self.assertFalse(alert(self.state, "chat.example/secret", ["refused: x"], False))
        self.assertNotIn("secret", errors.getvalue())

    def test_alert_that_cannot_be_sent_is_tried_again_without_showing_its_address(self):
        with patch("production_poll.urlopen", side_effect=URLError(self.URL)), \
                patch("sys.stderr", new_callable=io.StringIO) as errors:
            self.assertFalse(alert(self.state, self.URL, ["refused: x"], False))
        self.assertNotIn("secret", errors.getvalue())
        self.assertTrue(self.alert("refused: x"))
        self.assertEqual(1, len(self.sent))

    def test_persisted_recovery_hold_reports_the_same_on_later_ticks(self):
        servers = Servers()
        servers.rejecting = {"backend-a"}
        def sign(_key, _data, signature):
            signature.write_bytes(b"signed")
        api = API("commerce-service/v0.0.3")
        first, second, third = (poll(api, servers, self.state, Path("key"), sign, lambda: None, private_source=PrivateSource(api))[0]
                                for _ in range(3))
        self.assertIn("local recovery needs operator verification", str(first))
        self.assertEqual(second, third)


class Command(unittest.TestCase):
    def run_main(self, state, *, only=None, rollback_verified=True, rehearsal=False, protection=None, **changes):
        protection = protection or {}
        (state / "github-read-token").write_text("token")
        (state / "alert-url").write_text("https://chat.example/secret\n")
        operator = state / "operator"
        operator.mkdir(exist_ok=True)
        if rollback_verified:
            (operator / "rollback-verified").write_text("2027-01-03 web/v0.0.3\n")
        if rehearsal:
            (operator / "rehearsal").write_text(f"ONLY=--only={only}\n", newline="\n")
        # Model the existing root-owned configuration boundary without requiring the
        # synthetic test user to own real root directories or changing permissions.
        real_lstat, real_fstat = Path.lstat, os.fstat
        directories = {operator, *operator.parents}

        def metadata(item, field, default_mode):
            return SimpleNamespace(st_mode=stat.S_IFMT(item.st_mode) | protection.get(field + "_mode", default_mode),
                                   st_uid=protection.get(field + "_owner", 0),
                                   st_nlink=protection.get(field + "_links", getattr(item, "st_nlink", 1)),
                                   st_size=item.st_size, st_dev=getattr(item, "st_dev", 0),
                                   st_ino=getattr(item, "st_ino", 0))

        def fixture_lstat(path):
            if path == operator / "rehearsal" and protection.get("rehearsal_lookup_error"):
                raise PermissionError("private fixture path")
            item = real_lstat(path)
            if path in directories:
                return metadata(item, "directory" if path == operator else "parent", 0o750)
            if path.parent == operator:
                return metadata(item, "record", 0o640)
            return item

        def fixture_fstat(fd):
            item = real_fstat(fd)
            return metadata(item, "opened", 0o640)

        changes.setdefault("private_candidate_source", Mock(return_value=Mock()))
        arguments = ["production_poll.py", "--state-dir", str(state), "--ssh-config", "/dev/null"]
        if only is not None:
            arguments += ["--only", only]
        with patch.object(sys, "argv", arguments), patch.dict("os.environ", CREDENTIALS_DIRECTORY=str(state)), \
                patch.object(production_poll, "OPERATOR_CONFIGURATION", operator, create=True), \
                patch.object(Path, "lstat", fixture_lstat), patch.object(os, "fstat", fixture_fstat), \
                patch("builtins.print") as output, patch.multiple(production_poll, **changes), \
                patch("production_poll.require_automatic_authorization"), patch("production_poll.urlopen") as alerts:
            code = production_poll.main()
            self.alerts = alerts.call_args_list
        return code, " ".join(str(call.args[0]) for call in output.call_args_list)

    def test_switched_off_refuses_before_credentials_api_ssh_or_state(self):
        for sample in (None, "invalid", '{"approval": true}', '{"adr": "accepted"}'):
            with self.subTest(sample=sample), TemporaryDirectory() as directory:
                state = Path(directory)
                # Even a rollback marker and a plausible-looking file cannot grant approval.
                (state / "rollback-verified").write_text("operator")
                if sample is not None:
                    (state / "activation-policy.json").write_text(sample)
                arguments = ["production_poll.py", "--state-dir", str(state), "--ssh-config", "/dev/null"]
                with patch.object(sys, "argv", arguments), patch.dict("os.environ", clear=True), \
                        patch("builtins.print") as output, patch("production_poll.ReleaseGithub") as github, \
                        patch("production_poll.SshServers") as ssh, patch("production_poll.locked") as state_lock, \
                        patch("production_poll.sign_manifest") as sign, \
                        patch("production_poll.require_rollout_scope") as scope, \
                        patch("production_poll.private_candidate_source") as source:
                    self.assertEqual(production_poll.main(), 1)
                self.assertIn("is switched off", str(output.call_args))
                for mock in (github, ssh, state_lock, sign, scope, source):
                    mock.assert_not_called()

    def test_uncommissioned_private_source_refuses_before_credentials_api_ssh_or_state(self):
        with TemporaryDirectory() as directory:
            state = Path(directory)
            arguments = ["production_poll.py", "--state-dir", str(state), "--ssh-config", "/dev/null"]
            with patch.object(sys, "argv", arguments), patch.dict("os.environ", clear=True), \
                    patch("production_poll.require_automatic_authorization"), patch("production_poll.require_rollout_scope"), \
                    patch("builtins.print") as output, patch("production_poll.ReleaseGithub") as github, \
                    patch("production_poll.SshServers") as ssh, patch("production_poll.locked") as state_lock:
                self.assertEqual(production_poll.main(), 1)
            self.assertIn("not commissioned", str(output.call_args))
            for operation in (github, ssh, state_lock):
                operation.assert_not_called()

    def test_unscoped_controller_cannot_run_before_the_operator_verified_rollback(self):
        with TemporaryDirectory() as directory:
            state = Path(directory)
            poller = Mock(return_value=([], True))
            code, output = self.run_main(state, rollback_verified=False, poll=poller)
            self.assertEqual(code, 1)
            self.assertIn("verified Production rollback", output)
            poller.assert_not_called()

    def test_ordinary_scope_holds_for_any_armed_or_unreadable_rehearsal_record(self):
        for contents in (b"", b"ONLY=--only=web\n", b"invalid", None):
            with self.subTest(contents=contents), TemporaryDirectory() as directory:
                state = Path(directory)
                operator = state / "operator"
                operator.mkdir()
                if contents is not None:
                    (operator / "rehearsal").write_bytes(contents)
                poller, github, ssh, lock = Mock(), Mock(), Mock(), Mock()
                code, output = self.run_main(state, protection={"rehearsal_lookup_error": contents is None},
                                             poll=poller, ReleaseGithub=github, SshServers=ssh, locked=lock)
                self.assertEqual(code, 1)
                self.assertIn("ordinary delivery held", output)
                self.assertNotIn("private fixture path", output)
                for operation in (poller, github, ssh, lock):
                    operation.assert_not_called()

    def test_both_scopes_require_existing_root_owned_nonwritable_configuration_and_record(self):
        for only in (None, "web"):
            for changes in ({"directory_owner": 1000}, {"directory_mode": 0o770},
                            {"parent_owner": 1000}, {"parent_mode": 0o777},
                            {"record_owner": 1000}, {"record_mode": 0o664}, {"record_links": 2}):
                with self.subTest(only=only, changes=changes), TemporaryDirectory() as directory:
                    poller, github, ssh, lock = Mock(), Mock(), Mock(), Mock()
                    code, _ = self.run_main(Path(directory), only=only, rollback_verified=only is None,
                                            rehearsal=only is not None, protection=changes, poll=poller,
                                            ReleaseGithub=github, SshServers=ssh, locked=lock)
                    self.assertEqual(code, 1)
                    for operation in (poller, github, ssh, lock):
                        operation.assert_not_called()

    def test_rehearsal_refuses_unprotected_opened_record(self):
        for changes in ({"opened_owner": 1000}, {"opened_mode": 0o662}, {"opened_links": 2}):
            with self.subTest(changes=changes), TemporaryDirectory() as directory:
                poller = Mock(return_value=([], True))
                code, _ = self.run_main(Path(directory), only="web", rollback_verified=False,
                                        rehearsal=True, protection=changes, poll=poller)
                self.assertEqual(code, 1)
                poller.assert_not_called()

    def test_placeholder_rollback_or_rehearsal_files_do_not_establish_the_operator_record(self):
        for name, only in (("rollback-verified", None), ("rehearsal", "web")):
            for kind in ("empty", "directory", "symlink"):
                with self.subTest(name=name, kind=kind), TemporaryDirectory() as directory:
                    state = Path(directory)
                    operator = state / "operator"
                    operator.mkdir()
                    marker = operator / name
                    if kind == "empty":
                        marker.touch()
                    elif kind == "directory":
                        marker.mkdir()
                    else:
                        target = operator / "different"
                        target.write_text("fixture")
                        marker.symlink_to(target)
                    poller = Mock(return_value=([], True))
                    code, _ = self.run_main(state, only=only, rollback_verified=False, poll=poller)
                    self.assertEqual(code, 1)
                    poller.assert_not_called()

    def test_rehearsal_requires_the_existing_operator_record_and_a_single_placement(self):
        for only, armed in (("web", False), ("identity-service", True), ("review-service", True)):
            with self.subTest(only=only, armed=armed), TemporaryDirectory() as directory:
                poller = Mock(return_value=([], True))
                code, output = self.run_main(Path(directory), only=only, rollback_verified=False,
                                             rehearsal=armed, poll=poller)
                self.assertEqual(code, 1)
                self.assertIn("rehearsal", output)
                poller.assert_not_called()
        with TemporaryDirectory() as directory:
            poller = Mock(return_value=([], True))
            code, _ = self.run_main(Path(directory), only="web", rollback_verified=False,
                                    rehearsal=True, poll=poller)
            self.assertEqual(code, 0)
            self.assertEqual(poller.call_args.args[-1], "web")

    def test_rehearsal_record_binds_exact_component(self):
        for record in (b"ONLY=--only=commerce-service\n", b"invalid", b"ONLY=--only=web\nOTHER=x\n",
                       b"ONLY=--only=web\nONLY=--only=commerce-service\n", b"ONLY=--only=web\n\n",
                       b"ONLY=--only=web\x00", b"ONLY=--only=web" + b"x" * 1024):
            with self.subTest(record=record), TemporaryDirectory() as directory:
                state = Path(directory)
                operator = state / "operator"
                operator.mkdir()
                (operator / "rehearsal").write_bytes(record)
                poller = Mock(return_value=([], True))
                with patch.dict("os.environ", {"ONLY": "--only=web"}):
                    code, output = self.run_main(state, only="web", rollback_verified=False, poll=poller)
                self.assertEqual(code, 1)
                self.assertIn("rehearsal", output)
                poller.assert_not_called()

        # The documented single line is valid with or without its final newline.
        with TemporaryDirectory() as directory:
            state = Path(directory)
            operator = state / "operator"
            operator.mkdir()
            (operator / "rehearsal").write_bytes(b"ONLY=--only=web")
            poller = Mock(return_value=([], True))
            code, _ = self.run_main(state, only="web", rollback_verified=False, poll=poller)
            self.assertEqual(code, 0)
            self.assertEqual(poller.call_args.args[-1], "web")

    def test_unreadable_rehearsal_record_fails_before_other_operations(self):
        with TemporaryDirectory() as directory:
            state = Path(directory)
            operator = state / "operator"
            operator.mkdir()
            (operator / "rehearsal").write_text("ONLY=--only=web\n")
            poller = Mock(return_value=([], True))
            github, ssh, lock = Mock(), Mock(), Mock()
            with patch("production_poll.os.open", side_effect=PermissionError("private fixture path")):
                code, output = self.run_main(state, only="web", rollback_verified=False, poll=poller,
                                             ReleaseGithub=github, SshServers=ssh, locked=lock)
            self.assertEqual(code, 1)
            self.assertIn("rehearsal", output)
            self.assertNotIn("private fixture path", output)
            for operation in (poller, github, ssh, lock):
                operation.assert_not_called()

    def test_rollout_scope_refusal_precedes_credentials_api_ssh_or_state(self):
        with TemporaryDirectory() as directory:
            state = Path(directory)
            arguments = ["production_poll.py", "--state-dir", str(state), "--ssh-config", "/dev/null"]
            with patch.object(sys, "argv", arguments), patch.dict("os.environ", clear=True), \
                    patch.object(production_poll, "OPERATOR_CONFIGURATION", state, create=True), \
                    patch("production_poll.require_automatic_authorization"), \
                    patch("builtins.print"), patch("production_poll.ReleaseGithub") as github, \
                    patch("production_poll.SshServers") as ssh, patch("production_poll.locked") as lock:
                self.assertEqual(production_poll.main(), 1)
            for operation in (github, ssh, lock):
                operation.assert_not_called()

    def test_scope_is_rechecked_under_lock_before_any_cleanup_or_dispatch(self):
        for change in ("arm rehearsal", "change rehearsal component", "remove rollback proof"):
            with self.subTest(change=change), TemporaryDirectory() as directory:
                state = Path(directory)
                operator = state / "operator"
                leftover = state / "release-stale"
                leftover.mkdir()
                (leftover / "fixture").write_bytes(b"kept if scope changes")
                only = "web" if change == "change rehearsal component" else None
                entered = []

                @contextmanager
                def change_at_lock(path):
                    self.assertEqual(path, state / "production.lock")
                    entered.append(path)
                    if change == "arm rehearsal":
                        (operator / "rehearsal").write_bytes(b"ONLY=--only=web\n")
                    elif change == "change rehearsal component":
                        (operator / "rehearsal").write_bytes(b"ONLY=--only=commerce-service\n")
                    else:
                        (operator / "rollback-verified").unlink()
                    yield

                poller, github, ssh, sign = Mock(), Mock(), Mock(), Mock()
                cleanup = Mock()
                with patch.object(production_poll.shutil, "rmtree", cleanup):
                    code, output = self.run_main(state, only=only, rollback_verified=only is None,
                                                 rehearsal=only is not None, locked=change_at_lock,
                                                 poll=poller, ReleaseGithub=github, SshServers=ssh,
                                                 sign_manifest=sign)
                    self.assertEqual(code, 1)
                    self.assertEqual(output, "operator rollout scope changed before the controller acquired its lock; delivery held")
                    self.assertEqual(entered, [state / "production.lock"])
                    self.assertEqual((leftover / "fixture").read_bytes(), b"kept if scope changes")
                    for operation in (poller, github, ssh, sign, cleanup):
                        operation.assert_not_called()
                    self.assertEqual(self.alerts, [])

    def test_github_outage_is_reported_without_details(self):
        def outage(*_, **__):
            raise URLError("secret")
        with TemporaryDirectory() as state:
            code, output = self.run_main(Path(state), poll=outage)
        self.assertEqual(1, code)
        self.assertIn("GitHub", output)
        self.assertNotIn("secret", output)
        self.assertEqual(1, len(self.alerts))

    def test_overlapping_check_waits(self):
        with TemporaryDirectory() as state, production_poll.locked(Path(state) / "production.lock"):
            code, output = self.run_main(Path(state), poll=lambda *_, **__: self.fail("must not run"))
        self.assertEqual(0, code)
        self.assertIn("still running", output)

    def test_files_left_by_a_killed_check_are_removed(self):
        with TemporaryDirectory() as state:
            left_over = Path(state) / "release-old"
            left_over.mkdir()
            (left_over / "image.zip").write_text("x")
            code, output = self.run_main(Path(state), poll=lambda *_, **__: ([], True))
            self.assertFalse(left_over.exists())
        self.assertEqual((0, "every service runs its newest release"), (code, output))


class Transport(unittest.TestCase):
    def servers(self, script):
        return SshServers(lambda role: [sys.executable, "-c", script, role])

    @staticmethod
    def parts(*contents):
        return [production_poll.Part(len(data), lambda data=data: io.BytesIO(data)) for data in contents]

    def test_request_states_five_sizes_and_sends_the_parts_in_order(self):
        with TemporaryDirectory() as temp:
            received = Path(temp) / "received"
            save = f"import sys; open({str(received)!r}, 'wb').write(sys.stdin.buffer.read())"
            self.servers(save).apply("web", self.parts(
                b"request", b"sig", b"manifest", b"proof", b"approved", b"config", b"layer"))
            with received.open("rb") as stream:
                self.assertEqual(b"apply 7 3 8 5 8\nrequestsigmanifestproofapprovedconfiglayer",
                                 stream.read())

    def test_stuck_server_is_given_up(self):
        never_reads = "import time; time.sleep(20)"
        never_answers = "import sys, time; sys.stdin.buffer.read(); time.sleep(20)"
        with patch.object(production_poll, "APPLY_SECONDS", 1):
            for script in (never_reads, never_answers):
                with self.subTest(script):
                    started = time.monotonic()
                    with self.assertRaises(ApplyFailed):
                        self.servers(script).apply("web", self.parts(*[b"x" * 1_000_000] * 7))
                    self.assertLess(time.monotonic() - started, 10)

    def test_server_refusal_is_an_error(self):
        with self.assertRaises(ApplyFailed):
            self.servers("import sys; sys.stdin.buffer.read(); sys.exit(1)").apply("web", self.parts(*[b"x"] * 7))

    def test_current_must_describe_exactly_the_services_of_that_server(self):
        service = {"version": "v0.0.2", "commit": COMMIT, "failed": None}
        answer = {"halted": None, "services": {"web": service}}
        self.assertEqual(answer, self.servers(f"print({json.dumps(json.dumps(answer))})").current("web"))
        for bad in ({}, {"services": {"web": service}}, {"halted": None, "services": {}},
                    {"halted": None, "services": {"web": {**service, "version": "latest"}}},
                    {"halted": None, "services": {"web": {**service, "commit": "main"}}},
                    {"halted": None, "services": {"web": service, "api-gateway": service}}):
            with self.subTest(bad), self.assertRaises(Refused):
                self.servers(f"print({json.dumps(json.dumps(bad))})").current("web")


if __name__ == "__main__":
    unittest.main()
