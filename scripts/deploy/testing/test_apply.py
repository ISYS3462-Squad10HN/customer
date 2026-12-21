#!/usr/bin/env python3
"""Local deterministic test fixtures; no Docker daemon, network, or live VM."""
import importlib.util
import io
import hashlib
import json
import tarfile
import subprocess
import tempfile
import unittest
import urllib.error
from pathlib import Path
from unittest.mock import Mock, patch

if "deploy" not in globals():
    spec = importlib.util.spec_from_file_location("deploy", Path(__file__).with_name("apply.py"))
    deploy = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(deploy)

A, B, C = "a" * 40, "b" * 40, "c" * 40
OLD, NEW = "sha256:" + "a" * 64, "sha256:" + "b" * 64


class DeploymentTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.addCleanup(self.temp.cleanup)
        self.state, self.journal = self.root / "active.json", self.root / "pending.json"
        self.previous = dict.fromkeys(deploy.PORTS, OLD)
        fixture_patch = patch.object(deploy, "verify_testing_fixture")
        self.fixture_probe = fixture_patch.start()
        self.addCleanup(fixture_patch.stop)
        self.stack = Mock()
        self.stack.inspect.return_value = {"Image": OLD}
        self.config = {"services": {}}
        self.candidate = {"web": (self.root / "disk.tar.gz", "roomscanner/web:ci-" + B, NEW, B)}
        deploy.atomic_json(self.state, {"revision": A, "images": self.previous})

    def go(self, rev=B, base=A):
        deploy.transact(self.stack, self.state, self.journal, rev, base, self.candidate,
                        self.config)

    def image_ok(self):
        return json.dumps([{"Id": NEW, "Config": {"Labels": {
            "org.opencontainers.image.revision": B,
            "org.opencontainers.image.source": deploy.REPOSITORY}}}])

    def test_wrong_machine_does_not_run_commands(self):
        target, key, mid = (self.root / p for p in ("target", "key", "mid"))
        target.write_text(json.dumps({"machine_id": "not-this-guest", "project": deploy.PROJECT}))
        key.write_text("unused")
        mid.write_text("other-host")
        with patch.multiple(deploy, TARGET=target, KEY=key, MACHINE=mid), \
             patch.object(deploy, "secure"), patch.object(deploy, "root_chain"), \
             patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "wrong VM"):
                deploy.check_target()
            cli.assert_not_called()

    def test_stale_reference_rejected_before_docker_mutations(self):
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "stale"):
                self.go(base=C)
        cli.assert_not_called()
        self.stack.use_images.assert_not_called()

    def test_conflicting_replay(self):
        with self.assertRaisesRegex(RuntimeError, "conflicting"):
            self.go(rev=A)
        self.stack.use_images.assert_not_called()

    def test_get_current_detects_out_of_band_drift(self):
        self.stack.inspect.return_value = {"Image": NEW, "State": {
            "Running": True, "OOMKilled": False}}
        with self.assertRaisesRegex(RuntimeError, "runtime drift"):
            deploy.current_revision(self.stack, self.state, self.journal)
        self.stack.use_images.assert_not_called()

    def test_get_current_reports_known_good_or_bootstrap(self):
        self.stack.inspect.return_value = {"Image": OLD, "State": {
            "Running": True, "OOMKilled": False}}
        self.assertEqual(deploy.current_revision(self.stack, self.state, self.journal), A)
        self.state.unlink()
        self.assertEqual(deploy.current_revision(self.stack, self.state, self.journal), "bootstrap")
        self.stack.use_images.assert_not_called()

    def test_partial_bootstrap_cannot_mutate(self):
        self.state.unlink()
        with self.assertRaisesRegex(RuntimeError, "incomplete"):
            self.go(base="bootstrap")
        self.stack.use_images.assert_not_called()

    def test_exact_running_ids_checked_before_commit(self):
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            self.go()
        new_set = self.previous | {"web": NEW}
        self.stack.use_images.assert_called_once_with(new_set, ["web"])
        self.stack.verify.assert_called_with(new_set, self.config)
        self.assertEqual(json.loads(self.state.read_text()), {"revision": B, "images": new_set,
                                                                "source_revisions": {"web": B}})
        self.assertFalse(self.journal.exists())

    def test_docs_only_noop_does_not_tag_load_or_restart(self):
        self.candidate.clear()
        with patch.object(deploy, "run") as cli:
            self.go()
        cli.assert_not_called()
        self.stack.use_images.assert_not_called()
        self.assertEqual(json.loads(self.state.read_text())["revision"], B)

    def test_failed_load_never_changes_containers_or_state(self):
        with patch.object(deploy, "run", side_effect=RuntimeError("disk read")):
            with self.assertRaisesRegex(RuntimeError, "disk read"):
                self.go()
        self.stack.use_images.assert_not_called()
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.assertFalse(self.journal.exists())

    def test_unhealthy_candidate_rolls_back_and_does_not_commit(self):
        self.stack.verify.side_effect = (None, RuntimeError("new unhealthy"), None)
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            with self.assertRaisesRegex(RuntimeError, "new unhealthy"):
                self.go()
        self.stack.use_images.assert_called_with(self.previous, ["web"])
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.assertFalse(self.journal.exists())

    def test_failed_rollback_keeps_recovery_journal(self):
        self.stack.verify.side_effect = (None, RuntimeError("new unhealthy"),
                                        RuntimeError("rollback unhealthy"))
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            with self.assertRaisesRegex(RuntimeError, "rollback not verified"):
                self.go()
        self.assertTrue(self.journal.exists())
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)

    def test_recovers_uncommitted_prior_attempt_before_next_deploy(self):
        deploy.atomic_json(self.journal, {"previous": self.previous, "changed": ["web"],
                                         "next_revision": B})
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            self.go()
        self.assertEqual(self.stack.use_images.call_args_list[0].args,
                         (self.previous, ["web"]))

    def bundle(self, data, native_tag=True, source=deploy.REPOSITORY, bad_id=False,
               source_revision=B):
        folder = self.root / B
        folder.mkdir(mode=0o700)
        path = folder / "web.tar.gz"
        config = json.dumps({"config": {"Labels": {
            "org.opencontainers.image.source": source,
            "org.opencontainers.image.revision": source_revision}}}).encode()
        image = NEW if bad_id else "sha256:" + hashlib.sha256(config).hexdigest()
        file = "blobs/sha256/" + image[7:]
        encoded = json.dumps([{"Config": file, "RepoTags": [
            "roomscanner/web:ci-" + source_revision if native_tag else "roomscanner/web:local"]}]).encode()
        with tarfile.open(path, "w:gz") as tar:
            for name, value in (("manifest.json", encoded), (file, config)):
                meta = tarfile.TarInfo(name)
                meta.size = len(value)
                tar.addfile(meta, io.BytesIO(value))
        data.setdefault("sha256", deploy.sha(path))
        (folder / "testing-manifest.json").write_text(json.dumps(
            {"schema": 1, "target": deploy.TARGET_INTENT, "repository": deploy.REPOSITORY,
             "ref": "refs/heads/main", "revision": B, "base_revision": A,
             "images": {"web": {"id": image, "source_revision": source_revision} | data}}))
        (folder / "testing-manifest.sig").touch()
        return folder

    def test_distinguishes_signed_component_source_from_release_sha(self):
        folder = self.bundle({}, source_revision=A)
        with patch.object(deploy, "run"):
            rev, base, entries = deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual((rev, base, entries["web"][3]), (B, A, A))

    def test_archive_image_id_mismatch_rejected_pre_load(self):
        folder = self.bundle({}, bad_id=True)
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "archive config ID mismatch"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual(cli.call_count, 1)

    def test_foreign_oci_provenance_rejected_pre_load(self):
        folder = self.bundle({}, source="https://github.com/outside/unrelated")
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "archive provenance"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual(cli.call_count, 1)

    def test_no_docker_socket_mount(self):
        config = {"services": {"web": {"volumes": [
            {"type": "bind", "source": "/var/run/docker.sock",
             "target": "/var/run/docker.sock", "read_only": True}]}}}
        with self.assertRaisesRegex(RuntimeError, "unexpected host mount"):
            deploy.guard_compose(config, self.root)

    def test_host_public_port_and_hook_rejected(self):
        config = {"services": {"web": {"ports": [
            {"host_ip": "0.0.0.0", "target": 8080, "published": "3000"}]}}}
        with self.assertRaisesRegex(RuntimeError, "unexpected exposure"):
            deploy.guard_compose(config, self.root)
        with self.assertRaisesRegex(RuntimeError, "unsafe Compose option"):
            deploy.guard_compose({"services": {"web": {"post_start": [{"command": "id"}]}}},
                                 self.root)

    def test_untrusted_stack_parent_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "path not root-controlled"):
            deploy.root_chain(self.root)

    def test_partial_artifact_rejected_on_checksum(self):
        folder = self.bundle({"sha256": "0" * 64})
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "checksum"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual(cli.call_args.args[:3], ("openssl", "dgst", "-sha256"))
        self.assertEqual(cli.call_count, 1)

    def test_canonical_tag_prevents_existing_tag_clobber(self):
        folder = self.bundle({}, native_tag=False)
        with patch.object(deploy, "run"):
            with self.assertRaisesRegex(RuntimeError, "non-canonical archive tag"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)

    def test_browser_fixture_gate_requires_id_and_name(self):
        good = {"providerName": "Tokyo Bay Hotel", "providerId": "01a1f640-bc00-7cf6-bcad-121d5cd73070"}
        for items, accepted in [([good], True), ([], False), ([good | {"providerId": "other"}], False)]:
            with self.subTest(items=items):
                response = io.BytesIO(json.dumps({"items": items}).encode())
                response.status = 200
                with patch.object(deploy.OPEN, "open", return_value=response) as request:
                    if accepted:
                        deploy.verify_testing_fixture_once()
                    else:
                        with self.assertRaisesRegex(RuntimeError, "expected Tokyo Bay"):
                            deploy.verify_testing_fixture_once()
                    self.assertIn("127.0.0.1:3000/api/providers/search?", request.call_args.args[0])

    def test_docs_only_zero_image_revision_verifies_fixture_before_advancing(self):
        self.candidate = {}
        self.go()
        self.fixture_probe.assert_called_once()
        self.stack.use_images.assert_not_called()
        self.assertEqual(json.loads(self.state.read_text())["revision"], B)

    def test_fixture_failure_rolls_back_candidate_not_previous(self):
        self.candidate = {"discovery-service": (self.root / "disk.tar.gz",
                          "roomscanner/discovery-service:ci-" + B, NEW, B)}
        with patch.object(deploy, "run", return_value=self.image_ok()), \
             patch.object(deploy, "verify_testing_fixture", side_effect=RuntimeError("missing fixture")) as probe:
            with self.assertRaisesRegex(RuntimeError, "missing fixture"):
                self.go()
        probe.assert_called_once()
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.stack.use_images.assert_called_with(self.previous, ["discovery-service"])

    def test_search_gateway_404_explicitly_blocks_feature_acceptance(self):
        fake = urllib.error.HTTPError("http://localhost", 404, "not found", {}, io.BytesIO(b"{}"))
        with patch.object(deploy.OPEN, "open", side_effect=fake) as request:
            status = deploy.browser_search_status()
        self.assertIn("BLOCKED #229", status)
        self.assertIn("/api/providers/search?", request.call_args.args[0])

    def test_typed_search_unavailable_not_fixture_claim(self):
        fake = urllib.error.HTTPError("http://localhost", 503, "not available", {},
                                      io.BytesIO(b'{"code":"SEARCH_UNAVAILABLE"}'))
        with patch.object(deploy.OPEN, "open", side_effect=fake):
            status = deploy.browser_search_status()
        self.assertIn("expected typed unavailable", status)
        self.assertIn("no Catalogue verified", status)

    def test_verified_signature_then_tampered_manifest_rejected(self):
        folder = self.bundle({})
        private, public = self.root / "handoff.key", self.root / "handoff.pub"
        manifest, signature = folder / "testing-manifest.json", folder / "testing-manifest.sig"
        def openssl(*args):
            subprocess.run(("openssl", *map(str, args)), check=True, capture_output=True)
        openssl("genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256",
                "-out", private)
        openssl("pkey", "-in", private, "-pubout", "-out", public)
        openssl("dgst", "-sha256", "-sign", private, "-out", signature, manifest)
        with patch.object(deploy, "KEY", public):
            deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
            with manifest.open("a") as file:
                file.write("\n")
            with self.assertRaises(subprocess.CalledProcessError):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)

    def test_cli_source_mismatch_rejected_before_signature(self):
        folder = self.bundle({})
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "bad requested source SHA"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, A)
        cli.assert_not_called()

    def test_complete_archive_yields_expected_image(self):
        folder = self.bundle({})
        with patch.object(deploy, "run"):
            rev, base, entries = deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        image = json.loads((folder / "testing-manifest.json").read_text())["images"]["web"]["id"]
        self.assertEqual((rev, base, entries["web"][2]), (B, A, image))


if __name__ == "__main__":
    unittest.main()
