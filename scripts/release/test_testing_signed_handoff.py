"""Controller -> tar intake -> real signature -> guest apply, with fake containers."""
from importlib.util import module_from_spec, spec_from_file_location
import io
import json
import os
from pathlib import Path
import subprocess
import tarfile
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, call, patch

from testing_poll import poll, sign_manifest
from testing_transport import receive
from test_testing_poll import API, A, B, C, WEB, ID

source = Path(__file__).resolve().parent.parent / "deploy/testing/apply.py"
spec = spec_from_file_location("testing_guest_apply", source)
guest = module_from_spec(spec)
spec.loader.exec_module(guest)


class HandoffCase(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.key, self.public = (self.root / "private.pem", self.root / "public.pem")
        subprocess.run(["openssl", "genpkey", "-algorithm", "EC", "-pkeyopt",
                        "ec_paramgen_curve:P-256", "-out", str(self.key)], check=True)
        subprocess.run(["openssl", "pkey", "-in", str(self.key), "-pubout",
                        "-out", str(self.public)], check=True)
        self.inbox = self.root / "inbox"
        self.inbox.mkdir(mode=0o700)
        self.checkpoint = self.root / "state.json"
        self.journal = self.root / "journal.json"
        self.previous = dict.fromkeys(guest.PORTS, "sha256:" + "7"*64)
        guest.atomic_json(self.checkpoint, {"revision": A, "images": self.previous})
        self.stack = Mock()
        self.stack.inspect.return_value = {"Image": self.previous["web"],
                                           "State": {"Running": True, "OOMKilled": False}}
        self.api = API()
        self.api.add(B, A, WEB, 10)
        self.api.add(C, B, 0, 11)

    def transport(self, *args):
        if args == ("--current",):
            return json.loads(self.checkpoint.read_text())["revision"]
        bundle = Path(args[3])
        blob = io.BytesIO()
        with tarfile.open(fileobj=blob, mode="w", format=tarfile.USTAR_FORMAT) as out:
            for p in sorted(bundle.iterdir()):
                out.add(p, arcname=p.name, recursive=False)
        blob.seek(0)
        receive(args[1], blob, self.inbox, self.apply)

    def apply(self, _, revision, __, path):
        with patch.object(guest, "KEY", self.public):
            rev, base, entries = guest.load_bundle(Path(path), {"inbox": str(self.inbox)}, revision)
        docker_id = entries["web"][2]
        fake_inspect = json.dumps([{"Id": docker_id, "Config": {"Labels": {
            "org.opencontainers.image.revision": B,
            "org.opencontainers.image.source": guest.REPOSITORY}}}])
        with (patch.object(guest, "run", side_effect=["loaded", fake_inspect]),
              patch.object(guest, "verify_testing_fixture") as fixture_gate):
            recovering = self.journal.exists()
            guest.transact(self.stack, self.checkpoint, self.journal, rev, base, entries, {})
            # A retained journal requires a successful recovery probe before the candidate probe.
            self.assertEqual(fixture_gate.call_args_list, [call(False)] * (2 if recovering else 1))


class SignedHandoff(HandoffCase):
    def test_signed_sparse_rollout_anchors_ancestor_image_and_new_checkpoint(self):
        self.assertIn("(1 changed", poll(self.api, ID, self.transport, self.root,
                                       self.key, sign_manifest))
        actual = json.loads(self.checkpoint.read_text())
        self.assertEqual(actual["revision"], C)
        self.assertEqual(actual["source_revisions"], {"web": B})
        self.assertEqual(self.api.requests, [("web", B)])
        self.stack.use_images.assert_called_once_with(actual["images"], ["web"], False)

    def test_signed_unhealthy_candidate_rolls_back(self):
        self.stack.verify.side_effect = [None, RuntimeError("bad testing health"), None]
        with self.assertRaisesRegex(RuntimeError, "bad testing health"):
            poll(self.api, ID, self.transport, self.root, self.key, sign_manifest)
        self.stack.use_images.assert_called_with(self.previous, ["web"], False)
        self.assertEqual(json.loads(self.checkpoint.read_text())["revision"], A)
        self.assertFalse(self.journal.exists())


class RetainedBundleReplay(HandoffCase):
    """A failed update, then a CI re-run of the same commit, recovered from the original signed bundle."""

    def setUp(self):
        super().setUp()
        self.running = dict(self.previous)
        self.healthy = self.rollback_works = False

        def use_images(images, changed, provider):
            self.assertFalse(provider)
            if images == self.previous and not self.rollback_works:
                raise RuntimeError("rollback failed")
            self.running.update({unit: images[unit] for unit in changed})

        def verify(images, _config):
            if self.running != images or images != self.previous and not self.healthy:
                raise RuntimeError("bad testing health")

        self.stack.use_images.side_effect = use_images
        self.stack.verify.side_effect = verify
        self.stack.inspect.side_effect = lambda unit: {
            "Image": self.running[unit], "State": {"Running": True, "OOMKilled": False}}
        self.retained = self.inbox / C

    def transport(self, *args):
        if args == ("--current",):
            return guest.current_revision(self.stack, self.checkpoint, self.journal)
        return super().transport(*args)

    def poll(self):
        return poll(self.api, ID, self.transport, self.root, self.key, sign_manifest)

    def replay(self):
        self.apply("--source-sha", C, "--bundle", str(self.retained))

    def bundle_bytes(self):
        return {p.name: p.read_bytes() for p in self.retained.iterdir()}

    def fail_then_rerun_ci(self):
        with self.assertRaises(RuntimeError):
            self.poll()
        self.original = self.bundle_bytes()
        self.api.history[B][0][0]["run_attempt"] = 2

    def assert_recovered(self):
        self.assertEqual(self.bundle_bytes(), self.original)
        self.assertFalse(self.journal.exists())
        self.assertEqual(json.loads(self.checkpoint.read_text())["revision"], C)
        self.assertEqual(self.poll(), "already on exact main")

    def test_replay_recovers_a_retained_journal_after_a_ci_rerun(self):
        self.fail_then_rerun_ci()
        self.assertTrue(self.journal.exists())
        with self.assertRaisesRegex(RuntimeError, "pending deployment"):
            self.poll()
        self.healthy = self.rollback_works = True
        self.replay()
        self.assert_recovered()

    def test_replay_recovers_a_rolled_back_update_after_a_ci_rerun(self):
        self.rollback_works = True
        self.fail_then_rerun_ci()
        self.assertFalse(self.journal.exists())
        with self.assertRaisesRegex(ValueError, "different signed artifact"):
            self.poll()
        self.healthy = True
        self.replay()
        self.assert_recovered()

    def test_replay_refuses_a_tampered_bundle_and_keeps_the_journal(self):
        self.fail_then_rerun_ci()
        self.healthy = self.rollback_works = True
        journal, running = self.journal.read_bytes(), dict(self.running)
        manifest = json.loads(self.original["testing-manifest.json"])
        manifest["runs"][0]["attempt"] = 2
        tampered = {"testing-manifest.json": json.dumps(manifest).encode(),
                    "web.tar.gz": self.original["web.tar.gz"] + b"x"}
        for name, content in tampered.items():
            with self.subTest(name):
                (self.retained / name).write_bytes(content)
                self.stack.use_images.reset_mock()
                with self.assertRaises((RuntimeError, ValueError, subprocess.CalledProcessError)):
                    self.replay()
                self.stack.use_images.assert_not_called()
                self.assertEqual(self.journal.read_bytes(), journal)
                self.assertEqual(self.running, running)
                (self.retained / name).write_bytes(self.original[name])
        self.replay()
        self.assert_recovered()


if __name__ == "__main__":
    unittest.main()
