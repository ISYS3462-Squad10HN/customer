#!/usr/bin/python3 -IB
"""Apply one attested service release to this production VM, or roll it back.

Runs as root behind a forced SSH command. Standard input holds one request: "current", or "apply" with
five sizes, followed by the signed request, its signature, the registry manifest, its GitHub attestation, the
signed approval from GitHub, and then the image parts that the manifest lists.
"""
import base64
from contextlib import contextmanager, ExitStack
from datetime import datetime, timedelta, timezone
import fcntl
import hashlib
import ipaddress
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
SLUG = SOURCE.partition("github.com/")[2]
APPROVAL_WORKFLOW = f"{SLUG}/.github/workflows/production-approval.yml"
APPROVAL_TYPE = "https://github.com/ISYS3462-Squad10HN/customer/production-approval/v1"
REPOSITORY = "ghcr.io/isys3462-squad10hn/customer-"
PORTS = {"identity-service": 8081, "discovery-service": 8082, "commerce-service": 8083, "event-service": 8084,
         "review-service": 8085, "notification-service": 8086, "service-registry": 8761, "api-gateway": 8080,
         "web": 8080}
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
VERSION = re.compile(r"v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})")
UPLOAD = re.compile(rb"apply" + rb" ([0-9]{1,10})" * 5 + rb"\n")
RECORD = ("component", "version", "commit", "image", "digest")
MAX_REQUEST_LINE = 96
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
SMOKE_SECONDS = 45
# A signed approval cannot be withdrawn, so it only counts for a short time.
MAX_APPROVAL_AGE = timedelta(days=1)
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
    def __init__(self, *, role, components, records, state, key, docker, peers, provenance, smoke):
        self.role, self.components = role, components
        self.records, self.state, self.key = records, state, key
        self.docker, self.peers, self.provenance, self.smoke = docker, peers, provenance, smoke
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
        *request_sizes, manifest_size, attestation_size, approval_size = sizes
        record = self.accept(save_signed(stream, request_sizes, incoming / "request", self.key))
        manifest = save(stream, manifest_size, incoming / "manifest", MAX_TEXT)
        need(digest_of(manifest.read_bytes()) == record["digest"], "the manifest is not the released digest")
        self.provenance.check_settings(record, incoming)
        self.prove_running(record["component"])
        attestation = save(stream, attestation_size, incoming / "attestation", MAX_ATTESTATION)
        approval = save(stream, approval_size, incoming / "approval.json", MAX_ATTESTATION)
        self.provenance.verify_approval(record, manifest, approval)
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
        self.refuse_if_stopped()
        self.docker.load(archive, record)
        self.prove_running(component)
        self.refuse_if_stopped()  # The steps above take minutes, and a person may have stopped the server meanwhile.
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

    def refuse_if_stopped(self):
        if self.stop.exists():
            raise Halted(self.stop.read_text().strip())

    def prove_running(self, component):
        """A release may only replace a build that could be restored."""
        record = self.record(component)
        try:
            self.provenance.verify(record)
            # Services need a moment to register again after the registry itself was replaced.
            self.check("baseline", record, BASELINE_SECONDS, JOIN_SECONDS)
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            raise RuntimeError(f"the current build of {component} is not healthy and verified: "
                               f"{describe(error)}") from error

    def check(self, phase, record, ready_seconds, join_seconds):
        component = record["component"]
        need(self.docker.ready(component, ready_seconds), "it did not become healthy")
        container = self.docker.container_id(component)
        need(self.peers.joined(component, container, join_seconds), "it did not connect to the other services")
        need(self.docker.runs(component, record), "another image is running")
        need(self.smoke.passes(phase, record, container), f"it did not pass the {phase} smoke test")
        need(self.docker.runs(component, record) and self.docker.container_id(component) == container,
             "it changed during the smoke test")

    def switch(self, record, phase="forward"):
        component = record["component"]
        overlay = self.state / f"{component}.image.json"
        write_json(overlay, {"services": {component: {
            "image": f"{record['image']}@{record['digest']}",
            "labels": {"io.roomscanner.release.version": record["version"]}}}})
        self.docker.up(component, overlay)
        self.check(phase, record, READY_SECONDS, JOIN_SECONDS)

    def recover(self):
        """Settle a deployment that a restart left unfinished. Never retry past a failed rollback."""
        for left_over in self.state.glob("incoming-*"):
            shutil.rmtree(left_over)
        self.refuse_if_stopped()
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
            self.switch(pending["previous"], "rollback")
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


def save_signed(stream, sizes, path, key):
    content = save(stream, sizes[0], path.with_suffix(".json"), MAX_TEXT)
    signature = save(stream, sizes[1], path.with_suffix(".sig"), MAX_TEXT)
    subprocess.run(["/usr/bin/openssl", "dgst", "-sha256", "-verify", key, "-signature", signature, content],
                   check=True, capture_output=True)
    return json.loads(content.read_text())


def valid_run(run):
    return (isinstance(run, dict) and set(run) == {"id", "attempt"}
            and all(type(value) is int and value > 0 for value in run.values()))


def utc_time(text, source):
    try:
        return datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    except (TypeError, ValueError):
        raise RuntimeError(f"{source} has no valid date") from None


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
         and content["config"]["size"] <= MAX_TEXT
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
        config = stream.read(parts.pop(content["config"]["digest"]))
        need(digest_of(config) == content["config"]["digest"], "the image config does not match the attested manifest")
        check_image_config(json.loads(config).get("config") or {}, record)
        add(blob_name(content["config"]["digest"]), len(config), BytesIO(config))
        for digest, size in parts.items():
            part = HashedPart(stream)
            add(blob_name(digest), size, part)
            need("sha256:" + part.hash.hexdigest() == digest, "an image layer does not match the attested manifest")
    return path


def check_image_config(config, record):
    """Used on the received config before Docker sees the image, and again on what Docker imported."""
    labels = config.get("Labels") or {}
    command = " ".join((config.get("Entrypoint") or []) + (config.get("Cmd") or []))
    need("io.roomscanner.fixture" not in labels and "fixture" not in command.lower(), "image carries test data")
    need(labels.get("org.opencontainers.image.revision") == record["commit"]
         and labels.get("org.opencontainers.image.source") == SOURCE, "image was built from another commit")


def blob_name(digest):
    return digest.replace("sha256:", "blobs/sha256/")


class Provenance:
    """Asks the repository's own release scripts, so that both ways to deploy accept the same releases."""

    def __init__(self, source, root):
        self.source, self.root = Path(source), Path(root)

    def verify(self, record, evidence=None):
        """Check GitHub's attestation offline. New evidence is kept only after it passes."""
        # Without a local trust root, the script would fall back to an online check.
        self.trust_root()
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

    def trust_root(self):
        path = self.root / "production-trust/roots.jsonl"
        need(path.is_file(), "the attestation trust root is missing")
        return path

    def verify_approval(self, record, manifest, bundle):
        """Check offline that the approval workflow on main signed an approval of exactly this release."""
        found = json.loads(run(
            "gh", "attestation", "verify", manifest, "--bundle", bundle, "--custom-trusted-root", self.trust_root(),
            "--repo", SLUG, "--signer-workflow", APPROVAL_WORKFLOW, "--source-ref", "refs/heads/main",
            "--predicate-type", APPROVAL_TYPE, "--format", "json", "--deny-self-hosted-runners"))
        expected = {"schema": 1, "environment": "production", "compatibility": "rolling-compatible",
                    **{key: record[key] for key in ("component", "version", "commit", "digest")}}
        subject = {"name": record["image"], "digest": {"sha256": record["digest"].removeprefix("sha256:")}}
        result = found[0]["verificationResult"] if len(found) == 1 else {}
        statement = result.get("statement", {"subject": (), "predicate": {}})
        approval = statement["predicate"]
        need(subject in statement["subject"] and all(approval.get(key) == value for key, value in expected.items()),
             "nobody approved this exact release in GitHub")
        need(approval.get("approver") and approval.get("publishers")
             and approval["approver"] not in approval["publishers"]
             and valid_run(approval.get("release_run")) and valid_run(approval.get("approval_run")),
             "the release was not approved by a second person")
        # GitHub signs the run and the attempt itself. A later attempt may only repeat an old approval.
        need(approval["approval_run"]["attempt"] == 1 and result["signature"]["certificate"]["runInvocationURI"]
             == f"{SOURCE}/actions/runs/{approval['approval_run']['id']}/attempts/1",
             "the release was not approved in the run that signed it")
        approved = utc_time(approval.get("approved_at"), "the approval from GitHub")
        need(approved <= datetime.now(timezone.utc) < approved + MAX_APPROVAL_AGE,
             "the approval from GitHub is not valid now")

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


class Smoke:
    """Runs the host's reviewed release-smoke script under the same rules as deploy.sh."""

    def __init__(self, root, approved):
        self.script, self.approved = Path(root) / "production-probes/release-smoke", approved

    def passes(self, phase, record, container):
        need(self.is_reviewed(), "the smoke test script is not the reviewed one, or others can change it")
        expected = {"phase": phase, "component": record["component"], "container": container,
                    "digest": record["digest"], "scope": self.approved["scope"], "status": "passed"}
        try:
            answer = run("timeout", "--kill-after=2s", str(SMOKE_SECONDS), self.script, phase, record["component"],
                         container, record["digest"], record["commit"], record["version"], self.approved["scope"],
                         timeout=SMOKE_SECONDS + 10,
                         environment={"PATH": "/usr/local/bin:/usr/bin:/bin", "HOME": str(Path.home())})
            return json.loads(answer) == expected
        except (ValueError, subprocess.SubprocessError):
            return False

    def is_reviewed(self):
        try:
            folder, script = self.script.parent.lstat(), self.script.lstat()
            return (stat.S_ISDIR(folder.st_mode) and stat.S_ISREG(script.st_mode)
                    and folder.st_uid == script.st_uid == os.geteuid()
                    and stat.S_IMODE(folder.st_mode) == 0o700 and stat.S_IMODE(script.st_mode) in (0o500, 0o700)
                    and hashlib.sha256(self.script.read_bytes()).hexdigest() == self.approved["sha256"])
        except OSError:
            return False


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
        check_image_config(self.inspect("image", reference(record))["Config"], record)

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
        networks = self.container(component)["NetworkSettings"]["Networks"]
        if component == "identity-service":
            # The Production VM layout keeps Identity on vm-link. A private
            # OAuth or SMTP attachment is not the application readiness path.
            try:
                address = networks[f"{PROJECT}_vm-link"]["IPAddress"]
                parsed = ipaddress.IPv4Address(address)
            except (KeyError, TypeError, ValueError):
                raise RuntimeError("Identity primary vm-link has no usable IPv4 address") from None
            need(isinstance(address, str) and address == str(parsed) and
                 not (parsed.is_unspecified or parsed.is_loopback or parsed.is_multicast),
                 "Identity primary vm-link has no usable IPv4 address")
        else:
            address = next(network["IPAddress"] for network in networks.values() if network["IPAddress"])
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
    # Without its own input, a child could read the rest of the upload.
    return subprocess.run(command, check=True, capture_output=True, text=True, timeout=timeout,
                          stdin=subprocess.DEVNULL,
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
    need(set(target["smoke"]) == {"sha256", "scope"}, "the reviewed smoke test must be named")
    root = Path(target["root"])
    docker = Docker(root / ".env.vm", files)
    return Server(role=target["role"], components=tuple(files), records=root / "deployed", state=STATE, key=KEY,
                  docker=docker, smoke=Smoke(root, target["smoke"]),
                  provenance=Provenance(target["source"], root),
                  peers=Peers(target["registry"], root / ".env.vm", target["dependencies"], docker))


@contextmanager
def locked(paths):
    with ExitStack() as held:
        for path in paths:
            lock = held.enter_context(path.open("w"))
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def require_switched_on():
    # No file, variable or option can switch this on. Remove it in a reviewed change once the signed-in checks of
    # ADR-004 pass on Production.
    raise RuntimeError("automatic deployment is switched off; use the reviewed manual production path")


def main():
    os.umask(0o077)
    try:
        require_switched_on()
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
