"""Disposable Compose config-hash compatibility check for the rehearsal adapter.

Synthetic services use no host mounts, published ports, external network,
RoomScanner workload, credentials or deployment configuration.
"""
from contextlib import contextmanager
import json
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
import unittest
from uuid import uuid4

import apply

IMAGE = "busybox:1.37.0"
COMPOSE_VERSION = "5.8.1"
UNITS = ("required-env", "optional-present", "optional-absent", "inline-only")
ENV_UNITS = {"required-env", "optional-present"}


def fixture_files(directory):
    """Create only fake values, also exposing the real overlay/env-file merge path."""
    (directory / ".env").write_text("FIXTURE_PROJECT_VALUE=synthetic-project\n", encoding="ascii")
    (directory / "required.env").write_text("FIXTURE_VALUE=synthetic-before\n", encoding="ascii")
    (directory / "optional.env").write_text("FIXTURE_VALUE=synthetic-before\n", encoding="ascii")
    base = directory / "fixture.json"
    common = {"image": IMAGE, "command": ["sleep", "300"], "network_mode": "none",
              "user": "65534:65534", "cap_drop": ["ALL"], "security_opt": ["no-new-privileges:true"],
              "read_only": True, "mem_limit": "32m", "pids_limit": 16}
    services = {
        "required-env": common | {"env_file": [{"path": "required.env", "required": True}]},
        "optional-present": common | {"env_file": [{"path": "optional.env", "required": False}]},
        "optional-absent": common | {"env_file": [{"path": "absent.env", "required": False}]},
        "inline-only": common | {"environment": {"FIXTURE_VALUE": "synthetic-inline"}},
    }
    base.write_text(json.dumps({"services": services}), encoding="ascii")
    overlay = directory / "images.json"
    overlay.write_text(json.dumps({"services": {
        unit: {"image": IMAGE, "environment": {"FIXTURE_OVERLAY": "${FIXTURE_PROJECT_VALUE}"}}
        for unit in UNITS}}), encoding="ascii")
    return base, overlay


def rendered_hashes(output):
    """Same wildcard output/strict expected service shape used by GuestRuntime."""
    hashes = {}
    for line in output.splitlines():
        fields = line.split()
        if len(fields) != 2 or fields[0] in hashes or not re.fullmatch(r"[0-9a-f]{64}", fields[1]):
            raise AssertionError("invalid disposable Compose service hash")
        hashes[fields[0]] = fields[1]
    if set(hashes) != set(UNITS):
        raise AssertionError("incomplete disposable Compose service hash set")
    return hashes


@contextmanager
def fixture_diagnostics(operation, project="", directory=None):
    try:
        yield
    except subprocess.CalledProcessError as error:
        # This context contains only fixture commands and fake settings.
        detail = error.stderr or "no diagnostic stderr"
        if project:
            detail = detail.replace(project, "<fixture-project>")
        if directory is not None:
            detail = detail.replace(str(directory), "<fixture-dir>")
        detail = "".join(char for char in detail if char.isprintable() or char in "\n\t")
        raise AssertionError(f"Disposable config-hash fixture {operation} failed (exit {error.returncode}): "
                             f"{detail[-2000:]}") from None


def alter_env_files(directory):
    for name in ("required.env", "optional.env"):
        (directory / name).write_text("FIXTURE_VALUE=synthetic-after\n", encoding="ascii")


class ComposeHashCompatibility(unittest.TestCase):
    def test_resolved_wildcard_hash_matches_running_container_labels(self):
        # Never use a known deployment guest. CI provides the disposable local
        # Docker daemon and explicitly pulls the same versioned test image as its other fixtures.
        self.assertFalse(apply.TARGET.parent.exists() or Path("/etc/roomscanner-production").exists(),
                         "refusing a RoomScanner deployment guest")
        with fixture_diagnostics("preflight"):
            compose = apply.run(*apply.DOCKER, "compose", "version", "--short")
            self.assertEqual(compose.removeprefix("v"), COMPOSE_VERSION,
                             "fixture requires the reviewed pinned Compose version")
            apply.run(*apply.DOCKER, "image", "inspect", IMAGE)
        print(f"Disposable Compose {compose} config-hash compatibility", flush=True)
        project = f"rs-config-hash-test-{uuid4().hex[:12]}"
        with TemporaryDirectory(prefix="rs-config-hash-") as temporary:
            directory = Path(temporary)
            base, overlay = fixture_files(directory)
            stack = apply.Stack(directory, directory, engagement=False)
            stack.cmd = (*apply.DOCKER, "compose", "--project-name", project,
                         "--project-directory", str(directory), "--env-file", str(directory / ".env"),
                         "-f", str(base))
            self.assertEqual(stack.overlay, overlay)

            def hashes():
                return rendered_hashes(stack.compose("config", "--hash", "*", overlay=True))

            def containers():
                labels, ids = {}, {}
                for unit in UNITS:
                    identifier = stack.compose("ps", "--all", "--quiet", unit, overlay=True).splitlines()
                    self.assertEqual(len(identifier), 1)
                    self.assertRegex(identifier[0], r"^[0-9a-f]{12,64}$")
                    inspected = json.loads(apply.run(*apply.DOCKER, "inspect", identifier[0]))
                    self.assertEqual(len(inspected), 1)
                    data = inspected[0]
                    self.assertTrue(data["State"]["Running"])
                    config_labels = data["Config"]["Labels"]
                    self.assertEqual(config_labels["com.docker.compose.project"], project)
                    self.assertEqual(config_labels["com.docker.compose.service"], unit)
                    labels[unit] = config_labels["com.docker.compose.config-hash"]
                    self.assertRegex(labels[unit], r"^[0-9a-f]{64}$")
                    ids[unit] = data["Id"]
                return labels, ids

            def recreate(*units):
                stack.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never", "--force-recreate", *units,
                              overlay=True, timeout=90)

            try:
                with fixture_diagnostics("recreate and compare", project, directory):
                    recreate(*UNITS)
                    before = hashes()
                    labels, original_ids = containers()
                    self.assertEqual(before, labels, "fresh Compose container labels do not match resolved --hash")

                    alter_env_files(directory)
                    after = hashes()
                    self.assertEqual({unit for unit in UNITS if after[unit] != before[unit]}, ENV_UNITS,
                                     "only services with modified service env_file should have changed hashes")
                    self.assertEqual(containers(), (before, original_ids), "hash rendering must not recreate containers")
                    recreate(*sorted(ENV_UNITS))
                    new_labels, new_ids = containers()
                    self.assertEqual(new_labels, after, "recreated containers must match the newly resolved hashes")
                    self.assertEqual({unit for unit in UNITS if original_ids[unit] != new_ids[unit]}, ENV_UNITS)
            finally:
                # Only this uniquely named temporary project; no volumes or images are removed.
                with fixture_diagnostics("cleanup", project, directory):
                    stack.compose("down", overlay=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
