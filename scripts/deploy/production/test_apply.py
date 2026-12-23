import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import apply
from apply import Server, serve

COMMIT = "a" * 40
IMAGE = b"image archive"


class Docker:
    """Records Compose activity; the running image is whatever the last overlay named."""

    def __init__(self, running):
        self.running = dict(running)
        self.loaded, self.ups, self.removed = [], [], []
        self.unhealthy = set()
        self.label = COMMIT
        self.stop_before_up = self.stop_after_up = False

    def load(self, archive):
        self.loaded.append(archive.read_bytes())

    def tag_release(self, component, commit, version):
        apply.need(self.label == commit, "image was built from another commit")
        return f"roomscanner-production/{component}:{version}"

    def image(self, component):
        return self.running[component]

    def up(self, component, overlay):
        if self.stop_before_up:
            self.stop_before_up = False
            raise KeyboardInterrupt
        image = json.loads(overlay.read_text())["services"][component]["image"]
        self.ups.append(image)
        self.running[component] = image
        if self.stop_after_up:
            self.stop_after_up = False
            raise KeyboardInterrupt

    def ready(self, component, _seconds):
        return self.running[component] not in self.unhealthy

    def remove_old(self, component, keep):
        self.removed.append((component, keep))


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
        self.records = self.root / "deployed"
        self.records.mkdir()
        for component in ("commerce-service", "review-service"):
            self.record(component, "v0.0.2")
        self.docker = Docker({"commerce-service": "old-commerce", "review-service": "old-review"})
        (self.root / "state").mkdir()

    def record(self, component, version):
        (self.records / f"{component}.json").write_text(json.dumps({"component": component, "version": version}))

    def server(self):
        return Server(role="backend-a", components=("commerce-service", "review-service"),
                      records=self.records, state=self.root / "state", key=self.root / "handoff.pub",
                      docker=self.docker)

    def manifest(self, **changes):
        return {"schema": 1, "target": "roomscanner-production", "role": "backend-a",
                "component": "commerce-service", "version": "v0.0.3", "commit": COMMIT,
                "image": "ghcr.io/isys3462-squad10hn/customer-commerce-service",
                "digest": "sha256:" + "d" * 64, "archive": hashlib.sha256(IMAGE).hexdigest(), **changes}

    def upload(self, manifest=None, image=IMAGE, tamper=False):
        source, signature = self.root / "m.json", self.root / "m.sig"
        source.write_text(json.dumps(manifest or self.manifest()))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", self.private, "-out", signature, source], check=True)
        body = source.read_bytes().replace(b"v0.0.3", b"v0.0.4") if tamper else source.read_bytes()
        parts = (body, signature.read_bytes(), image)
        return io.BytesIO(b"apply %d %d %d\n" % tuple(map(len, parts)) + b"".join(parts))

    def current(self):
        return json.loads(serve(self.server(), io.BytesIO(b"current\n")))

    def version(self, component="commerce-service"):
        return json.loads((self.records / f"{component}.json").read_text())["version"]

    def assert_refused_untouched(self, upload):
        with self.assertRaises((RuntimeError, ValueError, subprocess.SubprocessError)):
            serve(self.server(), upload)
        self.assertEqual([], self.docker.ups)
        self.assertEqual("v0.0.2", self.version())

    def test_current_reports_each_service(self):
        self.assertEqual({"commerce-service": {"version": "v0.0.2", "failed": None},
                          "review-service": {"version": "v0.0.2", "failed": None}}, self.current())

    def test_signed_release_replaces_only_its_service(self):
        serve(self.server(), self.upload())
        self.assertEqual([IMAGE], self.docker.loaded)
        self.assertEqual("roomscanner-production/commerce-service:v0.0.3", self.docker.running["commerce-service"])
        self.assertEqual("old-review", self.docker.running["review-service"])
        self.assertEqual({k: v for k, v in self.manifest().items()
                          if k in ("component", "version", "commit", "image", "digest")},
                         json.loads((self.records / "commerce-service.json").read_text()))
        self.assertEqual([("commerce-service", {"old-commerce", "roomscanner-production/commerce-service:v0.0.3"})],
                         self.docker.removed)

    def test_uploads_are_deleted_after_use(self):
        serve(self.server(), self.upload())
        self.assertEqual([], [p for p in (self.root / "state").rglob("*") if p.name == "image.tar.gz"])

    def test_changed_manifest_is_refused_before_the_image_loads(self):
        self.assert_refused_untouched(self.upload(tamper=True))
        self.assertEqual([], self.docker.loaded)

    def test_changed_image_is_refused_before_it_loads(self):
        self.assert_refused_untouched(self.upload(image=b"something else"))
        self.assertEqual([], self.docker.loaded)

    def test_requests_for_another_target_are_refused(self):
        for change in ({"role": "backend-b"}, {"target": "roomscanner-main-testing"}, {"schema": 2},
                       {"component": "web"}, {"version": "../v1"}, {"commit": "main"}):
            with self.subTest(change):
                self.assert_refused_untouched(self.upload(self.manifest(**change)))

    def test_replayed_or_older_release_is_refused(self):
        for version in ("v0.0.2", "v0.0.1"):
            with self.subTest(version):
                self.assert_refused_untouched(self.upload(self.manifest(version=version)))

    def test_unexpected_sizes_are_refused_before_anything_is_read(self):
        for sizes in (b"", b" 1 1", b" 0 1 1", b" -1 1 1", b" 65537 1 1", b" 1 65537 1", b" 1 1 1800000001",
                      b" 1 1 " + b"9" * 100):
            with self.subTest(sizes):
                stream = io.BytesIO(b"apply" + sizes + b"\nrest")
                self.assert_refused_untouched(stream)
                self.assertLessEqual(stream.tell(), apply.MAX_REQUEST_LINE)

    def test_image_from_another_commit_is_refused(self):
        self.docker.label = "c" * 40
        self.assert_refused_untouched(self.upload())

    def test_release_can_repair_a_service_that_is_already_down(self):
        self.docker.unhealthy = {"old-commerce"}
        serve(self.server(), self.upload())
        self.assertEqual({"version": "v0.0.3", "failed": None}, self.current()["commerce-service"])

    def test_release_that_does_not_repair_a_service_can_be_retried(self):
        self.docker.unhealthy = {"old-commerce", "roomscanner-production/commerce-service:v0.0.3"}
        with self.assertRaisesRegex(RuntimeError, "already down"):
            serve(self.server(), self.upload())
        self.assertEqual("old-commerce", self.docker.running["commerce-service"])
        self.assertEqual({"version": "v0.0.2", "failed": None}, self.current()["commerce-service"])
        self.docker.unhealthy = set()
        serve(self.server(), self.upload())
        self.assertEqual("v0.0.3", self.version())

    def test_failed_release_rolls_back_and_is_remembered(self):
        self.docker.unhealthy = {"roomscanner-production/commerce-service:v0.0.3"}
        with self.assertRaisesRegex(RuntimeError, "rolled back"):
            serve(self.server(), self.upload())
        self.assertEqual("old-commerce", self.docker.running["commerce-service"])
        self.assertEqual({"version": "v0.0.2", "failed": "v0.0.3"}, self.current()["commerce-service"])
        ups = len(self.docker.ups)
        with self.assertRaisesRegex(RuntimeError, "already failed"):
            serve(self.server(), self.upload())
        self.assertEqual(ups, len(self.docker.ups))

    def test_next_release_clears_the_failure(self):
        self.docker.unhealthy = {"roomscanner-production/commerce-service:v0.0.3"}
        with self.assertRaises(RuntimeError):
            serve(self.server(), self.upload())
        serve(self.server(), self.upload(self.manifest(version="v0.0.4")))
        self.assertEqual({"version": "v0.0.4", "failed": None}, self.current()["commerce-service"])

    def interrupt(self):
        with self.assertRaises(KeyboardInterrupt):
            serve(self.server(), self.upload())

    def test_restart_after_the_switch_keeps_a_healthy_release(self):
        self.docker.stop_after_up = True
        self.interrupt()
        self.assertEqual({"version": "v0.0.3", "failed": None}, self.current()["commerce-service"])
        self.assertEqual("roomscanner-production/commerce-service:v0.0.3", self.docker.running["commerce-service"])

    def test_restart_after_the_switch_rolls_back_an_unhealthy_release(self):
        self.docker.stop_after_up = True
        self.docker.unhealthy = {"roomscanner-production/commerce-service:v0.0.3"}
        self.interrupt()
        self.assertEqual({"version": "v0.0.2", "failed": "v0.0.3"}, self.current()["commerce-service"])
        self.assertEqual("old-commerce", self.docker.running["commerce-service"])

    def test_restart_before_the_switch_allows_a_retry(self):
        self.docker.stop_before_up = True
        self.interrupt()
        self.assertEqual({"version": "v0.0.2", "failed": None}, self.current()["commerce-service"])
        serve(self.server(), self.upload())
        self.assertEqual("v0.0.3", self.version())

    def test_restart_before_the_switch_does_not_blame_the_release_for_a_slow_old_version(self):
        self.docker.stop_before_up = True
        self.interrupt()
        self.docker.unhealthy = {"old-commerce"}
        self.assertEqual({"version": "v0.0.2", "failed": None}, self.current()["commerce-service"])

    def test_restart_starts_a_container_that_was_only_created(self):
        self.docker.stop_after_up = True
        self.interrupt()
        self.current()
        self.assertEqual(["roomscanner-production/commerce-service:v0.0.3"] * 2, self.docker.ups)

    def test_restart_that_lost_the_container_restores_the_old_version(self):
        self.docker.stop_before_up = True
        self.interrupt()
        with patch.object(self.docker, "image", side_effect=RuntimeError("expected one container")):
            self.current()
        self.assertEqual(["old-commerce"], self.docker.ups)

    def test_files_left_by_a_restart_are_removed(self):
        left_over = self.root / "state" / "incoming-old"
        left_over.mkdir()
        (left_over / "image.tar.gz").write_text("x")
        self.current()
        self.assertFalse(left_over.exists())

    def test_connection_lost_during_upload_changes_nothing(self):
        whole = self.upload(image=b"x" * 50_000).getvalue()
        self.assert_refused_untouched(io.BytesIO(whole[:30_000]))

    def test_full_disk_is_refused_before_anything_changes(self):
        with patch.object(apply.shutil, "disk_usage") as usage:
            usage.return_value.free = apply.SPARE_BYTES
            self.assert_refused_untouched(self.upload())
        self.assertEqual([], self.docker.loaded)

    def test_failed_clean_up_does_not_undo_a_deployment(self):
        self.docker.remove_old = lambda *_: (_ for _ in ()).throw(OSError("busy"))
        serve(self.server(), self.upload())
        self.assertEqual("v0.0.3", self.version())

    def fail_rollback(self):
        """Deploy a bad release after which the old version is unhealthy too, as a migration can cause."""
        self.docker.unhealthy = {"roomscanner-production/commerce-service:v0.0.3"}
        original_up = self.docker.up
        def break_old_image(component, overlay):
            original_up(component, overlay)
            self.docker.unhealthy.add("old-commerce")
        with patch.object(self.docker, "up", break_old_image), \
                self.assertRaisesRegex(RuntimeError, "rollback not verified"):
            serve(self.server(), self.upload())

    def test_newer_release_can_fix_a_failed_rollback(self):
        self.fail_rollback()
        self.assertEqual({"version": "v0.0.2", "failed": "v0.0.3"}, self.current()["commerce-service"])
        serve(self.server(), self.upload(self.manifest(version="v0.0.4")))
        self.assertEqual({"version": "v0.0.4", "failed": None}, self.current()["commerce-service"])

    def test_failed_rollback_does_not_block_other_services(self):
        self.fail_rollback()
        serve(self.server(), self.upload(self.manifest(component="review-service")))
        self.assertEqual("v0.0.3", self.version("review-service"))

    def test_rollback_that_could_not_start_is_tried_again(self):
        self.docker.unhealthy = {"roomscanner-production/commerce-service:v0.0.3"}
        original_up = self.docker.up
        def refuse_old_image(component, overlay):
            if "old-commerce" in overlay.read_text():
                raise OSError("Docker is not running")
            original_up(component, overlay)
        with patch.object(self.docker, "up", refuse_old_image):
            for request in (self.upload(), io.BytesIO(b"current\n")):
                with self.assertRaisesRegex(RuntimeError, "rollback not verified"):
                    serve(self.server(), request)
        self.assertEqual({"version": "v0.0.2", "failed": "v0.0.3"}, self.current()["commerce-service"])
        self.assertEqual("old-commerce", self.docker.running["commerce-service"])

    def test_recorded_release_is_never_rolled_back(self):
        original_unlink = Path.unlink
        def fail_on_journal(path, **options):
            if path.name == "pending.json":
                raise OSError("disk error")
            original_unlink(path, **options)
        with patch.object(Path, "unlink", fail_on_journal), self.assertRaises(OSError):
            serve(self.server(), self.upload())
        self.docker.unhealthy = {"roomscanner-production/commerce-service:v0.0.3"}
        self.assertEqual({"version": "v0.0.3", "failed": None}, self.current()["commerce-service"])
        self.assertEqual("roomscanner-production/commerce-service:v0.0.3", self.docker.running["commerce-service"])

    def test_stalled_upload_is_abandoned(self):
        for sent in (b"", b"apply 100 100 100\n", self.upload().getvalue()[:-1]):
            with self.subTest(sent[:20]), patch.multiple(apply, REQUEST_SECONDS=1, UPLOAD_SECONDS=1):
                read_end, write_end = os.pipe()
                with os.fdopen(read_end, "rb") as stream, os.fdopen(write_end, "wb", buffering=0) as sender:
                    sender.write(sent)
                    with self.assertRaisesRegex(RuntimeError, "took too long"):
                        serve(self.server(), stream)
        self.assertEqual([], self.docker.ups)
        self.assertEqual([], list((self.root / "state").iterdir()))

    def test_unknown_request_is_refused(self):
        with self.assertRaises(ValueError):
            serve(self.server(), io.BytesIO(b"shell\n"))


if __name__ == "__main__":
    unittest.main()
