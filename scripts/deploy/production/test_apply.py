from datetime import datetime, timedelta, timezone
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
from threading import Thread
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import apply
from apply import Halted, Server, serve

sys.path.append(str(Path(__file__).resolve().parents[2] / "release"))
import production_poll  # noqa: E402


class AutomaticEntryPointTest(unittest.TestCase):
    def test_main_refuses_before_config_request_or_recovery(self):
        # The marker contents cannot be treated as approval; this CLI has no
        # accepted policy verifier and does not read any marker.
        for marker in (None, "", "approved", '{"approved": true}',
                       '{"approved": true, "commit":"stale"}'):
            for pending in (False, True):
                with self.subTest(marker=marker, pending=pending), \
                     TemporaryDirectory() as directory:
                    root = Path(directory)
                    journal = root / "pending.json"
                    if pending:
                        journal.write_text('{"rolling_back":true}')
                    if marker is not None:
                        (root / "approval.json").write_text(marker)
                    before = {p.name: p.read_bytes() for p in root.iterdir()}
                    with patch.object(apply, "STATE", root), \
                         patch.object(apply, "configured_server") as configured, \
                         patch.object(apply, "serve") as serve, \
                         patch.object(apply, "locked") as locked, \
                         patch("sys.stdin") as request, \
                         patch("sys.stderr", new_callable=io.StringIO) as errors:
                        self.assertEqual(apply.main(), 1)
                        self.assertIn("is switched off", errors.getvalue())
                        configured.assert_not_called()
                        locked.assert_not_called()
                        serve.assert_not_called()
                        self.assertEqual(request.mock_calls, [])
                    self.assertEqual(before, {p.name: p.read_bytes() for p in root.iterdir()})


COMMIT, OLD_COMMIT = "a" * 40, "0" * 40
NOW = datetime.now(timezone.utc)
REPOSITORY = "ghcr.io/isys3462-squad10hn/customer-"


def sha(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def registry_manifest(*blobs):
    config, *layers = [{"mediaType": "x", "size": len(blob), "digest": sha(blob)} for blob in blobs]
    return json.dumps({"schemaVersion": 2, "mediaType": "application/vnd.docker.distribution.manifest.v2+json",
                       "config": config, "layers": layers}).encode()


def image_config(commit=COMMIT, **settings):
    labels = {"org.opencontainers.image.revision": commit, "org.opencontainers.image.source": apply.SOURCE}
    settings["Labels"] = labels | settings.get("Labels", {})
    return json.dumps({"config": settings}).encode()


CONFIG = image_config()
BLOBS = (CONFIG, b"layer one", b"layer two")
IMAGE = registry_manifest(*BLOBS)


def record(component, version, commit=OLD_COMMIT, digest=None):
    return {"component": component, "version": version, "commit": commit, "image": REPOSITORY + component,
            "digest": digest or sha(f"{component} {version}".encode())}


def time_text(hours):
    return (NOW + timedelta(hours=hours)).strftime("%Y-%m-%dT%H:%M:%SZ")


class Docker:
    """The running build is whatever the last overlay named."""

    def __init__(self, *records):
        self.running = {row["component"]: row["digest"] for row in records}
        self.loaded, self.ups, self.removed = [], [], []
        self.unhealthy, self.drifted, self.stopped = set(), set(), set()
        self.stop_before_up = self.stop_after_up = False

    def load(self, archive, _record):
        with tarfile.open(archive) as layout:
            self.loaded.append({item.name: layout.extractfile(item).read() for item in layout})

    def uses(self, component, expected):
        return self.running[component] == expected["digest"] and component not in self.drifted

    def runs(self, component, expected):
        return self.uses(component, expected) and component not in self.stopped

    def container_id(self, component):
        return f"{component}@{self.running[component]}"

    def up(self, component, overlay):
        if self.stop_before_up:
            self.stop_before_up = False
            raise KeyboardInterrupt
        self.ups.append(self.start(component, overlay))
        if self.stop_after_up:
            self.stop_after_up = False
            raise KeyboardInterrupt

    def start(self, component, overlay):
        image = json.loads(overlay.read_text())["services"][component]["image"]
        self.running[component] = image.partition("@")[2]
        return self.running[component]

    def ready(self, component, _seconds):
        return self.running[component] not in self.unhealthy

    def remove_old(self, repository, keep):
        self.removed.append((repository, keep))


class Peers:
    def __init__(self):
        self.down, self.not_joined = set(), set()

    def reachable(self, component):
        return component not in self.down

    def joined(self, _component, container, _seconds):
        return container.partition("@")[2] not in self.not_joined


class Smoke:
    """Stands in for the reviewed script that uses the service through its real route."""

    def __init__(self):
        self.failing, self.calls = set(), []

    def passes(self, phase, row, container):
        self.calls.append((phase, row["version"], container))
        return (phase, row["version"]) not in self.failing


class Provenance:
    """Stands in for GitHub's attestation check: only these builds were attested."""

    def __init__(self, *records):
        self.attested = [(row["digest"], row["commit"], row["version"]) for row in records]
        self.unapproved = set()
        self.kept = {}
        self.settings_valid = True

    def verify(self, row, evidence=None):
        apply.need((row["digest"], row["commit"], row["version"]) in self.attested, "no valid attestation")
        if evidence:
            self.kept[row["digest"]] = tuple(path.read_bytes() for path in evidence)

    def verify_approval(self, row, manifest, approval):
        apply.need(sha(manifest.read_bytes()) == row["digest"] and approval.read_bytes() == b"approval"
                   and row["version"] not in self.unapproved, "nobody approved it")

    def check_settings(self, _row, _folder):
        apply.need(self.settings_valid, "invalid settings")


class ProductionApply(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.private = self.root / "key.pem"
        subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-out", self.private],
                       check=True, capture_output=True)
        subprocess.run(["openssl", "pkey", "-in", self.private, "-pubout", "-out", self.root / "handoff.pub"],
                       check=True, capture_output=True)
        self.records, self.state = self.root / "deployed", self.root / "state"
        self.records.mkdir()
        self.state.mkdir()
        self.old = record("commerce-service", "v0.0.2")
        self.old_review = record("review-service", "v0.0.2")
        for row in (self.old, self.old_review):
            (self.records / f"{row['component']}.json").write_text(json.dumps(row))
        self.new = record("commerce-service", "v0.0.3", COMMIT, sha(IMAGE))
        self.docker, self.peers, self.smoke = Docker(self.old, self.old_review), Peers(), Smoke()
        self.provenance = Provenance(self.old, self.old_review, self.new)

    def server(self):
        return Server(role="backend-a", components=("commerce-service", "review-service"), records=self.records,
                      state=self.state, key=self.root / "handoff.pub", docker=self.docker, peers=self.peers,
                      provenance=self.provenance, smoke=self.smoke)

    def request(self, **changes):
        return {"schema": 2, "target": "roomscanner-production", "role": "backend-a", **self.new, **changes}

    def sign(self, key, value):
        source, signature = self.root / "signed.json", self.root / "signed.sig"
        source.write_text(json.dumps(value))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", key, "-out", signature, source], check=True)
        return source.read_bytes(), signature.read_bytes()

    def upload(self, request=None, image=IMAGE, blobs=BLOBS, tamper=False):
        request = request or self.request()
        body, signature = self.sign(self.private, request)
        if tamper:
            body = body.replace(b"v0.0.3", b"v0.0.4")
        parts = (body, signature, image, b"attestation", b"approval")
        return io.BytesIO(b"apply %d %d %d %d %d\n" % tuple(map(len, parts)) + b"".join(parts) + b"".join(blobs))

    def deploy(self, **changes):
        return serve(self.server(), self.upload(**changes))

    def newer(self, version="v0.0.4", component="commerce-service"):
        """Attest another release of the same image contents and return its request."""
        row = record(component, version, COMMIT, sha(IMAGE))
        self.provenance.attested.append((row["digest"], row["commit"], row["version"]))
        return self.request(**row)

    def current(self):
        return json.loads(serve(self.server(), io.BytesIO(b"current\n")))

    def service(self, component="commerce-service"):
        return self.current()["services"][component]

    def version(self, component="commerce-service"):
        return json.loads((self.records / f"{component}.json").read_text())["version"]

    def assert_refused_untouched(self, upload, reason=""):
        with self.assertRaisesRegex((RuntimeError, ValueError, OSError, subprocess.SubprocessError), reason):
            serve(self.server(), upload)
        self.assertEqual([], self.docker.ups)
        self.assertEqual("v0.0.2", self.version())
        self.assertFalse((self.state / "pending.json").exists())

    # Reporting and the normal path

    def test_current_reports_each_service(self):
        old = {"version": "v0.0.2", "commit": OLD_COMMIT, "failed": None}
        self.assertEqual({"halted": None, "services": {"commerce-service": old, "review-service": old}},
                         self.current())

    def test_signed_release_replaces_only_its_service(self):
        self.deploy()
        self.assertEqual(sha(IMAGE), self.docker.running["commerce-service"])
        self.assertEqual(self.old_review["digest"], self.docker.running["review-service"])
        self.assertEqual(self.new, json.loads((self.records / "commerce-service.json").read_text()))
        self.assertEqual([(REPOSITORY + "commerce-service", {self.old["digest"], sha(IMAGE)})], self.docker.removed)

    # The reviewed cross-service check

    def test_the_real_route_is_checked_before_and_after_the_replacement(self):
        self.deploy()
        old, new = (f"commerce-service@{digest}" for digest in (self.old["digest"], sha(IMAGE)))
        self.assertEqual([("baseline", "v0.0.2", old)] * 2 + [("forward", "v0.0.3", new)], self.smoke.calls)

    def test_route_that_is_already_broken_refuses_the_release(self):
        self.smoke.failing = {("baseline", "v0.0.2")}
        self.assert_refused_untouched(self.upload(), "smoke test")

    def test_ready_release_that_breaks_the_route_is_rolled_back(self):
        self.smoke.failing = {("forward", "v0.0.3")}
        with self.assertRaisesRegex(RuntimeError, "rolled back.*smoke test"):
            self.deploy()
        self.assertEqual(("rollback", "v0.0.2"), self.smoke.calls[-1][:2])
        self.assertEqual({"halted": None, "failed": "v0.0.3", "version": "v0.0.2"},
                         {"halted": self.current()["halted"], "failed": self.service()["failed"],
                          "version": self.service()["version"]})

    def test_rollback_that_does_not_repair_the_route_stops_everything(self):
        self.smoke.failing = {("forward", "v0.0.3"), ("rollback", "v0.0.2")}
        with self.assertRaises(Halted):
            self.deploy()
        self.assertIn("smoke test", self.current()["halted"])

    def test_container_that_changes_during_the_smoke_test_is_rolled_back(self):
        original = self.smoke.passes
        def restarts(phase, row, container):
            if phase == "forward":
                self.docker.stopped.add("commerce-service")
            else:
                self.docker.stopped.clear()
            return original(phase, row, container)
        self.smoke.passes = restarts
        start = self.docker.start
        def starts(component, overlay):
            self.docker.stopped.discard(component)
            return start(component, overlay)
        with patch.object(self.docker, "start", starts), self.assertRaisesRegex(RuntimeError, "rolled back"):
            self.deploy()

    def test_docker_receives_exactly_the_attested_image(self):
        self.deploy()
        layout, = self.docker.loaded
        entry, = json.loads(layout.pop("index.json"))["manifests"]
        self.assertEqual((sha(IMAGE), len(IMAGE)), (entry["digest"], entry["size"]))
        self.assertEqual({"imageLayoutVersion": "1.0.0"}, json.loads(layout.pop("oci-layout")))
        self.assertEqual({"blobs/sha256/" + sha(blob)[7:]: blob for blob in (IMAGE, *BLOBS)}, layout)

    def test_layer_used_twice_is_sent_once(self):
        image = registry_manifest(CONFIG, b"layer", b"layer")
        self.provenance.attested.append((sha(image), COMMIT, "v0.0.3"))
        self.deploy(request=self.request(digest=sha(image)), image=image, blobs=(CONFIG, b"layer"))
        self.assertEqual("v0.0.3", self.version())

    def test_evidence_is_kept_for_a_later_rollback(self):
        self.deploy()
        self.assertEqual((IMAGE, b"attestation"), self.provenance.kept[sha(IMAGE)])

    def test_uploads_are_deleted_after_use(self):
        self.deploy()
        self.assertEqual(["commerce-service.image.json"], [path.name for path in self.state.iterdir()])

    # The attested digest

    def test_image_without_a_valid_attestation_is_refused_before_it_loads(self):
        self.provenance.attested.remove((sha(IMAGE), COMMIT, "v0.0.3"))
        self.assert_refused_untouched(self.upload(), "no valid attestation")
        self.assertEqual([], self.docker.loaded)

    def test_attestation_of_another_commit_or_version_is_refused(self):
        for change in ({"commit": "c" * 40}, {"version": "v0.0.9"}):
            with self.subTest(change):
                self.assert_refused_untouched(self.upload(self.request(**change)), "no valid attestation")

    def test_manifest_that_is_not_the_attested_digest_is_refused(self):
        self.assert_refused_untouched(self.upload(image=registry_manifest(CONFIG, b"evil")), "digest")

    def test_changed_layer_is_refused_before_the_image_loads(self):
        self.assert_refused_untouched(self.upload(blobs=(CONFIG, b"layer one", b"layer EVIL")), "layer")
        self.assertEqual([], self.docker.loaded)

    def test_image_with_test_data_or_another_source_never_reaches_docker(self):
        fixture = ["java", "-cp", "fixtures:classes:libs/*",
                   "io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication"]
        for config, reason in ((image_config(Labels={"io.roomscanner.fixture": "true"}), "test data"),
                               (image_config(Entrypoint=fixture), "test data"),
                               (image_config(Cmd=fixture), "test data"),
                               (image_config(commit=OLD_COMMIT), "another commit"),
                               (image_config(Labels={"org.opencontainers.image.source": "https://other"}),
                                "another commit"),
                               (b'{"config": null}', "another commit")):
            with self.subTest(config=config):
                blobs = (config, b"layer one", b"layer two")
                image = registry_manifest(*blobs)
                self.provenance.attested.append((sha(image), COMMIT, "v0.0.3"))
                self.assert_refused_untouched(
                    self.upload(self.request(digest=sha(image)), image=image, blobs=blobs), reason)
                self.assertEqual([], self.docker.loaded)
                self.assertFalse((self.state / "pending.json").exists())

    def test_oversized_image_config_is_refused(self):
        whole = json.loads(IMAGE)
        image = json.dumps({**whole, "config": {**whole["config"], "size": apply.MAX_TEXT + 1}}).encode()
        self.provenance.attested.append((sha(image), COMMIT, "v0.0.3"))
        self.assert_refused_untouched(self.upload(self.request(digest=sha(image)), image=image), "unusable parts")

    def test_manifest_with_unusable_contents_is_refused(self):
        whole = json.loads(IMAGE)
        for change in ({"layers": []}, {"config": {**whole["config"], "digest": "../../etc/passwd"}},
                       {"config": {**whole["config"], "size": -1}},
                       {"config": {**whole["config"], "size": apply.MAX_IMAGE}}):
            with self.subTest(change):
                image = json.dumps({**whole, **change}).encode()
                self.provenance.attested.append((sha(image), COMMIT, "v0.0.3"))
                self.assert_refused_untouched(self.upload(self.request(digest=sha(image)), image=image))

    # The approval in GitHub

    def test_release_that_nobody_approved_is_refused_before_it_loads(self):
        self.provenance.unapproved.add("v0.0.3")
        self.assert_refused_untouched(self.upload(), "nobody approved")
        self.assertEqual([], self.docker.loaded)

    def test_server_reads_what_the_controller_sends(self):
        body, signature = self.sign(self.private, self.request())
        evidence, received = "evidence/" + self.new["digest"][7:], self.root / "received"
        with ZipFile(self.root / "candidate.zip", "w") as archive:
            for name, data in ((f"{evidence}.manifest", IMAGE), (f"{evidence}.jsonl", b"attestation"),
                               (f"{evidence}.approval.json", b"approval"),
                               *((f"image/{sha(blob)[7:]}", blob) for blob in BLOBS)):
                archive.writestr(name, data)
        save = "import sys; open(sys.argv[1], 'wb').write(sys.stdin.buffer.read())"
        with ZipFile(self.root / "candidate.zip") as archive:
            production_poll.SshServers(lambda _: [sys.executable, "-c", save, str(received)]).apply("backend-a", [
                *(production_poll.Part(len(data), lambda data=data: io.BytesIO(data))
                  for data in (body, signature)),
                *production_poll.image_parts(archive, self.new["digest"])])
        with received.open("rb") as stream:
            self.assertEqual("applied", serve(self.server(), stream))
        self.assertEqual("v0.0.3", self.service()["version"])

    def test_stop_file_of_an_operator_refuses_even_an_approved_release(self):
        (self.state / "halted").write_text("incident\n")
        self.assert_refused_untouched(self.upload(), "incident")
        self.assertEqual("incident", self.current()["halted"])
        self.assertEqual([], self.docker.loaded)

    def stop_after(self, target, method):
        """An operator writes the stop file while the server is inside this step."""
        original = getattr(target, method)

        def step(*args):
            result = original(*args)
            (self.state / "halted").write_text("incident\n")
            return result
        return patch.object(target, method, step)

    def test_stop_during_the_upload_prevents_the_replacement(self):
        with self.stop_after(self.provenance, "verify_approval"):
            self.assert_refused_untouched(self.upload(), "incident")
        self.assertEqual([], self.docker.loaded)
        self.assertIsNone(self.service()["failed"], "the release may be tried again after the stop")

    def test_stop_while_the_image_loads_prevents_the_replacement(self):
        with self.stop_after(self.docker, "load"):
            self.assert_refused_untouched(self.upload(), "incident")
        self.assertIsNone(self.service()["failed"])

    def test_stop_during_a_replacement_lets_it_finish_and_refuses_the_next_one(self):
        with self.stop_after(self.docker, "up"):
            self.assertEqual("applied", self.deploy())
        self.assertEqual("v0.0.3", self.version())
        with self.assertRaisesRegex(Halted, "incident"):
            self.deploy(request=self.newer())
        self.assertEqual("v0.0.3", self.version())

    # The signed request

    def test_changed_request_is_refused_before_the_image_loads(self):
        self.newer("v0.0.4")  # Attested, so only the signature can catch the change.
        self.assert_refused_untouched(self.upload(tamper=True))
        self.assertEqual([], self.docker.loaded)

    def test_requests_for_another_target_are_refused(self):
        for change in ({"role": "backend-b"}, {"target": "roomscanner-main-testing"}, {"schema": 1},
                       {"component": "web"}, {"version": "../v1"}, {"commit": "main"}, {"digest": "latest"},
                       {"image": "ghcr.io/other/customer-commerce-service"}, {"extra": "x"}):
            with self.subTest(change):
                self.assert_refused_untouched(self.upload(self.request(**change)))

    def test_replayed_or_older_release_is_refused(self):
        for version in ("v0.0.2", "v0.0.1"):
            with self.subTest(version):
                self.assert_refused_untouched(self.upload(self.newer(version)), "not newer")

    def test_unexpected_sizes_are_refused_before_anything_is_read(self):
        for sizes in (b"", b" 1 1 1 1 1 1", b" 0 1 1 1 1 1 1", b" -1 1 1 1 1 1 1", b" 65537 1 1 1 1 1 1",
                      b" 1 65537 1 1 1 1 1", b" 1 1 1 1 1 1 " + b"9" * 100):
            with self.subTest(sizes):
                stream = io.BytesIO(b"apply" + sizes + b"\nrest")
                self.assert_refused_untouched(stream)
                self.assertLessEqual(stream.tell(), apply.MAX_REQUEST_LINE)

    def test_unknown_request_is_refused(self):
        with self.assertRaises(ValueError):
            serve(self.server(), io.BytesIO(b"shell\n"))

    # The starting point must be healthy and verified

    def test_release_is_refused_when_the_running_build_is_not_proven(self):
        cases = {
            "unhealthy": lambda: self.docker.unhealthy.add(self.old["digest"]),
            "another image is running": lambda: self.docker.drifted.add("commerce-service"),
            "not registered with the other services": lambda: self.peers.not_joined.add(self.old["digest"]),
            "no attestation": lambda: self.provenance.attested.remove((self.old["digest"], OLD_COMMIT, "v0.0.2")),
        }
        for name, damage in cases.items():
            with self.subTest(name):
                self.setUp()
                damage()
                self.assert_refused_untouched(self.upload(), "current build")
                self.assertEqual([], self.docker.loaded)
                self.assertIsNone(self.service()["failed"])

    def test_running_build_is_checked_again_after_the_upload(self):
        original = self.docker.load
        def break_during_load(archive, row):
            original(archive, row)
            self.docker.unhealthy.add(self.old["digest"])
        self.docker.load = break_during_load
        self.assert_refused_untouched(self.upload(), "current build")

    def test_release_is_refused_when_a_dependency_is_down(self):
        self.peers.down.add("commerce-service")
        self.assert_refused_untouched(self.upload(), "depends on")

    def test_release_is_refused_when_the_server_settings_are_invalid(self):
        self.provenance.settings_valid = False
        self.assert_refused_untouched(self.upload(), "invalid settings")

    def test_damaged_record_is_refused(self):
        for change in ({"digest": "latest"}, {"image": "ghcr.io/other/x"}, {"component": "web"}):
            with self.subTest(change):
                self.setUp()
                path = self.records / "commerce-service.json"
                path.write_text(json.dumps({**self.old, **change}))
                self.assert_refused_untouched(self.upload(), "record")

    # A failed release goes back to the previous build

    def test_failed_release_rolls_back_and_is_remembered(self):
        for name, find_failures in (("unhealthy", lambda: self.docker.unhealthy),
                                    ("not registered", lambda: self.peers.not_joined)):
            with self.subTest(name):
                self.setUp()
                find_failures().add(sha(IMAGE))
                with self.assertRaisesRegex(RuntimeError, "rolled back"):
                    self.deploy()
                self.assertEqual(self.old["digest"], self.docker.running["commerce-service"])
                self.assertEqual({"version": "v0.0.2", "commit": OLD_COMMIT, "failed": "v0.0.3"}, self.service())
                self.assertIsNone(self.current()["halted"])
                ups = len(self.docker.ups)
                with self.assertRaisesRegex(RuntimeError, "already failed"):
                    self.deploy()
                self.assertEqual(ups, len(self.docker.ups))

    def test_next_release_clears_the_failure(self):
        self.docker.unhealthy = {sha(IMAGE)}
        with self.assertRaises(RuntimeError):
            self.deploy()
        self.docker.unhealthy = set()
        self.deploy(request=self.newer())
        self.assertEqual({"version": "v0.0.4", "commit": COMMIT, "failed": None}, self.service())

    def test_rehearsal_rolls_back_a_healthy_release_once(self):
        rehearsal = self.state / "rehearse-rollback"
        rehearsal.touch()
        with self.assertRaisesRegex(RuntimeError, "rolled back: rehearsal"):
            self.deploy()
        self.assertEqual([sha(IMAGE), self.old["digest"]], self.docker.ups)
        self.assertEqual("v0.0.3", self.service()["failed"])
        self.assertFalse(rehearsal.exists())
        (self.state / "commerce-service.failed").unlink()
        self.deploy()
        self.assertEqual("v0.0.3", self.version())

    # A failed rollback stops everything

    def fail_rollback(self):
        """Deploy a bad release after which the old version is unhealthy too, as a migration can cause."""
        self.docker.unhealthy = {sha(IMAGE)}
        original = self.docker.start
        def break_old_image(component, overlay):
            self.docker.unhealthy.add(self.old["digest"])
            return original(component, overlay)
        with patch.object(self.docker, "start", break_old_image), self.assertRaises(Halted):
            self.deploy()

    def test_failed_rollback_stops_every_release_on_the_server(self):
        self.fail_rollback()
        self.assertIn("commerce-service", self.current()["halted"])
        ups = len(self.docker.ups)
        for request in (self.newer(), self.newer("v0.0.3", "review-service")):
            with self.assertRaises(Halted):
                self.deploy(request=request)
        self.assertEqual(ups, len(self.docker.ups))
        self.assertEqual("v0.0.2", self.version("review-service"))

    def test_rollback_must_restore_the_exact_previous_build(self):
        self.docker.unhealthy = {sha(IMAGE)}
        original = self.docker.start
        def drift(component, overlay):
            self.docker.drifted.add(component)
            return original(component, overlay)
        with patch.object(self.docker, "start", drift), self.assertRaises(Halted):
            self.deploy()

    def test_rollback_that_cannot_start_stops_every_release(self):
        self.docker.unhealthy = {sha(IMAGE)}
        original = self.docker.start
        def refuse_old_image(component, overlay):
            if self.old["digest"] in overlay.read_text():
                raise OSError("Docker is not running")
            return original(component, overlay)
        with patch.object(self.docker, "start", refuse_old_image), self.assertRaises(Halted):
            self.deploy()
        self.assertIsNotNone(self.current()["halted"])

    def test_a_restart_does_not_clear_the_stop(self):
        self.fail_rollback()
        self.docker.unhealthy = {sha(IMAGE)}
        ups = len(self.docker.ups)
        self.assertIsNotNone(self.current()["halted"])
        self.assertIsNotNone(self.current()["halted"])
        self.assertEqual(ups, len(self.docker.ups))

    def test_clearing_the_stop_verifies_the_rollback_again(self):
        self.fail_rollback()
        (self.state / "halted").unlink()
        self.assertIsNotNone(self.current()["halted"], "the old version is still unhealthy")
        self.docker.unhealthy = {sha(IMAGE)}
        (self.state / "halted").unlink()
        self.assertEqual((None, "v0.0.3"), (self.current()["halted"], self.service()["failed"]))
        self.docker.unhealthy = set()
        self.deploy(request=self.newer())
        self.assertEqual("v0.0.4", self.version())

    def test_stop_that_cannot_be_written_still_blocks(self):
        original = apply.write_text
        def full_disk(path, text):
            if path.name == "halted":
                raise OSError("no space left")
            original(path, text)
        self.docker.unhealthy = {sha(IMAGE)}
        original_start = self.docker.start
        def break_old_image(component, overlay):
            self.docker.unhealthy.add(self.old["digest"])
            return original_start(component, overlay)
        with patch.object(apply, "write_text", full_disk), patch.object(self.docker, "start", break_old_image):
            for request in (self.upload(), io.BytesIO(b"current\n")):
                with self.assertRaises(OSError):
                    serve(self.server(), request)

    def test_failed_rollback_is_not_forgotten_when_the_stop_could_not_be_written(self):
        original = apply.write_text
        def full_disk(path, text):
            if path.name == "halted":
                raise OSError("no space left")
            original(path, text)
        self.docker.unhealthy = {sha(IMAGE)}
        with patch.object(apply, "write_text", full_disk), self.assertRaises(OSError), \
                patch.object(self.docker, "start", self.break_old_image(self.docker.start)):
            self.deploy()
        self.docker.unhealthy = {sha(IMAGE)}
        self.assertIsNotNone(self.current()["halted"], "a later success must not hide the failed rollback")

    def break_old_image(self, start):
        def broken(component, overlay):
            self.docker.unhealthy.add(self.old["digest"])
            return start(component, overlay)
        return broken

    def test_manual_deployment_after_a_failed_rollback_is_kept(self):
        self.fail_rollback()
        by_hand = record("commerce-service", "v0.0.5")
        (self.records / "commerce-service.json").write_text(json.dumps(by_hand))
        self.docker.running["commerce-service"] = by_hand["digest"]
        (self.state / "halted").unlink()
        self.assertEqual("v0.0.5", self.service()["version"])
        self.assertEqual(by_hand["digest"], self.docker.running["commerce-service"])
        self.assertFalse((self.state / "pending.json").exists())

    # Interruptions

    def interrupt(self):
        with self.assertRaises(KeyboardInterrupt):
            self.deploy()

    def test_restart_after_the_switch_keeps_a_healthy_release(self):
        self.docker.stop_after_up = True
        self.interrupt()
        self.assertEqual({"version": "v0.0.3", "commit": COMMIT, "failed": None}, self.service())

    def test_restart_after_the_switch_rolls_back_an_unhealthy_release(self):
        self.docker.stop_after_up = True
        self.docker.unhealthy = {sha(IMAGE)}
        self.interrupt()
        self.assertEqual({"version": "v0.0.2", "commit": OLD_COMMIT, "failed": "v0.0.3"}, self.service())
        self.assertEqual(self.old["digest"], self.docker.running["commerce-service"])

    def test_restart_before_the_switch_allows_a_retry(self):
        self.docker.stop_before_up = True
        self.interrupt()
        self.assertEqual({"version": "v0.0.2", "commit": OLD_COMMIT, "failed": None}, self.service())
        self.deploy()
        self.assertEqual("v0.0.3", self.version())

    def test_release_whose_container_died_with_the_restart_is_not_repeated(self):
        self.docker.stop_after_up = True
        self.docker.unhealthy = {sha(IMAGE)}
        self.interrupt()
        self.docker.stopped.add("commerce-service")
        original = self.docker.start
        def starts(component, overlay):
            self.docker.stopped.discard(component)
            return original(component, overlay)
        with patch.object(self.docker, "start", starts):
            self.assertEqual("v0.0.3", self.service()["failed"])

    def test_restart_during_a_rollback_stops_every_release(self):
        self.docker.unhealthy = {sha(IMAGE)}
        original = self.docker.up
        def stop_at_rollback(component, overlay):
            if self.old["digest"] in overlay.read_text():
                raise KeyboardInterrupt
            original(component, overlay)
        with patch.object(self.docker, "up", stop_at_rollback):
            self.interrupt()
        self.docker.unhealthy = set()
        self.assertIsNotNone(self.current()["halted"])
        (self.state / "halted").unlink()
        self.assertEqual((None, "v0.0.3"), (self.current()["halted"], self.service()["failed"]))
        self.assertEqual(self.old["digest"], self.docker.running["commerce-service"])

    def test_recorded_release_is_never_rolled_back(self):
        original_unlink = Path.unlink
        def fail_on_journal(path, **options):
            if path.name == "pending.json":
                raise OSError("disk error")
            original_unlink(path, **options)
        with patch.object(Path, "unlink", fail_on_journal), self.assertRaises(OSError):
            self.deploy()
        self.docker.unhealthy = {sha(IMAGE)}
        self.assertEqual({"version": "v0.0.3", "commit": COMMIT, "failed": None}, self.service())
        self.assertEqual(sha(IMAGE), self.docker.running["commerce-service"])

    def test_files_left_by_a_restart_are_removed(self):
        left_over = self.state / "incoming-old"
        left_over.mkdir()
        (left_over / "image.tar").write_text("x")
        self.current()
        self.assertFalse(left_over.exists())

    def test_connection_lost_during_upload_changes_nothing(self):
        whole = self.upload().getvalue()
        for length in (100, len(whole) - 1):
            with self.subTest(length):
                self.assert_refused_untouched(io.BytesIO(whole[:length]))

    def test_stalled_upload_is_abandoned(self):
        for sent in (b"", b"apply 100 100 100 100 100\n", self.upload().getvalue()[:-1]):
            with self.subTest(sent[:20]), patch.multiple(apply, REQUEST_SECONDS=1, UPLOAD_SECONDS=1):
                read_end, write_end = os.pipe()
                with os.fdopen(read_end, "rb") as stream, os.fdopen(write_end, "wb", buffering=0) as sender:
                    sender.write(sent)
                    with self.assertRaisesRegex(apply.TooSlow, "took too long"):
                        serve(self.server(), stream)
        self.assertEqual(([], []), (self.docker.ups, list(self.state.iterdir())))

    def test_full_disk_is_refused_before_anything_changes(self):
        with patch.object(apply.shutil, "disk_usage") as usage:
            usage.return_value.free = apply.SPARE_BYTES
            self.assert_refused_untouched(self.upload(), "disk space")
        self.assertEqual([], self.docker.loaded)

    def test_failed_clean_up_does_not_undo_a_deployment(self):
        self.docker.remove_old = lambda *_: (_ for _ in ()).throw(OSError("busy"))
        self.deploy()
        self.assertEqual("v0.0.3", self.version())


class SmokeScript(unittest.TestCase):
    ANSWER = """#!/bin/sh
printf '{"phase":"%s","component":"%s","container":"%s","digest":"%s",' "$1" "$2" "$3" "$4"
printf '"scope":"%s","status":"passed"}' "$7"
"""

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        (self.root / "production-probes").mkdir(mode=0o700)
        self.script = self.root / "production-probes/release-smoke"
        self.install(self.ANSWER)

    def install(self, text, approve=True):
        self.script.unlink(missing_ok=True)
        self.script.write_text(text)
        self.script.chmod(0o500)
        if approve:
            self.approved = {"sha256": hashlib.sha256(text.encode()).hexdigest(), "scope": "scope-1"}

    def passes(self):
        return apply.Smoke(self.root, self.approved).passes("forward", record("web", "v0.0.3"), "container")

    def test_script_must_confirm_the_exact_target(self):
        self.assertTrue(self.passes())
        for wrong in (self.ANSWER.replace('"$4"', '"other"'), self.ANSWER.replace("passed", "failed"),
                      self.ANSWER + "echo more\n", self.ANSWER + "exit 1\n", "#!/bin/sh\necho ok\n"):
            with self.subTest(wrong):
                self.install(wrong)
                self.assertFalse(self.passes())

    def test_unreviewed_or_replaceable_script_is_not_run(self):
        self.install("#!/bin/sh\ntouch \"$0.ran\"\n", approve=False)
        with self.assertRaisesRegex(RuntimeError, "reviewed"):
            self.passes()
        self.install(self.ANSWER)
        self.script.chmod(0o777)
        with self.assertRaisesRegex(RuntimeError, "reviewed"):
            self.passes()
        self.script.unlink()
        with self.assertRaisesRegex(RuntimeError, "reviewed"):
            self.passes()
        self.assertEqual([], list(self.script.parent.iterdir()))

    def test_script_cannot_read_the_upload(self):
        self.install(self.ANSWER.replace("printf", "[ -z \"$(cat)\" ] || exit 1\nprintf", 1))
        with (self.root / "upload").open("w+") as upload:
            upload.write("image")
            upload.seek(0)
            saved = os.dup(0)
            os.dup2(upload.fileno(), 0)
            try:
                self.assertTrue(self.passes())
                self.assertEqual(b"image", os.read(0, 10))
            finally:
                os.dup2(saved, 0)
                os.close(saved)

    def test_script_finds_its_private_settings_in_the_home_folder(self):
        self.install(self.ANSWER.replace("printf", '[ "$HOME" = "$(cd ~ && pwd)" ] || exit 1\nprintf', 1))
        with patch.dict(os.environ, {"HOME": str(self.root)}):
            self.assertTrue(self.passes())

    def test_script_gets_no_environment_and_a_time_limit(self):
        self.install(self.ANSWER.replace("printf", '[ -z "$SECRET" ] || exit 1\nprintf', 1))
        with patch.dict(os.environ, {"SECRET": "x"}):
            self.assertTrue(self.passes())
        self.install("#!/bin/sh\nsleep 30\n")
        with patch.object(apply, "SMOKE_SECONDS", 1):
            self.assertFalse(self.passes())


class Locks(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)

    def test_second_request_and_manual_deployment_are_refused(self):
        paths = [self.folder / "lock", self.folder / "web.lock"]
        for held in paths:
            with self.subTest(held.name), apply.locked([held]), self.assertRaises(BlockingIOError):
                with apply.locked(paths):
                    self.fail("entered while another deployment held a lock")
        with apply.locked(paths):
            pass


class PrimaryReadinessAddress(unittest.TestCase):
    def setUp(self):
        self.docker = apply.Docker("synthetic-env", {})
        self.vm_link = f"{apply.PROJECT}_vm-link"
        self.edge = f"{apply.PROJECT}_edge"
        self.egress = [
            (f"{apply.PROJECT}_gmail-smtp-production", {"IPAddress": "192.0.2.21"}),
            (f"{apply.PROJECT}_google-oauth-production", {"IPAddress": "192.0.2.23"}),
            (f"{apply.PROJECT}_rs508-prod-mail", {"IPAddress": "192.0.2.24"}),
            ("roomscanner-prod-stripe", {"IPAddress": "192.0.2.25"}),
        ]

    def response(self, networks):
        return {"NetworkSettings": {"Networks": networks}}

    def test_all_non_web_readiness_uses_vm_link_not_egress_network_order(self):
        primary = (self.vm_link, {"IPAddress": "192.0.2.22"})
        orders = ([primary], [*self.egress, primary], [self.egress[-1], primary, *self.egress[:-1]],
                  [primary, *self.egress])
        for component, port in apply.PORTS.items():
            if component == "web":
                continue
            for entries in orders:
                with self.subTest(component=component, entries=entries), \
                        patch.object(self.docker, "container", return_value=self.response(dict(entries))), \
                        patch.object(apply, "fetch", return_value=b'{"status":"UP"}') as fetch:
                    self.assertTrue(self.docker.responds(component))
                    fetch.assert_called_once_with(f"http://192.0.2.22:{port}/actuator/health/readiness")

    def test_web_readiness_uses_edge_not_an_unrelated_first_network(self):
        for entries in ([(self.edge, {"IPAddress": "192.0.2.26"})],
                        [(self.vm_link, {"IPAddress": "192.0.2.22"}), (self.edge, {"IPAddress": "192.0.2.26"})]):
            with self.subTest(entries=entries), \
                    patch.object(self.docker, "container", return_value=self.response(dict(entries))), \
                    patch.object(apply, "fetch", return_value=b"ok\n") as fetch:
                self.assertTrue(self.docker.responds("web"))
                fetch.assert_called_once_with("http://192.0.2.26:8080/healthz")

    def test_missing_or_unusable_primary_never_falls_back_to_another_network(self):
        for component in apply.PORTS:
            primary_name = self.edge if component == "web" else self.vm_link
            for primary in (None, {}, {"IPAddress": ""}, {"IPAddress": None},
                            {"IPAddress": "bad"}, {"IPAddress": "::1"}, {"IPAddress": "0.0.0.0"},
                            {"IPAddress": "127.0.0.1"}, {"IPAddress": "224.0.0.1"}, {"IPAddress": 1234}):
                networks = dict(self.egress)
                if primary is not None:
                    networks[primary_name] = primary
                body = b"ok\n" if component == "web" else b'{"status":"UP"}'
                with self.subTest(component=component, primary=primary), \
                        patch.object(self.docker, "container", return_value=self.response(networks)), \
                        patch.object(apply, "fetch", return_value=body) as fetch:
                    self.assertFalse(self.docker.responds(component))
                    fetch.assert_not_called()

class LoadedImage(unittest.TestCase):
    def test_labels_must_name_the_released_source(self):
        good = {"org.opencontainers.image.revision": COMMIT, "org.opencontainers.image.source": apply.SOURCE}
        docker = apply.Docker("env", {})
        for change, accepted in (({}, True), ({"org.opencontainers.image.revision": OLD_COMMIT}, False),
                                 ({"org.opencontainers.image.source": "https://github.com/other/repo"}, False)):
            with self.subTest(change), patch.object(apply, "run"), \
                    patch.object(docker, "inspect", return_value={"Config": {"Labels": good | change}}):
                if accepted:
                    docker.load("image.tar", record("web", "v0.0.3", COMMIT))
                else:
                    with self.assertRaisesRegex(RuntimeError, "another commit"):
                        docker.load("image.tar", record("web", "v0.0.3", COMMIT))

    def test_image_with_test_data_is_never_released(self):
        labels = {"org.opencontainers.image.revision": COMMIT, "org.opencontainers.image.source": apply.SOURCE}
        testing_entrypoint = ["java", "-cp", "fixtures:classes:libs/*",
                              "io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication"]
        docker = apply.Docker("env", {})
        for config in ({"Labels": labels | {"io.roomscanner.fixture": "true"}},
                       {"Labels": labels, "Entrypoint": testing_entrypoint},
                       {"Labels": labels, "Entrypoint": None, "Cmd": testing_entrypoint}):
            with self.subTest(config), patch.object(apply, "run"), \
                    patch.object(docker, "inspect", return_value={"Config": config}), \
                    self.assertRaisesRegex(RuntimeError, "test data"):
                docker.load("image.tar", record("discovery-service", "v0.0.3", COMMIT))


class ReleaseScripts(unittest.TestCase):
    """The repository's own release scripts make the decision; these stand-ins record how they are called."""

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root, self.source = Path(temp.name) / "root", Path(temp.name) / "source"
        for folder in (self.root / "production-trust", self.root / "production-evidence",
                       self.source / "scripts/release"):
            folder.mkdir(parents=True)
        (self.root / "production-trust/roots.jsonl").write_text("roots")
        self.folder = Path(temp.name) / "incoming"
        self.folder.mkdir(mode=0o700)
        self.row = record("web", "v0.0.3", COMMIT, sha(IMAGE))
        self.scripts = apply.Provenance(self.source, self.root)

    def script(self, name, body):
        (self.source / "scripts/release" / name).write_text("set -eu\n" + body)

    def evidence(self):
        paths = self.folder / "manifest", self.folder / "attestation"
        for path in paths:
            path.write_text(path.name)
        return paths

    def test_new_evidence_is_trusted_only_after_it_is_verified(self):
        name = self.row["digest"][7:]
        self.script("verify-image.sh", f"""
            test "$ROOMSCANNER_DEPLOY_ROOT" != "{self.root}"
            test "$*" = "{self.row['image']} {self.row['digest']} {COMMIT} web/v0.0.3"
            cd "$ROOMSCANNER_DEPLOY_ROOT"
            test "$(cat production-trust/roots.jsonl production-evidence/{name}.manifest)" = rootsmanifest
            test "$(stat -c %a . production-trust production-evidence | sort -u)" = 700
            test "$(stat -c %a production-trust/* production-evidence/* | sort -u)" = 600
            test ! -e "{self.root}/production-evidence/{name}.manifest"
        """)
        self.scripts.verify(self.row, self.evidence())
        kept = self.root / "production-evidence"
        self.assertEqual(["attestation", "manifest"],
                         [(kept / f"{name}{end}").read_text() for end in (".jsonl", ".manifest")])

    def test_refused_evidence_is_not_kept(self):
        self.script("verify-image.sh", "exit 1")
        with self.assertRaises(subprocess.CalledProcessError):
            self.scripts.verify(self.row, self.evidence())
        self.assertEqual([], list((self.root / "production-evidence").iterdir()))

    def test_running_build_is_verified_with_the_kept_evidence(self):
        self.script("verify-image.sh", f'test "$ROOMSCANNER_DEPLOY_ROOT" = "{self.root}"')
        self.scripts.verify(self.row)

    def test_missing_trust_root_never_falls_back_to_an_online_check(self):
        (self.root / "production-trust/roots.jsonl").unlink()
        self.script("verify-image.sh", "exit 0")
        for evidence in (None, self.evidence()):
            with self.subTest(evidence), self.assertRaises((RuntimeError, OSError)):
                self.scripts.verify(self.row, evidence)

    RUN = "https://github.com/ISYS3462-Squad10HN/customer/actions/runs/9/attempts/1"

    def approval(self, name=None, run=RUN, **changes):
        release = {key: self.row[key] for key in ("component", "version", "commit", "digest")}
        predicate = {"schema": 1, "environment": "production", **release, "approver": "octocat",
                     "compatibility": "rolling-compatible", "publishers": ["publisher"],
                     "release_run": {"id": 7, "attempt": 2}, "approval_run": {"id": 9, "attempt": 1},
                     "approved_at": time_text(-1), **changes}
        return {"verificationResult": {"signature": {"certificate": {"runInvocationURI": run}}, "statement": {
            "subject": [{"name": name or self.row["image"], "digest": {"sha256": self.row["digest"][7:]}}],
            "predicate": predicate}}}

    def verify_approval(self, *found):
        with patch.object(apply, "run", return_value=json.dumps(found)) as command:
            self.scripts.verify_approval(self.row, Path("manifest"), Path("approval.json"))
        return list(map(str, command.call_args.args))

    def test_approval_must_be_signed_by_the_approval_workflow_on_main(self):
        command = self.verify_approval(self.approval())
        self.assertEqual(["gh", "attestation", "verify", "manifest"], command[:4])
        options = dict(zip(command[4::2], command[5::2], strict=False))
        self.assertEqual("approval.json", options["--bundle"])
        self.assertEqual(str(self.root / "production-trust/roots.jsonl"), options["--custom-trusted-root"])
        self.assertEqual("ISYS3462-Squad10HN/customer", options["--repo"])
        self.assertEqual("ISYS3462-Squad10HN/customer/.github/workflows/production-approval.yml",
                         options["--signer-workflow"])
        self.assertEqual("refs/heads/main", options["--source-ref"])
        self.assertEqual(apply.APPROVAL_TYPE, options["--predicate-type"])
        self.assertIn("--deny-self-hosted-runners", command)

    def test_approval_of_another_release_is_refused(self):
        for change in ({"component": "api-gateway"}, {"version": "v0.0.4"}, {"commit": OLD_COMMIT},
                       {"digest": sha(b"other")}, {"environment": "staging"}, {"schema": 2},
                       {"name": REPOSITORY + "api-gateway"}, {"compatibility": "coordinated"}):
            with self.subTest(change), self.assertRaisesRegex(RuntimeError, "approved"):
                self.verify_approval(self.approval(**change))
        with self.assertRaisesRegex(RuntimeError, "approved"):
            self.verify_approval()

    def test_approval_must_come_from_the_first_attempt_of_the_run_that_signed_it(self):
        for change in ({"run": self.RUN[:-1] + "2", "approval_run": {"id": 9, "attempt": 2}},
                       {"approval_run": {"id": 9, "attempt": 2}},
                       {"approval_run": {"id": 8, "attempt": 1}}, {"approval_run": None}, {"release_run": {"id": 7}}):
            with self.subTest(change), self.assertRaisesRegex(RuntimeError, "approved"):
                self.verify_approval(self.approval(**change))

    def test_more_than_one_approval_is_refused(self):
        with self.assertRaisesRegex(RuntimeError, "approved"):
            self.verify_approval(self.approval(), self.approval())

    def test_publisher_cannot_be_the_approver(self):
        for change in ({"approver": "publisher"}, {"approver": ""}, {"publishers": []}):
            with self.subTest(change), self.assertRaisesRegex(RuntimeError, "approved"):
                self.verify_approval(self.approval(**change))

    def test_old_or_undated_approval_is_refused(self):
        for date in (time_text(-25), time_text(1), "yesterday", None):
            with self.subTest(date), self.assertRaisesRegex(RuntimeError, "approv"):
                self.verify_approval(self.approval(approved_at=date))

    def test_approval_needs_the_local_trust_root(self):
        (self.root / "production-trust/roots.jsonl").unlink()
        with self.assertRaisesRegex(RuntimeError, "trust root"):
            self.verify_approval(self.approval())

    def test_settings_use_the_existing_release_check(self):
        self.script("deploy.sh", f"""
            test "$1 $3 $4" = "--check-prerequisites {COMMIT} web/v0.0.3"
            grep -q '"component": "web"' "$2"
            test "$ROOMSCANNER_DEPLOY_ROOT $ROOMSCANNER_SOURCE_ROOT" = "{self.root} {self.source}"
        """)
        self.scripts.check_settings(self.row, self.folder)


class Connections(unittest.TestCase):
    """Asks a local HTTP server that answers like the registry, the gateway or a service."""

    CONTAINER = "0123456789abcdef"

    def setUp(self):
        test = self
        self.status, self.answer, self.login = 200, b"", None

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                test.login = self.headers["Authorization"]
                self.send_response(test.status)
                self.end_headers()
                self.wfile.write(test.answer)

            def log_message(self, *_):
                pass

        self.http = HTTPServer(("127.0.0.1", 0), Handler)
        Thread(target=self.http.serve_forever, daemon=True).start()
        self.addCleanup(self.http.server_close)
        self.addCleanup(self.http.shutdown)
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        env_file = Path(temp.name) / ".env.vm"
        env_file.write_text("OTHER=x\nREGISTRY_PASSWORD=abc123\n")
        self.port = self.http.server_port
        address = f"http://127.0.0.1:{self.port}"
        self.peers = apply.Peers(address, env_file, {"web": [f"127.0.0.1:{self.port}"]},
                                 SimpleNamespace(address=lambda _: address))

    def register(self, *instances):
        self.answer = json.dumps({"applications": {"application": [{"instance": [
            {"instanceId": name, "status": status} for name, status in instances]}]}}).encode()

    def joined(self, component):
        with patch.object(apply, "RETRY_DELAY", 0):
            return self.peers.joined(component, self.CONTAINER, 0)

    def test_service_must_be_registered_from_its_new_container(self):
        for name, status, expected in (("event-service:0123456789ab:8084", "UP", True),
                                       ("event-service:0123456789ab:8084", "DOWN", False),
                                       ("event-service:ffffffffffff:8084", "UP", False),
                                       ("review-service:0123456789ab:8085", "UP", False)):
            with self.subTest(name=name, status=status):
                self.register((name, status))
                self.assertEqual(expected, self.joined("event-service"))
        self.assertEqual("Basic cmVnaXN0cnk6YWJjMTIz", self.login)

    def test_registry_must_be_used_by_the_gateway_again(self):
        self.register()
        self.assertFalse(self.joined("service-registry"))
        self.register(("api-gateway:ffffffffffff:8080", "UP"))
        self.assertTrue(self.joined("service-registry"))

    def test_web_must_reach_the_gateway(self):
        for self.status, expected in ((200, True), (404, True), (502, False), (504, False)):
            with self.subTest(self.status):
                self.assertEqual(expected, self.joined("web"))

    def test_unusable_registry_answer_is_not_a_connection(self):
        for self.status, self.answer in ((401, b""), (200, b"not json"), (200, b"{}")):
            with self.subTest(self.answer):
                self.assertFalse(self.joined("event-service"))

    def test_time_limit_is_not_mistaken_for_a_failed_connection(self):
        def never_answers():
            time.sleep(5)
        with patch.object(self.peers, "registered", never_answers), self.assertRaises(apply.TooSlow):
            with apply.time_limit(1):
                self.joined("event-service")

    def test_dependency_must_accept_a_connection(self):
        self.assertTrue(self.peers.reachable("web"))
        self.peers.dependencies["web"].append("127.0.0.1:1")
        self.assertFalse(self.peers.reachable("web"))


if __name__ == "__main__":
    unittest.main()
