"""Exercise apply.py against a real Docker daemon with throwaway images and a private Compose project."""
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

import apply

COMMIT = "a" * 40
SOURCE_IMAGE = f"roomscanner/web:ci-{COMMIT}"


def docker(*args, **kwargs):
    result = subprocess.run(["docker", *args], capture_output=True, text=True, **kwargs)
    if result.returncode:
        raise AssertionError(result.stderr)
    return result.stdout


@unittest.skipIf(apply.CONFIG.parent.exists(), "would replace this production server's images")
@unittest.skipUnless(shutil.which("docker"), "needs Docker")
class RealDocker(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.project = f"rs-prodcd-test-{uuid4().hex[:8]}"
        for name, value in (("PROJECT", self.project), ("READY_SECONDS", 4), ("READY_DELAY", 1), ("SPARE_BYTES", 0)):
            patcher = patch.object(apply, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.first = f"{self.project}:first"
        self.build(self.first, "ok")
        self.compose = self.root / "compose.yml"
        # The built-in network still works when Docker's address pools are used up.
        self.compose.write_text(
            f"services:\n  web:\n    image: {self.first}\n    network_mode: bridge\n    init: true\n")
        (self.root / "env").write_text("")
        (self.root / "state").mkdir()
        (self.root / "web.json").write_text('{"version": "v0.0.1"}')
        self.addCleanup(self.clean_up)
        docker("compose", "-p", self.project, "-f", str(self.compose), "up", "-d", "--pull", "never")
        for command in (["genpkey", "-algorithm", "RSA", "-out", "key"],
                        ["pkey", "-in", "key", "-pubout", "-out", "pub"]):
            subprocess.run(["openssl", *command], cwd=self.root, check=True, capture_output=True)
        self.server = apply.Server(role="web", components=("web",), records=self.root, state=self.root / "state",
                                   key=self.root / "pub",
                                   docker=apply.Docker(self.root / "env", {"web": [self.compose]}))

    def clean_up(self):
        docker("compose", "-p", self.project, "-f", str(self.compose), "down", "--timeout", "1")
        images = docker("image", "ls", "--format", "{{.Repository}}:{{.Tag}}", "roomscanner-production/web").split()
        test_images = [f"roomscanner-production/web:v0.0.{number}" for number in range(2, 5)]
        for image in {self.first, *(set(images) & set(test_images))}:
            docker("image", "rm", "--force", image)

    def build(self, tag, health):
        docker("build", "--quiet", "--tag", tag, "--label", f"org.opencontainers.image.revision={COMMIT}",
               "--label", f"org.opencontainers.image.source={apply.SOURCE}", "-", input=(
                   f"FROM busybox:1.37.0\nRUN mkdir /www && echo {health} > /www/healthz\n"
                   'CMD ["httpd", "-f", "-p", "8080", "-h", "/www"]\n'))

    def release(self, version, health):
        self.build(SOURCE_IMAGE, health)
        image = self.root / "image.tar"
        docker("image", "save", "--output", str(image), SOURCE_IMAGE)
        docker("image", "rm", SOURCE_IMAGE)
        manifest = self.root / "manifest.json"
        manifest.write_text(json.dumps({
            "schema": 1, "target": "roomscanner-production", "role": "web", "component": "web", "version": version,
            "commit": COMMIT, "image": "x", "digest": "x", "archive": hashlib.sha256(image.read_bytes()).hexdigest()}))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", "key", "-out", "manifest.sig", "manifest.json"],
                       cwd=self.root, check=True)
        parts = [path.read_bytes() for path in (manifest, self.root / "manifest.sig", image)]
        request = b"apply %d %d %d\n" % tuple(map(len, parts)) + b"".join(parts)
        return apply.serve(self.server, io.BytesIO(request))

    def running(self):
        return self.server.docker.image("web")

    def test_releases_replace_roll_back_and_clean_up(self):
        self.assertEqual("applied", self.release("v0.0.2", "ok"))
        self.assertEqual("roomscanner-production/web:v0.0.2", self.running())

        with self.assertRaisesRegex(RuntimeError, "rolled back"):
            self.release("v0.0.3", "broken")
        self.assertEqual("roomscanner-production/web:v0.0.2", self.running())
        self.assertTrue(self.server.docker.ready("web", 4))
        self.assertEqual({"web": {"version": "v0.0.2", "failed": "v0.0.3"}}, self.server.current())

        self.release("v0.0.4", "ok")
        self.assertEqual({"web": {"version": "v0.0.4", "failed": None}}, self.server.current())
        kept = docker("image", "ls", "--format", "{{.Tag}}", "roomscanner-production/web").split()
        self.assertEqual({"v0.0.2", "v0.0.4"}, set(kept))

    @unittest.skipUnless(os.geteuid() == 0, "the installed command runs as root")
    def test_installed_command_reports_versions_and_refuses_bad_configuration(self):
        target = self.root / "target.json"
        config = {"role": "web", "machine_id": Path("/etc/machine-id").read_text().strip(), "records": str(self.root),
                  "env_file": str(self.root / "env"), "compose_files": {"web": [str(self.compose)]}}
        target.write_text(json.dumps(config))
        with patch.multiple(apply, CONFIG=target, KEY=self.root / "pub", STATE=self.root / "state"), \
                patch("sys.stderr", new_callable=io.StringIO) as errors, \
                patch("sys.stdout", new_callable=io.StringIO) as output, patch("sys.stdin") as request:
            request.buffer = io.BytesIO(b"current\n")
            self.assertEqual(0, apply.main())
            self.assertEqual({"web": {"version": "v0.0.1", "failed": None}}, json.loads(output.getvalue()))
            target.chmod(0o666)
            self.assertEqual(1, apply.main())
            self.assertIn("only root can change", errors.getvalue())
            target.chmod(0o600)
            target.write_text(json.dumps(config | {"machine_id": "other"}))
            self.assertEqual(1, apply.main())
            self.assertIn("another VM", errors.getvalue())


if __name__ == "__main__":
    unittest.main()
