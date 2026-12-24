"""Exercise apply.py against a real Docker daemon with throwaway images and a private Compose project."""
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from uuid import uuid4

import apply

COMMIT = "a" * 40


def docker(*args, **kwargs):
    result = subprocess.run(["docker", *args], capture_output=True, text=True, **kwargs)
    if result.returncode:
        raise AssertionError(result.stderr)
    return result.stdout


def keeps_registry_digests():
    """Production uses Docker's containerd image store. The older store cannot load an image by its digest."""
    status = shutil.which("docker") and docker("info", "--format", "{{json .DriverStatus}}")
    return "io.containerd.snapshotter" in (status or "")


class ConnectedPeers(apply.Peers):
    """There is no registry or gateway in this test."""

    def joined(self, *_):
        return True


class AttestedByTest(apply.Provenance):
    def script(self, *_):
        pass

    def verify_approval(self, *_):
        pass


@unittest.skipIf(apply.CONFIG.parent.exists(), "would replace this production server's images")
@unittest.skipUnless(keeps_registry_digests(), "needs Docker with the containerd image store")
class RealDocker(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.project = f"rs-prodcd-test-{uuid4().hex[:8]}"
        self.repository = f"localhost/{self.project}/customer-"
        for name, value in (("PROJECT", self.project), ("REPOSITORY", self.repository), ("READY_SECONDS", 4),
                            ("RETRY_DELAY", 1), ("SPARE_BYTES", 0)):
            patcher = patch.object(apply, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        for folder in ("state", "deployed", "production-trust", "production-evidence"):
            (self.root / folder).mkdir()
        (self.root / "production-trust/roots.jsonl").write_text("not used")
        (self.root / ".env.vm").write_text("")
        for command in (["genpkey", "-algorithm", "RSA", "-out", "key"],
                        ["pkey", "-in", "key", "-pubout", "-out", "pub"]):
            subprocess.run(["openssl", *command], cwd=self.root, check=True, capture_output=True)
        self.compose = self.root / "compose.yml"
        engine = apply.Docker(self.root / ".env.vm", {"web": [self.compose]})
        self.server = apply.Server(
            role="web", components=("web",), records=self.root / "deployed", state=self.root / "state",
            key=self.root / "pub", testing_key=self.root / "pub", docker=engine,
            provenance=AttestedByTest(self.root, self.root),
            peers=ConnectedPeers("", self.root / ".env.vm", {"web": []}, engine),
            smoke=SimpleNamespace(passes=lambda *_: True))
        self.addCleanup(self.clean_up)
        self.start_first_release()

    def start_first_release(self):
        record, manifest, parts = self.build("v0.0.1", "ok")
        archive = apply.save_image(io.BytesIO(b"".join(parts)), manifest, record, self.root / "first.tar")
        self.server.docker.load(archive, record)
        # The built-in network still works when Docker's address pools are used up.
        self.compose.write_text(f"services:\n  web:\n    image: {apply.reference(record)}\n"
                                "    network_mode: bridge\n    init: true\n")
        (self.root / "deployed/web.json").write_text(json.dumps(record))
        docker("compose", "-p", self.project, "-f", str(self.compose), "up", "-d", "--pull", "never")

    def clean_up(self):
        docker("compose", "-p", self.project, "-f", str(self.compose), "down", "--timeout", "1")
        for digest in self.images():
            docker("image", "rm", "--force", f"{self.repository}web@{digest}")

    def images(self):
        return set(docker("image", "ls", "--no-trunc", "--format", "{{.Digest}}", self.repository + "web").split())

    def build(self, version, health):
        """Build an image and split it into the registry manifest and parts that the controller would send."""
        built = f"{self.project}:build"
        docker("build", "--quiet", "--provenance=false", "--tag", built,
               "--label", f"org.opencontainers.image.revision={COMMIT}",
               "--label", f"org.opencontainers.image.source={apply.SOURCE}", "-", input=(
                   f"FROM busybox:1.37.0\nRUN mkdir /www && echo {health} > /www/healthz && echo {version} > /www/v\n"
                   'CMD ["httpd", "-f", "-p", "8080", "-h", "/www"]\n'))
        saved = self.root / "saved.tar"
        docker("image", "save", "--output", str(saved), built)
        docker("image", "rm", built)
        with tarfile.open(saved) as layout:
            def read(name):
                return layout.extractfile(name).read()
            digest = json.loads(read("index.json"))["manifests"][0]["digest"]
            manifest = read(apply.blob_name(digest))
            content = json.loads(manifest)
            parts = [read(apply.blob_name(name)) for name in dict.fromkeys(
                part["digest"] for part in (content["config"], *content["layers"]))]
        return {"component": "web", "version": version, "commit": COMMIT, "image": self.repository + "web",
                "digest": digest}, manifest, parts

    @patch.object(apply, "check_acceptance", lambda *_: None)
    def release(self, version, health, change=lambda parts: parts):
        record, manifest, parts = self.build(version, health)
        request = self.root / "request.json"
        request.write_text(json.dumps({"schema": 2, "target": "roomscanner-production", "role": "web", **record}))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", "key", "-out", "request.sig", "request.json"],
                       cwd=self.root, check=True)
        signed = [request.read_bytes(), (self.root / "request.sig").read_bytes()]
        head = [*signed, *signed, manifest, b"attestation", b"approval"]
        sent = b"apply %d %d %d %d %d %d %d\n" % tuple(map(len, head)) + b"".join(head) + b"".join(change(parts))
        apply.serve(self.server, io.BytesIO(sent))
        return record

    def running(self):
        return self.server.docker.container("web")["Config"]["Image"].partition("@")[2]

    def version(self):
        return self.server.current()["services"]["web"]["version"]

    def test_attested_digest_is_deployed_rolled_back_and_cleaned_up(self):
        first = self.running()
        second = self.release("v0.0.2", "ok")["digest"]
        self.assertEqual((second, "v0.0.2"), (self.running(), self.version()))
        self.assertEqual({first, second}, self.images())

        with self.assertRaisesRegex(RuntimeError, "rolled back"):
            self.release("v0.0.3", "broken")
        self.assertEqual((second, "v0.0.2"), (self.running(), self.version()))
        self.assertTrue(self.server.docker.ready("web", 4))

        with self.assertRaisesRegex(RuntimeError, "does not match the attested manifest"):
            self.release("v0.0.4", "ok", lambda parts: [*parts[:-1], b"x" * len(parts[-1])])
        self.assertEqual(second, self.running())

        fourth = self.release("v0.0.4", "ok")["digest"]
        self.assertEqual({second, fourth}, self.images())

    def test_failed_rollback_stops_releases_until_it_is_cleared(self):
        first = self.running()
        ready = self.server.docker.ready
        with patch.object(self.server.docker, "ready", side_effect=[True, True, False, False]), \
                self.assertRaises(apply.Halted):
            self.release("v0.0.2", "ok")
        with self.assertRaises(apply.Halted):
            self.release("v0.0.3", "ok")
        self.assertEqual(first, self.running())
        self.assertIn("web", self.server.current()["halted"])
        (self.root / "state/halted").unlink()
        self.assertTrue(ready("web", 4))
        self.release("v0.0.3", "ok")
        self.assertEqual("v0.0.3", self.version())

    @unittest.skipUnless(os.geteuid() == 0, "the installed command runs as root")
    def test_installed_command_reports_versions_and_refuses_bad_configuration(self):
        target = self.root / "target.json"
        config = {"role": "web", "machine_id": Path("/etc/machine-id").read_text().strip(), "root": str(self.root),
                  "smoke": {"sha256": "0" * 64, "scope": "test"}, "source": str(self.root),
                  "registry": "http://127.0.0.1:1", "dependencies": {"web": []},
                  "compose_files": {"web": [str(self.compose)]}}
        target.write_text(json.dumps(config))
        with patch.multiple(apply, CONFIG=target, KEY=self.root / "pub", TESTING_KEY=self.root / "pub",
                            STATE=self.root / "state"), \
                patch.object(apply, "require_accepted_policy"), \
                patch("sys.stderr", new_callable=io.StringIO) as errors, \
                patch("sys.stdout", new_callable=io.StringIO) as output, patch("sys.stdin") as request:
            request.buffer = io.BytesIO(b"current\n")
            self.assertEqual(0, apply.main())
            self.assertEqual({"halted": None, "services": {
                "web": {"version": "v0.0.1", "commit": COMMIT, "failed": None}}}, json.loads(output.getvalue()))
            target.chmod(0o666)
            self.assertEqual(1, apply.main())
            self.assertIn("only root can change", errors.getvalue())
            target.chmod(0o600)
            for change, reason in (({"machine_id": "other"}, "another VM"), ({"dependencies": {}}, "dependencies")):
                target.write_text(json.dumps(config | change))
                self.assertEqual(1, apply.main())
                self.assertIn(reason, errors.getvalue())


if __name__ == "__main__":
    unittest.main()
