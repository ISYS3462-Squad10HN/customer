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
from unittest.mock import Mock, patch

from testing_poll import poll, sign_manifest
from testing_transport import receive
from test_testing_poll import API, A, B, C, WEB, ID

source = Path(__file__).resolve().parent.parent / "deploy/testing/apply.py"
spec = spec_from_file_location("testing_guest_apply", source)
guest = module_from_spec(spec)
spec.loader.exec_module(guest)


class SignedHandoff(unittest.TestCase):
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
            guest.transact(self.stack, self.checkpoint, self.journal, rev, base, entries, {})
            fixture_gate.assert_called_once()

    def test_signed_sparse_rollout_anchors_ancestor_image_and_new_checkpoint(self):
        self.assertIn("(1 changed", poll(self.api, ID, self.transport, self.root,
                                       self.key, sign_manifest))
        actual = json.loads(self.checkpoint.read_text())
        self.assertEqual(actual["revision"], C)
        self.assertEqual(actual["source_revisions"], {"web": B})
        self.assertEqual(self.api.requests, [("web", B)])
        self.stack.use_images.assert_called_once_with(actual["images"], ["web"])

    def test_signed_unhealthy_candidate_rolls_back(self):
        self.stack.verify.side_effect = [None, RuntimeError("bad testing health"), None]
        with self.assertRaisesRegex(RuntimeError, "bad testing health"):
            poll(self.api, ID, self.transport, self.root, self.key, sign_manifest)
        self.stack.use_images.assert_called_with(self.previous, ["web"])
        self.assertEqual(json.loads(self.checkpoint.read_text())["revision"], A)
        self.assertFalse(self.journal.exists())


if __name__ == "__main__":
    unittest.main()
