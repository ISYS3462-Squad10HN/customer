#!/usr/bin/python3 -IB
"""Apply one attested service release to this production VM, or roll it back.

Runs as root behind a forced SSH command. Standard input holds one request: "current", or "apply" with
four sizes, followed by the signed request, its signature, the registry manifest, its GitHub attestation,
and then the image parts that the manifest lists.
"""
import base64
from contextlib import contextmanager, ExitStack
import fcntl
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import stat
import subprocess
import sys
import tarfile
from tempfile import NamedTemporaryFile, TemporaryDirectory
import time
import urllib.error
import urllib.request

CONFIG = Path("/etc/roomscanner-production/target.json")
KEY = Path("/etc/roomscanner-production/handoff.pub")
STATE = Path("/var/lib/roomscanner-production")
PROJECT = "roomscanner-customer-deploy"
SOURCE = "https://github.com/ISYS3462-Squad10HN/customer"
REPOSITORY = "ghcr.io/isys3462-squad10hn/customer-"
PORTS = {"identity-service": 8081, "discovery-service": 8082, "commerce-service": 8083, "event-service": 8084,
         "review-service": 8085, "notification-service": 8086, "service-registry": 8761, "api-gateway": 8080,
         "web": 8080}
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
VERSION = re.compile(r"v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})")
UPLOAD = re.compile(rb"apply" + rb" ([0-9]{1,10})" * 4 + rb"\n")
RECORD = ("component", "version", "commit", "image", "digest")
MAX_REQUEST_LINE = 64
MAX_TEXT = 65536
MAX_ATTESTATION = 4 * 1024**2
MAX_IMAGE = 1_800_000_000
REQUEST_SECONDS = 30
UPLOAD_SECONDS = 900
# An unpacked image takes about four times its compressed size.
UNPACKED_RATIO = 4
SPARE_BYTES = 1024**3
READY_SECONDS = 180
JOIN_SECONDS = 120
BASELINE_SECONDS = 10
RETRY_DELAY = 3


class TooSlow(Exception):
    """Not a RuntimeError, so that a health check cannot mistake it for an unhealthy service."""


class Halted(RuntimeError):
    """A rollback was not verified, so nothing may be deployed until a person clears it."""


def need(value, reason):
    if not value:
        raise RuntimeError(reason)


def version_key(version):
    match = VERSION.fullmatch(str(version))
    need(match, "invalid version")
    return tuple(map(int, match.groups()))


def valid_record(record, component):
    need(isinstance(record, dict) and set(record) == set(RECORD) and record["component"] == component
         and record["image"] == REPOSITORY + component and SHA.fullmatch(str(record["commit"]))
         and DIGEST.fullmatch(str(record["digest"])), f"invalid release record for {component}")
    version_key(record["version"])
    return record


def serve(server, stream):
    with time_limit(REQUEST_SECONDS):
        request = stream.readline(MAX_REQUEST_LINE)
    upload = UPLOAD.fullmatch(request)
    if not upload and request != b"current\n":
        raise ValueError("unknown request")
    try:
        server.recover()
    except Halted:
        if upload:
            raise
    if not upload:
        return json.dumps(server.current(), sort_keys=True)
    with TemporaryDirectory(prefix="incoming-", dir=server.state) as incoming:
        incoming = Path(incoming)
        with time_limit(UPLOAD_SECONDS):
            record, archive = server.receive(stream, map(int, upload.groups()), incoming)
        server.deploy(record, archive)
    return "applied"


@contextmanager
def time_limit(seconds):
    """A sender that goes silent must not hold this server's lock."""
    def expire(*_):
        raise TooSlow("the request took too long to arrive")
    signal.signal(signal.SIGALRM, expire)
    signal.alarm(seconds)
    try:
        yield
    finally:
        signal.alarm(0)


class Server:
    def __init__(self, *, role, components, records, state, key, docker, peers, provenance):
        self.role, self.components = role, components
        self.records, self.state, self.key = records, state, key
        self.docker, self.peers, self.provenance = docker, peers, provenance
        self.journal, self.stop, self.rehearsal = state / "pending.json", state / "halted", state / "rehearse-rollback"

    def current(self):
        services = {}
        for component in self.components:
            record = self.record(component)
            services[component] = {"version": record["version"], "commit": record["commit"],
                                   "failed": self.failed(component)}
        return {"halted": self.stop.read_text().strip() if self.stop.exists() else None, "services": services}

    def record(self, component):
        return valid_record(json.loads((self.records / f"{component}.json").read_text()), component)

    def failed(self, component):
        path = self.state / f"{component}.failed"
        return path.read_text().strip() if path.exists() else None

    def receive(self, stream, sizes, incoming):
        """Check each part before reading the next one, so that nothing unproven reaches Docker."""
        request_size, signature_size, manifest_size, attestation_size = sizes
        request_file = save(stream, request_size, incoming / "request.json", MAX_TEXT)
        signature = save(stream, signature_size, incoming / "request.sig", MAX_TEXT)
        subprocess.run(["/usr/bin/openssl", "dgst", "-sha256", "-verify", self.key, "-signature", signature,
                        request_file], check=True, capture_output=True)
        record = self.accept(json.loads(request_file.read_text()))
        self.provenance.check_settings(record, incoming)
        self.prove_running(record["component"])
        manifest = save(stream, manifest_size, incoming / "manifest", MAX_TEXT)
        attestation = save(stream, attestation_size, incoming / "attestation", MAX_ATTESTATION)
        need(digest_of(manifest.read_bytes()) == record["digest"], "the manifest is not the released digest")
        self.provenance.verify(record, (manifest, attestation))
        return record, save_image(stream, manifest.read_bytes(), record, incoming / "image.tar")

    def accept(self, request):
        need(request["schema"] == 2 and request["target"] == "roomscanner-production"
             and request["role"] == self.role and request["component"] in self.components,
             "release is for another target")
        component, version = request["component"], request["version"]
        record = valid_record({key: value for key, value in request.items()
                               if key not in ("schema", "target", "role")}, component)
        need(version_key(version) > version_key(self.record(component)["version"]),
             "release is not newer than the running one")
        need(self.failed(component) != version, "release already failed here")
        return record

    def deploy(self, record, archive):
        component, version = record["component"], record["version"]
        need(self.peers.reachable(component), f"a service that {component} depends on is not available")
        self.docker.load(archive, record)
        self.prove_running(component)
        pending = {"record": record, "previous": self.record(component)}
        write_json(self.journal, pending)
        try:
            self.switch(record)
            if self.rehearsal.exists():
                self.rehearsal.unlink()
                raise RuntimeError("rehearsal")
        except Exception as error:
            self.roll_back(pending)
            raise RuntimeError(f"{component} {version} was rolled back: {describe(error)}") from error
        self.finish(pending)

    def prove_running(self, component):
        """A release may only replace a build that could be restored."""
        record = self.record(component)
        try:
            self.provenance.verify(record)
            # Services need a moment to register again after the registry itself was replaced.
            self.check(record, BASELINE_SECONDS, JOIN_SECONDS)
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            raise RuntimeError(f"the current build of {component} is not healthy and verified: "
                               f"{describe(error)}") from error

    def check(self, record, ready_seconds, join_seconds):
        component = record["component"]
        need(self.docker.ready(component, ready_seconds), "it did not become healthy")
        need(self.peers.joined(component, self.docker.container_id(component), join_seconds),
             "it did not connect to the other services")
        need(self.docker.runs(component, record), "another image is running")

    def switch(self, record):
        component = record["component"]
        overlay = self.state / f"{component}.image.json"
        write_json(overlay, {"services": {component: {
            "image": f"{record['image']}@{record['digest']}",
            "labels": {"io.roomscanner.release.version": record["version"]}}}})
        self.docker.up(component, overlay)
        self.check(record, READY_SECONDS, JOIN_SECONDS)

    def recover(self):
        """Settle a deployment that a restart left unfinished. Never retry past a failed rollback."""
        for left_over in self.state.glob("incoming-*"):
            shutil.rmtree(left_over)
        if self.stop.exists():
            raise Halted(self.stop.read_text().strip())
        if not self.journal.exists():
            return
        pending = json.loads(self.journal.read_text())
        record = pending["record"]
        component = record["component"]
        recorded = self.record(component)
        if recorded == record:
            self.finish(pending)  # Recorded means it passed its check; undoing it would make the record wrong.
        elif recorded != pending["previous"]:
            self.journal.unlink()  # A person has deployed another build since, so there is nothing left to restore.
        elif pending.get("rolling_back"):
            self.halt(pending, "it was interrupted")
        elif self.failed(component) == record["version"]:
            self.roll_back(pending)
        elif self.docker.uses(component, record):
            try:
                self.switch(record)
            except (OSError, RuntimeError, subprocess.SubprocessError):
                self.roll_back(pending)
            else:
                self.finish(pending)
        else:
            self.restore(pending)

    def finish(self, pending):
        record, component = pending["record"], pending["record"]["component"]
        write_json(self.records / f"{component}.json", record)
        self.journal.unlink()
        (self.state / f"{component}.failed").unlink(missing_ok=True)
        try:
            self.docker.remove_old(record["image"], {pending["previous"]["digest"], record["digest"]})
        except (OSError, subprocess.SubprocessError) as error:
            print(f"old images of {component} were not removed: {describe(error)}", file=sys.stderr)

    def roll_back(self, pending):
        # Without this mark, the next check would take a working service down again.
        write_text(self.state / f"{pending['record']['component']}.failed", pending["record"]["version"])
        self.restore(pending)

    def restore(self, pending):
        # Written first, so that a crash or a full disk cannot hide a rollback that did not work.
        write_json(self.journal, {**pending, "rolling_back": True})
        try:
            self.switch(pending["previous"])
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            self.halt(pending, describe(error), error)
        self.journal.unlink()

    def halt(self, pending, detail, cause=None):
        reason = f"rollback of {pending['record']['component']} was not verified: {detail}"
        write_text(self.stop, reason)
        # From here the stop file is the record. When a person deletes it, the rollback is tried again.
        write_json(self.journal, {**pending, "rolling_back": False})
        raise Halted(reason) from cause


def save(stream, size, path, limit):
    need(0 < size <= limit, "unexpected upload size")
    with path.open("xb") as output:
        while size and (chunk := stream.read(min(size, 1024**2))):
            size -= output.write(chunk)
    need(size == 0, "the upload was cut off")
    return path


def digest_of(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


class HashedPart:
    """Hashes an image part while tarfile copies it."""

    def __init__(self, stream):
        self.stream, self.hash = stream, hashlib.sha256()

    def read(self, size):
        chunk = self.stream.read(size)
        self.hash.update(chunk)
        return chunk


def save_image(stream, manifest, record, path):
    """Build the archive for Docker from the attested manifest, taking only parts whose hash it names."""
    content = json.loads(manifest)
    need(content.get("layers"), "the manifest has no layers")
    parts = {part["digest"]: part["size"] for part in (content["config"], *content["layers"])}
    need(all(DIGEST.fullmatch(digest) and type(size) is int and size > 0 for digest, size in parts.items())
         and sum(parts.values()) <= MAX_IMAGE, "the manifest lists unusable parts")
    need(shutil.disk_usage(path.parent).free > sum(parts.values()) * (UNPACKED_RATIO + 1) + SPARE_BYTES,
         "not enough free disk space")
    index = {"schemaVersion": 2, "manifests": [{
        "mediaType": content["mediaType"], "digest": record["digest"], "size": len(manifest),
        "annotations": {"io.containerd.image.name": f"{record['image']}:{record['version']}"}}]}
    with tarfile.open(path, "x") as archive:
        def add(name, size, source):
            entry = tarfile.TarInfo(name)
            entry.size = size
            archive.addfile(entry, source)
        for name, text in (("oci-layout", b'{"imageLayoutVersion": "1.0.0"}'),
                           ("index.json", json.dumps(index).encode()), (blob_name(record["digest"]), manifest)):
            add(name, len(text), HashedPart(BytesIO(text)))
        for digest, size in parts.items():
            part = HashedPart(stream)
            add(blob_name(digest), size, part)
            need("sha256:" + part.hash.hexdigest() == digest, "an image layer does not match the attested manifest")
    return path


def blob_name(digest):
    return digest.replace("sha256:", "blobs/sha256/")


class Provenance:
    """Asks the repository's own release scripts, so that both ways to deploy accept the same releases."""

    def __init__(self, source, root):
        self.source, self.root = Path(source), Path(root)

    def verify(self, record, evidence=None):
        """Check GitHub's attestation offline. New evidence is kept only after it passes."""
        # Without a local trust root, the script would fall back to an online check.
        need((self.root / "production-trust/roots.jsonl").is_file(), "the attestation trust root is missing")
        if evidence is None:
            self.check_image(self.root, record)
            return
        root = evidence[0].parent
        for folder in ("production-trust", "production-evidence"):
            (root / folder).mkdir(mode=0o700)
        names = [record["digest"].removeprefix("sha256:") + end for end in (".manifest", ".jsonl")]
        copy_private(self.root / "production-trust/roots.jsonl", root / "production-trust/roots.jsonl")
        for source, name in zip(evidence, names, strict=True):
            copy_private(source, root / "production-evidence" / name)
        self.check_image(root, record)
        for name in names:
            copy_private(root / "production-evidence" / name, self.root / "production-evidence" / name)

    def check_image(self, root, record):
        self.script("verify-image.sh", root, record["image"], record["digest"], record["commit"], tag(record))

    def check_settings(self, record, folder):
        path = folder / "record.json"
        write_json(path, record)
        self.script("deploy.sh", self.root, "--check-prerequisites", path, record["commit"], tag(record))

    def script(self, name, root, *arguments):
        run("bash", self.source / "scripts/release" / name, *arguments, timeout=90, environment={
            "ROOMSCANNER_DEPLOY_ROOT": str(root), "ROOMSCANNER_SOURCE_ROOT": str(self.source),
            "ROOMSCANNER_COMPOSE_ROOT": str(self.source)})


def tag(record):
    return f"{record['component']}/{record['version']}"


def copy_private(source, target):
    write_bytes(target, source.read_bytes())


class Peers:
    """Checks that a service can use, and is used by, the services around it."""

    def __init__(self, registry, env_file, dependencies, docker):
        self.registry, self.env_file, self.dependencies, self.docker = registry, env_file, dependencies, docker

    def reachable(self, component):
        for address in self.dependencies[component]:
            host, _, port = address.rpartition(":")
            try:
                socket.create_connection((host, int(port)), timeout=5).close()
            except OSError:
                return False
        return True

    def joined(self, component, container, seconds):
        return eventually(lambda: self.connects(component, container), seconds)

    def connects(self, component, container):
        try:
            if component == "web":
                return self.gateway_answers_through_web()
            # Restarting the registry empties it, and the gateway is the first to need it again.
            wanted = "api-gateway:" if component == "service-registry" else f"{component}:{container[:12]}:"
            return any(name.startswith(wanted) for name in self.registered())
        except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError):
            return False

    def registered(self):
        password, = re.findall(r"(?m)^REGISTRY_PASSWORD=([0-9a-f]+)$", Path(self.env_file).read_text())
        login = base64.b64encode(f"registry:{password}".encode()).decode()
        found = json.loads(fetch(urllib.request.Request(f"{self.registry}/eureka/apps", headers={
            "Accept": "application/json", "Authorization": f"Basic {login}"})))
        return [instance["instanceId"] for application in found["applications"]["application"]
                for instance in application["instance"] if instance["status"] == "UP"]

    def gateway_answers_through_web(self):
        try:
            fetch(self.docker.address("web") + "/api/")
        except urllib.error.HTTPError as error:
            return error.code < 500  # The gateway itself answered; nginx reports 502 or 504 when it cannot.
        return True


def fetch(request):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(request, timeout=4) as response:
        return response.read(4 * 1024**2)


def eventually(condition, seconds):
    deadline = time.monotonic() + seconds
    while not condition():
        if time.monotonic() > deadline:
            return False
        time.sleep(RETRY_DELAY)
    return True


class Docker:
    def __init__(self, env_file, compose_files):
        self.env_file, self.compose_files = env_file, compose_files

    def load(self, archive, record):
        run("docker", "image", "load", "--input", archive, timeout=600)
        labels = self.inspect("image", reference(record))["Config"]["Labels"] or {}
        need(labels.get("org.opencontainers.image.revision") == record["commit"]
             and labels.get("org.opencontainers.image.source") == SOURCE, "image was built from another commit")

    def runs(self, component, record):
        return self.uses(component, record) and self.container(component)["State"]["Running"]

    def uses(self, component, record):
        """Was this component's container created from exactly the recorded build?"""
        try:
            container, image = self.container(component), self.inspect("image", reference(record))
        except (RuntimeError, subprocess.SubprocessError):
            return False
        return (container["Image"] == image["Id"]
                and (image["Config"]["Labels"] or {}).get("org.opencontainers.image.revision") == record["commit"])

    def container_id(self, component):
        return self.container(component)["Id"]

    def up(self, component, overlay):
        run(*self.compose(component), "-f", overlay, "up", "--detach", "--no-deps", "--no-build", "--pull", "never",
            component, timeout=180)

    def ready(self, component, seconds):
        return eventually(lambda: self.responds(component), seconds)

    def responds(self, component):
        path = "/healthz" if component == "web" else "/actuator/health/readiness"
        try:
            body = fetch(self.address(component) + path)
            return body == b"ok\n" if component == "web" else json.loads(body)["status"] == "UP"
        except (OSError, ValueError, KeyError, StopIteration, RuntimeError, subprocess.SubprocessError):
            return False

    def address(self, component):
        networks = self.container(component)["NetworkSettings"]["Networks"].values()
        address = next(network["IPAddress"] for network in networks if network["IPAddress"])
        return f"http://{address}:{PORTS[component]}"

    def remove_old(self, repository, keep):
        listed = run("docker", "image", "ls", "--no-trunc", "--format", "{{.Digest}}", repository).split()
        for digest in set(filter(DIGEST.fullmatch, listed)) - keep:
            run("docker", "image", "rm", f"{repository}@{digest}")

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


def reference(record):
    return f"{record['image']}@{record['digest']}"


def run(*command, timeout=60, environment=None):
    # A clean environment keeps an inherited DOCKER_HOST from choosing another daemon.
    return subprocess.run(command, check=True, capture_output=True, text=True, timeout=timeout,
                          env={"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "HOME": "/nonexistent",
                               **(environment or {})}).stdout


def write_json(path, value):
    write_text(path, json.dumps(value, sort_keys=True))


def write_text(path, text):
    write_bytes(path, f"{text}\n".encode())


def write_bytes(path, data):
    """Replace a file so that a power loss leaves either the old or the new content."""
    with NamedTemporaryFile(dir=path.parent, prefix=f".{path.name}.", delete=False) as output:
        output.write(data)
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
        return f"{' '.join(Path(part).name for part in error.cmd[:2])} failed"
    return str(error) if isinstance(error, (RuntimeError, TooSlow, ValueError)) else type(error).__name__


def configured_server():
    for path in (CONFIG, KEY):
        info = path.lstat()
        need(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
             f"{path.name} must be a root-owned file that only root can change")
    target = json.loads(CONFIG.read_text())
    need(target["machine_id"] == Path("/etc/machine-id").read_text().strip(), "configuration is for another VM")
    files = target["compose_files"]
    need(files and set(files) <= set(PORTS), "invalid service list")
    need(set(target["dependencies"]) == set(files), "each service needs its list of dependencies")
    root = Path(target["root"])
    docker = Docker(root / ".env.vm", files)
    return Server(role=target["role"], components=tuple(files), records=root / "deployed", state=STATE, key=KEY,
                  docker=docker, provenance=Provenance(target["source"], root),
                  peers=Peers(target["registry"], root / ".env.vm", target["dependencies"], docker))


@contextmanager
def locked(paths):
    with ExitStack() as held:
        for path in paths:
            lock = held.enter_context(path.open("w"))
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def main():
    os.umask(0o077)
    try:
        server = configured_server()
        # deploy.sh takes the same lock for the component that it replaces.
        with locked([STATE / "lock", *(server.records / f"{name}.lock" for name in server.components)]):
            print(serve(server, sys.stdin.buffer))
    except (OSError, KeyError, TypeError, ValueError, RuntimeError, TooSlow, subprocess.SubprocessError) as error:
        print(f"production deployment refused: {describe(error)}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
