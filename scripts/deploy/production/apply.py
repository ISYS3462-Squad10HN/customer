#!/usr/bin/python3 -IB
"""Apply one signed service release to this production VM, or roll it back.

Runs as root behind a forced SSH command. Standard input holds one request:
"current", or "apply" with three sizes, followed by the manifest, its signature and the image.
"""
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import stat
import subprocess
import sys
from tempfile import NamedTemporaryFile, TemporaryDirectory
import time
import urllib.request

CONFIG = Path("/etc/roomscanner-production/target.json")
KEY = Path("/etc/roomscanner-production/handoff.pub")
STATE = Path("/var/lib/roomscanner-production")
PROJECT = "roomscanner-customer-deploy"
SOURCE = "https://github.com/ISYS3462-Squad10HN/customer"
PORTS = {"identity-service": 8081, "discovery-service": 8082, "commerce-service": 8083, "event-service": 8084,
         "review-service": 8085, "notification-service": 8086, "service-registry": 8761, "api-gateway": 8080,
         "web": 8080}
SHA = re.compile(r"[0-9a-f]{40}")
HEX = re.compile(r"[0-9a-f]{64}")
VERSION = re.compile(r"v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})")
UPLOAD = re.compile(rb"apply ([0-9]{1,10}) ([0-9]{1,10}) ([0-9]{1,10})\n")
RECORD = ("component", "version", "commit", "image", "digest")
MAX_REQUEST_LINE = 64
MAX_TEXT = 65536
MAX_IMAGE = 1_800_000_000
REQUEST_SECONDS = 30
UPLOAD_SECONDS = 900
# An unpacked image takes about four times its compressed size.
UNPACKED_RATIO = 4
SPARE_BYTES = 1024**3
READY_SECONDS = 180
BASELINE_SECONDS = 10
READY_DELAY = 3


def need(value, reason):
    if not value:
        raise RuntimeError(reason)


def version_key(version):
    match = VERSION.fullmatch(str(version))
    need(match, "invalid version")
    return tuple(map(int, match.groups()))


def serve(server, stream):
    with time_limit(REQUEST_SECONDS):
        request = stream.readline(MAX_REQUEST_LINE)
    upload = UPLOAD.fullmatch(request)
    if not upload and request != b"current\n":
        raise ValueError("unknown request")
    server.recover()
    if not upload:
        return json.dumps(server.current(), sort_keys=True)
    with TemporaryDirectory(prefix="incoming-", dir=server.state) as incoming:
        with time_limit(UPLOAD_SECONDS):
            manifest, archive = server.receive(stream, map(int, upload.groups()), Path(incoming))
        server.deploy(manifest, archive)
    return "applied"


@contextmanager
def time_limit(seconds):
    """A sender that goes silent must not hold this server's lock."""
    def expire(*_):
        raise RuntimeError("the request took too long to arrive")
    signal.signal(signal.SIGALRM, expire)
    signal.alarm(seconds)
    try:
        yield
    finally:
        signal.alarm(0)


class Server:
    def __init__(self, *, role, components, records, state, key, docker):
        self.role, self.components = role, components
        self.records, self.state, self.key, self.docker = records, state, key, docker
        self.journal = state / "pending.json"

    def current(self):
        return {component: {"version": self.version(component), "failed": self.failed(component)}
                for component in self.components}

    def version(self, component):
        version = json.loads((self.records / f"{component}.json").read_text())["version"]
        version_key(version)
        return version

    def failed(self, component):
        path = self.state / f"{component}.failed"
        return path.read_text().strip() if path.exists() else None

    def receive(self, stream, sizes, incoming):
        """Check the signature before reading the image that follows it."""
        manifest_size, signature_size, image_size = sizes
        manifest_file = self.save(stream, manifest_size, incoming / "manifest.json", MAX_TEXT)
        signature = self.save(stream, signature_size, incoming / "manifest.sig", MAX_TEXT)
        subprocess.run(["/usr/bin/openssl", "dgst", "-sha256", "-verify", self.key, "-signature", signature,
                        manifest_file], check=True, capture_output=True)
        manifest = json.loads(manifest_file.read_text())
        self.check(manifest)
        archive = self.save(stream, image_size, incoming / "image.tar.gz", MAX_IMAGE)
        with archive.open("rb") as image:
            need(hashlib.file_digest(image, "sha256").hexdigest() == manifest["archive"], "image checksum mismatch")
        return manifest, archive

    @staticmethod
    def save(stream, size, path, limit):
        need(0 < size <= limit, "unexpected upload size")
        need(shutil.disk_usage(path.parent).free > size * (UNPACKED_RATIO + 1) + SPARE_BYTES,
             "not enough free disk space")
        with path.open("xb") as output:
            while size and (chunk := stream.read(min(size, 1024**2))):
                size -= output.write(chunk)
        need(size == 0, "the upload was cut off")
        return path

    def check(self, manifest):
        component, version = manifest["component"], manifest["version"]
        need(manifest["schema"] == 1 and manifest["target"] == "roomscanner-production"
             and manifest["role"] == self.role and component in self.components, "release is for another target")
        need(SHA.fullmatch(manifest["commit"]) and HEX.fullmatch(manifest["archive"]), "invalid release identity")
        need(version_key(version) > version_key(self.version(component)), "release is not newer than the running one")
        need(self.failed(component) != version, "release already failed here")

    def deploy(self, manifest, archive):
        component, version = manifest["component"], manifest["version"]
        was_healthy = self.docker.ready(component, BASELINE_SECONDS)
        previous = self.docker.image(component)
        self.docker.load(archive)
        pending = {"record": {key: manifest[key] for key in RECORD}, "previous": previous, "was_healthy": was_healthy,
                   "image": self.docker.tag_release(component, manifest["commit"], version)}
        write_json(self.journal, pending)
        try:
            self.switch(pending)
        except Exception as error:
            self.roll_back(pending)
            outcome = "was rolled back" if was_healthy else "did not repair the service, which was already down"
            raise RuntimeError(f"{component} {version} {outcome}: {describe(error)}") from error
        self.finish(pending)

    def switch(self, pending):
        component = pending["record"]["component"]
        self.start(component, pending["image"], pending["record"]["version"])
        need(self.docker.ready(component, READY_SECONDS), "new version did not become healthy")

    def recover(self):
        """Settle a deployment that a restart or a failed rollback left unfinished."""
        for left_over in self.state.glob("incoming-*"):
            shutil.rmtree(left_over)
        if not self.journal.exists():
            return
        pending = json.loads(self.journal.read_text())
        component, version = pending["record"]["component"], pending["record"]["version"]
        if self.version(component) == version:
            self.finish(pending)  # Recorded means it passed its check; undoing it would make the record wrong.
            return
        try:
            running = self.docker.image(component)
        except RuntimeError:
            running = None
        if running == pending["previous"] and self.failed(component) != version:
            self.start(component, running, self.version(component))
            self.journal.unlink()
        elif running == pending["image"] and self.failed(component) != version:
            try:
                self.switch(pending)
            except (OSError, RuntimeError, subprocess.SubprocessError):
                self.roll_back(pending)
            else:
                self.finish(pending)
        else:
            self.roll_back(pending)

    def finish(self, pending):
        component = pending["record"]["component"]
        write_json(self.records / f"{component}.json", pending["record"])
        self.journal.unlink()
        (self.state / f"{component}.failed").unlink(missing_ok=True)
        try:
            self.docker.remove_old(component, {pending["previous"], pending["image"]})
        except (OSError, subprocess.SubprocessError) as error:
            print(f"old images of {component} were not removed: {describe(error)}", file=sys.stderr)

    def roll_back(self, pending):
        component = pending["record"]["component"]
        if pending["was_healthy"]:
            # Without this mark, the next check would take a working service down again.
            write_text(self.state / f"{component}.failed", pending["record"]["version"])
        try:
            self.start(component, pending["previous"], self.version(component))
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            raise RuntimeError(f"rollback not verified for {component}") from error
        # Waiting for health here again would also block the release that fixes it.
        self.journal.unlink()
        need(not pending["was_healthy"] or self.docker.ready(component, READY_SECONDS),
             f"rollback not verified for {component}")

    def start(self, component, image, version):
        overlay = self.state / f"{component}.image.json"
        write_json(overlay, {"services": {component: {
            "image": image, "labels": {"io.roomscanner.release.version": version}}}})
        self.docker.up(component, overlay)


class Docker:
    def __init__(self, env_file, compose_files):
        self.env_file, self.compose_files = env_file, compose_files

    def load(self, archive):
        run("docker", "image", "load", "--input", archive, timeout=600)

    def tag_release(self, component, commit, version):
        loaded = f"roomscanner/{component}:ci-{commit}"
        labels = self.inspect("image", loaded)["Config"]["Labels"] or {}
        need(labels.get("org.opencontainers.image.revision") == commit
             and labels.get("org.opencontainers.image.source") == SOURCE, "image was built from another commit")
        image = f"roomscanner-production/{component}:{version}"
        run("docker", "image", "tag", loaded, image)
        run("docker", "image", "rm", loaded)
        return image

    def image(self, component):
        container = self.container(component)
        image = container["Config"]["Image"]
        need(self.inspect("image", image)["Id"] == container["Image"], "running image is no longer available locally")
        return image

    def up(self, component, overlay):
        run(*self.compose(component), "-f", overlay, "up", "--detach", "--no-deps", "--no-build", "--pull", "never",
            component, timeout=180)

    def ready(self, component, seconds):
        deadline = time.monotonic() + seconds
        while not self.responds(component):
            if time.monotonic() > deadline:
                return False
            time.sleep(READY_DELAY)
        return True

    def responds(self, component):
        path = "/healthz" if component == "web" else "/actuator/health/readiness"
        try:
            container = self.container(component)
            address = next(network["IPAddress"] for network in container["NetworkSettings"]["Networks"].values()
                           if network["IPAddress"])
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            with opener.open(f"http://{address}:{PORTS[component]}{path}", timeout=4) as response:
                body = response.read(65536)
            return body == b"ok\n" if component == "web" else json.loads(body)["status"] == "UP"
        except (OSError, ValueError, KeyError, StopIteration, RuntimeError, subprocess.SubprocessError):
            return False

    def remove_old(self, component, keep):
        repository = f"roomscanner-production/{component}"
        listed = run("docker", "image", "ls", "--format", "{{.Repository}}:{{.Tag}}", repository).split()
        for image in set(listed) - keep:
            run("docker", "image", "rm", image)

    def container(self, component):
        found = run(*self.compose(component), "ps", "--all", "--quiet", component).split()
        need(len(found) == 1, f"expected one container for {component}")
        return self.inspect("container", found[0])

    def compose(self, component):
        files = [part for name in self.compose_files[component] for part in ("-f", name)]
        return ["docker", "compose", "--project-name", PROJECT, "--env-file", self.env_file, *files]

    @staticmethod
    def inspect(kind, name):
        return json.loads(run("docker", kind, "inspect", name))[0]


def run(*command, timeout=60):
    # A clean environment keeps an inherited DOCKER_HOST from choosing another daemon.
    return subprocess.run(command, check=True, capture_output=True, text=True, timeout=timeout,
                          env={"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "HOME": "/nonexistent"}).stdout


def write_json(path, value):
    write_text(path, json.dumps(value, sort_keys=True))


def write_text(path, text):
    """Replace a file so that a power loss leaves either the old or the new content."""
    with NamedTemporaryFile("w", dir=path.parent, prefix=f".{path.name}.", delete=False) as output:
        output.write(text + "\n")
        output.flush()
        os.fsync(output.fileno())
    os.replace(output.name, path)
    directory = os.open(path.parent, os.O_DIRECTORY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def describe(error):
    """Compose output can repeat configuration values, so name only the command."""
    if isinstance(error, (subprocess.CalledProcessError, subprocess.TimeoutExpired)):
        return f"{' '.join(map(str, error.cmd[:2]))} failed"
    return str(error) if isinstance(error, (RuntimeError, ValueError)) else type(error).__name__


def configured_server():
    for path in (CONFIG, KEY):
        info = path.lstat()
        need(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
             f"{path.name} must be a root-owned file that only root can change")
    target = json.loads(CONFIG.read_text())
    need(target["machine_id"] == Path("/etc/machine-id").read_text().strip(), "configuration is for another VM")
    files = target["compose_files"]
    need(files and set(files) <= set(PORTS), "invalid service list")
    return Server(role=target["role"], components=tuple(files), records=Path(target["records"]), state=STATE, key=KEY,
                  docker=Docker(target["env_file"], files))


def main():
    os.umask(0o077)
    try:
        server = configured_server()
        with (STATE / "lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            print(serve(server, sys.stdin.buffer))
    except (OSError, KeyError, TypeError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"production deployment refused: {describe(error)}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
