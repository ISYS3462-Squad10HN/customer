"""Exercise the reviewed Google overlay against a disposable local Docker project.

No RoomScanner image, credential, published port, host mount, provider request
or external network is used by the stand-in container.
"""
from contextlib import contextmanager
import json
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

import apply

ROOT = Path(__file__).resolve().parents[3]
IMAGE = "busybox:1.37.0"


def meets_minimum(version, major, minor):
    match = re.fullmatch(r"v?(\d+)\.(\d+)(?:\.\d+)?", version)
    return bool(match and tuple(map(int, match.groups())) >= (major, minor))


@contextmanager
def fixture_diagnostics(operation, project="", directory=None):
    # Only fixture commands run here; their Compose and environment files contain
    # synthetic settings. Do not change the deployment runner's private diagnostics.
    try:
        yield
    except subprocess.CalledProcessError as error:
        detail = error.stderr or "no diagnostic stderr"
        if directory is not None:
            detail = detail.replace(str(directory), "<fixture-dir>")
        if project:
            detail = detail.replace(project, "<fixture-project>")
        detail = "".join(char for char in detail if char.isprintable() or char in "\n\t")
        raise AssertionError(f"Disposable Docker fixture {operation} failed (exit {error.returncode}): "
                             f"{detail[-4000:]}") from None


class RealGoogleNetwork(unittest.TestCase):
    def test_recreate_identity_with_mail_and_google_networks(self):
        # This regression is for an isolated CI/test daemon, not either live deployment.
        self.assertFalse(apply.TARGET.parent.exists() or Path("/etc/roomscanner-production").exists(),
                         "refusing a RoomScanner deployment guest")
        with fixture_diagnostics("preflight"):
            engine, api = apply.run(*apply.DOCKER, "version",
                                    "--format", "{{.Server.Version}} {{.Server.APIVersion}}").split()
            compose = apply.run(*apply.DOCKER, "compose", "version", "--short")
            print(f"Disposable Docker engine={engine} API={api} Compose={compose}", flush=True)
            self.assertTrue(meets_minimum(api, 1, 49) and meets_minimum(compose, 2, 36),
                            "Google fixture requires Docker Engine API 1.49+ and Compose 2.36+")
            apply.run(*apply.DOCKER, "image", "inspect", IMAGE)
        project = f"rs-google-net-test-{uuid4().hex[:12]}"
        with TemporaryDirectory() as temporary, patch.object(apply, "PROJECT", project):
            directory = Path(temporary)
            env = directory / ".env"
            env.write_text("TESTING_GOOGLE_BRIDGE_SUBNET=10.42.0.0/29\n"
                           "TESTING_GOOGLE_IDENTITY_IP=10.42.0.2\n"
                           "TESTING_GOOGLE_ADAPTER_IP=10.42.0.1\n")
            base = directory / "fixture.yml"
            base.write_text(f"""services:
  identity-service:
    image: {IMAGE}
    command: ["sleep", "300"]
    cap_drop: [ALL]
    security_opt: ["no-new-privileges:true"]
    read_only: true
    mem_limit: 64m
    pids_limit: 16
    environment:
      roomscanner.identity.sso.enabled: "false"
    networks:
      app:
        interface_name: eth0
      data:
        interface_name: eth1
      cache-identity:
        interface_name: eth2
      rs508-mail:
        interface_name: eth3
networks:
  app:
    internal: true
  data:
    internal: true
  cache-identity:
    internal: true
  rs508-mail:
    internal: true
""")
            google = directory / apply.GOOGLE_COMPOSE
            shutil.copyfile(ROOT / "infra/testing-cd" / apply.GOOGLE_COMPOSE, google)

            def fixture_stack(enabled):
                stack = apply.Stack(directory, directory)
                stack.google_oauth = enabled
                stack.cmd = (*apply.DOCKER, "compose", "--project-name", project,
                             "--project-directory", str(directory), "--env-file", str(env), "-f", str(base))
                if enabled:
                    stack.cmd += ("-f", str(google))
                return stack

            def recreate(stack, previous=None):
                config = json.loads(stack.compose("config", "--format", "json"))
                apply.guard_compose(config, directory)
                apply.guard_google_oauth(config, stack.google_oauth)
                stack.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never",
                              "--force-recreate", "identity-service", timeout=90)
                identity = stack.inspect("identity-service")
                self.assertTrue(identity["State"]["Running"])
                if previous:
                    self.assertNotEqual(identity["Id"], previous)
                apply.Stack.verify_google_oauth(stack, config, identity)
                names = apply.run(*apply.DOCKER, "exec", identity["Id"], "ls", "-1", "/sys/class/net").splitlines()
                expected = {"lo", "eth0", "eth1", "eth2", "eth3"}
                if stack.google_oauth:
                    expected.add("eth4")
                self.assertEqual(set(names), expected)
                return identity["Id"]

            ordinary = fixture_stack(False)
            enabled = fixture_stack(True)
            try:
                with fixture_diagnostics("baseline recreation", project, directory):
                    previous = recreate(ordinary)
                # Exercise real container replacements, not just Compose rendering.
                for _ in range(3):
                    with fixture_diagnostics("Google recreation", project, directory):
                        previous = recreate(enabled, previous)
                with fixture_diagnostics("revert recreation", project, directory):
                    recreate(ordinary, previous)
            finally:
                # The random project is exclusively owned by this fixture.
                with fixture_diagnostics("cleanup", project, directory):
                    enabled.compose("down", "--timeout", "1", "--remove-orphans", timeout=90)


if __name__ == "__main__":
    unittest.main()
