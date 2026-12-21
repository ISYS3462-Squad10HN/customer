#!/usr/bin/env python3
"""Apply authenticated, exact-main RoomScanner images to the existing VM6 test stack."""
import argparse
import base64
import fcntl
import hashlib
import json
import os
import re
import signal
import stat
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

PROJECT = "roomscanner-feature-testing"
TARGET_INTENT = "roomscanner-main-testing"
REPOSITORY = "https://github.com/ISYS3462-Squad10HN/customer"
PORTS = {"identity-service": 8081, "discovery-service": 8082, "commerce-service": 8083,
         "event-service": 8084, "notification-service": 8086, "review-service": 8085,
         "service-registry": 8761, "api-gateway": 8080, "web": 8080}
ORDER = tuple(PORTS)
HEX = re.compile(r"[0-9a-f]{64}\Z")
REV = re.compile(r"[0-9a-f]{40}\Z")
ID = re.compile(r"sha256:[0-9a-f]{64}\Z")
DOCKER = ("docker", "--host", "unix:///var/run/docker.sock")
TARGET = Path("/etc/roomscanner-testing/target.json")
KEY = Path("/etc/roomscanner-testing/handoff.pub")
MACHINE = Path("/etc/machine-id")
COMPOSE_FILES = ("compose.dev.yml", "compose.demo-memory.yml", "compose.feature.yml")
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


OPEN = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def need(ok, message):
    if not ok:
        raise RuntimeError(message)


def run(*cmd, timeout=60):
    # Avoid choosing a remote Docker daemon from inherited CI or SSH env.
    env = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "HOME": "/nonexistent", "LANG": "C.UTF-8"}
    return subprocess.run(cmd, check=True, capture_output=True, text=True, env=env,
                          timeout=timeout).stdout.strip()


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def secure(path, owner):
    info = path.lstat()
    need(stat.S_ISREG(info.st_mode) and info.st_uid == owner and not info.st_mode & 0o022,
         f"untrusted file ownership/type: {path.name}")


def root_chain(path):
    need(path.is_absolute() and path.resolve(strict=True) == path, "path not canonical")
    for directory in (path, *path.parents):
        info = directory.lstat()
        need(stat.S_ISDIR(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
             f"path not root-controlled: {directory}")


def check_target():
    for path in (TARGET, KEY, MACHINE):
        root_chain(path.parent)
        secure(path, 0)
    target = json.loads(TARGET.read_text())
    need(target["machine_id"] == MACHINE.read_text().strip(), "wrong VM machine ID")
    need(target["project"] == PROJECT, "wrong Compose project")
    source = Path(target["stack_directory"])
    need(source.name == "roomscanner-feature-test", "unexpected stack directory")
    root_chain(source)
    for name in (*COMPOSE_FILES, ".env"):
        secure(source / name, 0)
    root_chain(source / "data")
    for name in ("kafka-tls.sh", "kafka.sh", "postgres.sql"):
        secure(source / "data" / name, 0)
    root_chain(Path(target["state_directory"]).parent)
    need(not run("ip", "route", "show", "default") and
         not run("ip", "-6", "route", "show", "default"), "VM has a default route")
    return source, target


def load_bundle(path, target, source_sha):
    path = path.resolve(strict=True)
    need(path.is_dir() and path.parent == Path(target["inbox"]).resolve(strict=True),
         "bundle not in pinned inbox")
    owner = os.geteuid()
    st = path.stat()
    need(st.st_uid == owner and not st.st_mode & 0o022, "untrusted bundle directory")
    need(path.name == source_sha and REV.fullmatch(source_sha), "bad requested source SHA")
    manifest_file = path / "testing-manifest.json"
    signature = path / "testing-manifest.sig"
    for file in (manifest_file, signature):
        secure(file, owner)
        need(file.stat().st_size <= 65536, "oversized manifest or signature")
    run("openssl", "dgst", "-sha256", "-verify", str(KEY), "-signature", str(signature),
        str(manifest_file))
    bundle = json.loads(manifest_file.read_text())
    revision, base = bundle.get("revision", ""), bundle.get("base_revision", "")
    need(bundle.get("repository") == REPOSITORY and bundle.get("ref") == "refs/heads/main" and
         bundle.get("target") == TARGET_INTENT and bundle.get("schema") == 1, "wrong bundle scope")
    need(REV.fullmatch(revision) and (base == "bootstrap" or REV.fullmatch(base)) and
         base != revision and path.name == revision, "invalid bundle revision")
    images = bundle.get("images")
    need(isinstance(images, dict) and set(images) <= set(PORTS), "invalid component set")
    candidates = {}
    for unit, spec in images.items():
        file = path / f"{unit}.tar.gz"
        secure(file, owner)
        need(HEX.fullmatch(spec.get("sha256", "")) and spec["sha256"] == sha(file) and
             ID.fullmatch(spec.get("id", "")), f"checksum or image-id mismatch: {unit}")
        source = spec.get("source_revision", "")
        need(REV.fullmatch(source), f"invalid component source revision: {unit}")
        tag = f"roomscanner/{unit}:ci-{source}"
        check_archive(file, unit, tag, source, spec["id"])
        candidates[unit] = (file, tag, spec["id"], source)
    return revision, base, candidates


def check_archive(path, unit, tag, revision, expected):
    metadata = config_bytes = None
    digest = expected[7:]
    candidates = {f"blobs/sha256/{digest}", f"{digest}.json"}
    config_name = None
    with tarfile.open(path, "r|gz") as archive:
        for member in archive:
            if member.name == "manifest.json":
                need(metadata is None and member.isfile() and member.size < 65536,
                     "invalid Docker manifest")
                metadata = json.load(archive.extractfile(member))
            elif member.name in candidates:
                need(config_bytes is None and member.isfile() and member.size < 1024 * 1024,
                     "invalid Docker config member")
                config_name = member.name
                config_bytes = archive.extractfile(member).read()
    need(isinstance(metadata, list) and len(metadata) == 1 and
         metadata[0].get("RepoTags") == [tag], f"non-canonical archive tag: {unit}")
    need(config_bytes and metadata[0].get("Config") == config_name and
         hashlib.sha256(config_bytes).hexdigest() == digest, f"archive config ID mismatch: {unit}")
    labels = json.loads(config_bytes).get("config", {}).get("Labels") or {}
    need(labels.get("org.opencontainers.image.revision") == revision and
         labels.get("org.opencontainers.image.source") == REPOSITORY,
         f"archive provenance mismatch: {unit}")


def verify_testing_fixture_once():
    """Exercise the browser route, not a container health endpoint or Vite mock."""
    url = ("http://127.0.0.1:3000/api/providers/search?"
           "city=Tokyo&country=JP&cityCode=JP-TYO&providerName=Bay")
    with OPEN.open(url, timeout=8) as response:
        result = json.loads(response.read(256 * 1024))
        need(response.status == 200 and isinstance(result, dict) and
             any(isinstance(item, dict) and item.get("providerName") == "Tokyo Bay Hotel"
                 and item.get("providerId") == "01a1f640-bc00-7cf6-bcad-121d5cd73070"
                 for item in (result.get("items") or [])),
             "Testing browser route did not return the expected Tokyo Bay fixture")


def verify_testing_fixture():
    # Registry/load-balancer caches may still point at the previous container.
    for attempt in range(6):
        try:
            verify_testing_fixture_once()
            return
        except (OSError, ValueError, RuntimeError):
            if attempt == 5:
                raise
            time.sleep(2)


def browser_search_status():
    """Classify search separately; the stock health deployment has no #229 route."""
    url = ("http://127.0.0.1:3000/api/providers/search?"
           "city=Tokyo&country=JP&cityCode=JP-TYO")
    try:
        with OPEN.open(url, timeout=5) as response:
            if response.status != 200:
                return f"unverified search HTTP {response.status}"
            result = json.loads(response.read(256 * 1024))
            if (isinstance(result, dict) and isinstance(result.get("items"), list) and
                    isinstance(result.get("hasMore"), bool)):
                return "search API responded; fixture correctness and Trips not verified"
            return "unverified search response shape"
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return "BLOCKED #229: public Search route unavailable (404)"
        if error.code == 503:
            try:
                if json.loads(error.read(256 * 1024)).get("code") == "SEARCH_UNAVAILABLE":
                    return "Search route returned expected typed unavailable; no Catalogue verified"
            except (ValueError, AttributeError, OSError):
                pass
        return f"unverified search HTTP {error.code}"
    except (OSError, ValueError):
        return "unverified search response"


def atomic_json(path, value):
    with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, delete=False) as fd:
        temp = Path(fd.name)
        json.dump(value, fd, sort_keys=True)
        fd.write("\n")
        fd.flush()
        os.fsync(fd.fileno())
    temp.replace(path)
    fd = os.open(path.parent, os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def guard_compose(config, directory):
    allowed_ports = {"web": {("3000", 8080)}, "api-gateway": {("8080", 8080)},
                     "service-registry": {("8761", 8761)}}
    binds = {
        "kafka-tls": {("data", "/bootstrap", True), (".kafka-tls", "/tls", False)},
        "kafka-init": {("data", "/bootstrap", True), (".kafka-tls/ca", "/tls", True)},
        "kafka": {(".kafka-tls/broker", "/etc/kafka/tls/broker", True),
                  (".kafka-tls/ca", "/etc/kafka/tls/ca", True)},
        "postgres": {("data/postgres.sql", "/docker-entrypoint-initdb.d/010-service-databases.sql", True)},
    }
    static_volumes = {"postgres": ("postgres-data", "/var/lib/postgresql/data"),
                      "kafka": ("kafka-data", "/var/lib/kafka/data")}
    for name in PORTS:
        if name not in ("web", "api-gateway", "service-registry"):
            binds[name] = {(".kafka-tls/ca", "/etc/roomscanner/kafka-tls", True)}
            cache = "redis-" + name.removesuffix("-service")
            static_volumes[cache] = (cache + "-data", "/data")
    for name, service in config["services"].items():
        denied = ("network_mode", "privileged", "devices", "device_cgroup_rules", "volumes_from",
                  "pid", "ipc", "uts", "userns_mode", "cap_add", "post_start", "pre_stop", "runtime",
                  "sysctls", "group_add", "provider", "develop", "configs", "secrets", "gpus")
        need(not any(service.get(key) for key in denied), f"unsafe Compose option: {name}")
        need(set(service.get("security_opt", [])) <= {"no-new-privileges:true"},
             f"unsafe security profile: {name}")
        for port in service.get("ports", []):
            need(port.get("host_ip") == "127.0.0.1" and port.get("protocol", "tcp") == "tcp"
                 and (str(port.get("published")), port.get("target")) in allowed_ports.get(name, ()),
                 f"unexpected exposure in test service: {name}")
        for volume in service.get("volumes", []):
            source, target = volume["source"], volume["target"]
            if volume["type"] == "bind":
                paths = {(str(directory / rel), dest, readonly)
                         for rel, dest, readonly in binds.get(name, ())}
                need((source, target, bool(volume.get("read_only"))) in paths and
                     Path(source).resolve(strict=True) == Path(source),
                     f"unexpected host mount: {name} -> {target}")
            else:
                need(volume["type"] == "volume" and (source, target) == static_volumes.get(name),
                     f"unexpected volume: {name} -> {target}")
    for key, network in config.get("networks", {}).items():
        need(not network.get("external") and not network.get("driver_opts") and
             network.get("driver", "bridge") == "bridge" and
             network.get("name") == f"{PROJECT}_{key}", f"untrusted network: {key}")
    for key, volume in config.get("volumes", {}).items():
        need(not volume.get("external") and not volume.get("driver_opts") and
             volume.get("driver", "local") == "local" and
             volume.get("name") == f"{PROJECT}_{key}", f"untrusted volume: {key}")


class Stack:
    def __init__(self, directory, state_dir):
        self.directory = directory
        self.cmd = (*DOCKER, "compose", "--project-name", PROJECT, "--project-directory",
                    str(directory), "--env-file", str(directory / ".env"))
        for file in COMPOSE_FILES:
            self.cmd += ("-f", str(directory / file))
        self.overlay = state_dir / "images.json"

    def compose(self, *args, overlay=False, timeout=60):
        cmd = self.cmd + (("-f", str(self.overlay)) if overlay else ())
        return run(*cmd, *args, timeout=timeout)

    def config(self):
        config = json.loads(self.compose("config", "--format", "json"))
        need(config.get("name") == PROJECT and set(config["services"]) == set(PORTS) | {
                 "postgres", "kafka", "kafka-init", "kafka-tls", *(
                     "redis-" + p.removesuffix("-service") for p in PORTS if p.endswith("-service")
                     and p != "service-registry")},
             "unexpected Compose configuration")
        guard_compose(config, self.directory)
        return config

    def inspect(self, unit):
        ids = self.compose("ps", "--all", "--quiet", unit).splitlines()
        need(len(ids) == 1 and re.fullmatch(r"[0-9a-f]{12,64}", ids[0]),
             f"expected one test container: {unit}")
        data = json.loads(run(*DOCKER, "container", "inspect", ids[0]))[0]
        labels = data["Config"]["Labels"]
        need(labels.get("com.docker.compose.project") == PROJECT and
             labels.get("com.docker.compose.service") == unit, f"wrong existing container: {unit}")
        need(ID.fullmatch(data["Image"]), f"unexpected running image id: {unit}")
        return data

    def assert_data_services(self, config):
        for unit in set(config["services"]) - set(PORTS):
            info = self.inspect(unit)
            state = info["State"]
            if unit in ("kafka-tls", "kafka-init"):
                need(state["Status"] == "exited" and state["ExitCode"] == 0,
                     f"bootstrap did not complete: {unit}")
            else:
                need(state["Running"] and not state["OOMKilled"] and
                     state.get("Health", {}).get("Status", "healthy") == "healthy",
                     f"test data service unhealthy: {unit}")

    def address(self, unit):
        network = self.inspect(unit)["NetworkSettings"]["Networks"][f"{PROJECT}_app"]
        address = network["IPAddress"]
        need(re.fullmatch(r"[0-9.]+", address), f"missing private app IP: {unit}")
        return address

    def verify(self, expected, config):
        deadline = time.monotonic() + 150
        while True:
            try:
                self.assert_data_services(config)
                for unit, image in expected.items():
                    data = self.inspect(unit)
                    st = data["State"]
                    need(data["Image"] == image and st["Running"] and not st["OOMKilled"] and
                         data["RestartCount"] == 0, f"unexpected runtime state: {unit}")
                for unit, port in PORTS.items():
                    if unit in ("web", "api-gateway", "service-registry"):
                        continue
                    address = self.address(unit)
                    with OPEN.open(f"http://{address}:{port}/actuator/health/readiness",
                                   timeout=4) as response:
                        need(json.load(response).get("status") == "UP", f"readiness failed: {unit}")
                get = lambda path: OPEN.open(path, timeout=4)
                with get("http://127.0.0.1:3000/healthz") as response:
                    need(response.read() == b"ok\n", "web health failed")
                with get("http://127.0.0.1:3000/") as response:
                    need(b"RoomScanner" in response.read(128 * 1024), "not the RoomScanner frontend")
                with get("http://127.0.0.1:8080/actuator/health/readiness") as response:
                    need(json.load(response).get("status") == "UP", "gateway not ready")
                env = config["services"]["service-registry"]["environment"]
                user = env.get("REGISTRY_USER", "registry")
                credential = base64.b64encode(f"{user}:{env['REGISTRY_PASSWORD']}".encode()).decode()
                registry = self.address("service-registry")
                for unit in (name for name in PORTS if name not in ("web", "service-registry")):
                    request = urllib.request.Request(f"http://{registry}:8761/eureka/apps/{unit.upper()}",
                        headers={"Accept": "application/xml", "Authorization": "Basic " + credential})
                    with OPEN.open(request, timeout=4) as response:
                        document = ET.fromstring(response.read(128 * 1024))
                        need("UP" in {node.text for node in document.findall("./instance/status")},
                             f"registry has no ready instance: {unit}")
                return
            except (OSError, ValueError, RuntimeError, subprocess.SubprocessError, ET.ParseError):
                if time.monotonic() >= deadline:
                    raise
                time.sleep(2)

    def use_images(self, images, changed):
        services = {}
        for unit, image in images.items():
            need(ID.fullmatch(image), "invalid persisted image id")
            tag = f"roomscanner/{unit}:testing-{image[7:]}"
            run(*DOCKER, "image", "tag", image, tag)
            services[unit] = {"image": tag, "pull_policy": "never"}
        atomic_json(self.overlay, {"services": services})
        for unit in ORDER:
            if unit in changed:
                self.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never",
                             unit, overlay=True, timeout=90)


def transact(stack, state_file, journal_file, revision, base, candidates, config):
    state = json.loads(state_file.read_text()) if state_file.exists() else None
    if journal_file.exists():
        journal = json.loads(journal_file.read_text())
        if state and state["revision"] == journal["next_revision"]:
            stack.verify(state["images"], config)
        else:
            stack.use_images(journal["previous"], journal["changed"])
            stack.verify(journal["previous"], config)
        journal_file.unlink()
    if state and state["revision"] == revision:
        need(all(state["images"].get(unit) == image for unit, (_, _, image, _) in candidates.items()),
             "replayed revision has conflicting image IDs")
        stack.verify(state["images"], config)
        return []
    need((state and state["revision"] == base) or (not state and base == "bootstrap"
         and set(candidates) == set(PORTS)), "stale or incomplete deployment base")
    previous = {unit: stack.inspect(unit)["Image"] for unit in PORTS}
    need(not state or previous == state["images"], "runtime drift since last known good")
    stack.verify(previous, config)
    for unit, (archive, tag, expected, source) in candidates.items():
        if previous[unit] != expected:
            run(*DOCKER, "image", "load", "-i", str(archive), timeout=1800)
        meta = json.loads(run(*DOCKER, "image", "inspect", expected if previous[unit] == expected
                              else tag))[0]
        labels = meta["Config"]["Labels"] or {}
        need(meta["Id"] == expected and labels.get("org.opencontainers.image.revision") == source
             and labels.get("org.opencontainers.image.source") == REPOSITORY,
             f"provenance or image-id mismatch: {unit}")
    next_images = previous | {unit: image for unit, (_, _, image, _) in candidates.items()}
    source_revisions = (state or {}).get("source_revisions", {}) | {
        unit: source for unit, (_, _, _, source) in candidates.items()}
    changed = [unit for unit in ORDER if next_images[unit] != previous[unit]]
    atomic_json(journal_file, {"previous": previous, "changed": changed,
                              "next_revision": revision})
    try:
        if changed:
            stack.use_images(next_images, changed)
        stack.verify(next_images, config)
        if "discovery-service" in candidates:
            verify_testing_fixture()
        atomic_json(state_file, {"revision": revision, "images": next_images,
                                 "source_revisions": source_revisions})
    except BaseException:
        committed = (state_file.exists() and
                     json.loads(state_file.read_text())["revision"] == revision)
        if not committed:
            try:
                stack.use_images(previous, changed)
                stack.verify(previous, config)
                journal_file.unlink()
            except Exception as rollback:
                raise RuntimeError("rollback not verified: journal retained for recovery") from rollback
        raise
    journal_file.unlink()
    return changed


def current_revision(stack, state_file, journal_file):
    need(not journal_file.exists(), "pending deployment: replay its retained signed bundle to recover")
    if not state_file.exists():
        return "bootstrap"
    state = json.loads(state_file.read_text())
    need(REV.fullmatch(state.get("revision", "")) and set(state["images"]) == set(PORTS),
         "invalid accepted deployment state")
    for unit, image in state["images"].items():
        data = stack.inspect(unit)
        need(data["Image"] == image and data["State"]["Running"] and
             not data["State"]["OOMKilled"], f"runtime drift: {unit}")
    return state["revision"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--current", action="store_true")
    parser.add_argument("--source-sha")
    parser.add_argument("--bundle", type=Path)
    args = parser.parse_args()
    if args.current and (args.source_sha or args.bundle) or not args.current and not (
            args.source_sha and args.bundle and args.bundle.is_absolute()):
        parser.error("use --current or --source-sha FULL_SHA --bundle /absolute/path")
    os.umask(0o077)
    stack_dir, target = check_target()
    state_dir = Path(target["state_directory"])
    need(state_dir.resolve(strict=True) == state_dir, "deployment state path not canonical")
    stack = Stack(stack_dir, state_dir)
    info = state_dir.lstat()
    need(stat.S_ISDIR(info.st_mode) and info.st_uid == os.geteuid() and not info.st_mode & 0o077,
         "deployment state directory not private")
    state_file, journal_file = state_dir / "active.json", state_dir / "pending.json"
    lock_path = state_dir / "lock"
    secure(lock_path, os.geteuid())
    with lock_path.open("r" if args.current else "a") as lock:
        fcntl.flock(lock, (fcntl.LOCK_SH if args.current else fcntl.LOCK_EX) | fcntl.LOCK_NB)
        if args.current:
            stack.config()
            print(current_revision(stack, state_file, journal_file))
            return
        revision, base, images = load_bundle(args.bundle, target, args.source_sha)
        updated = transact(stack, state_file, journal_file, revision, base, images, stack.config())
    print(f"Testing infrastructure readiness and runtime image IDs verified for {revision}.")
    print(json.dumps({"archives_received": len(images),
                      "archive_bytes_received": sum(path.stat().st_size for path, _, _, _ in images.values()),
                      "updated_containers": updated, "revision": revision}, sort_keys=True))
    print(f"Feature acceptance: {browser_search_status()}. No Search-to-Trips claim.")


def interrupted(*_args):
    raise RuntimeError("deployment interrupted")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrupted)
    try:
        main()
    except (OSError, KeyError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"Testing deployment failed: {error}", file=sys.stderr)
        sys.exit(1)
