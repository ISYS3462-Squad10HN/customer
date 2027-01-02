#!/usr/bin/env python3
"""Apply authenticated, exact-main RoomScanner images to the existing VM6 test stack."""
import argparse
import base64
import fcntl
import hashlib
import ipaddress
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
PROVIDER = "provider-fixture"
PROVIDER_LABEL = "io.roomscanner.testing.provider"
DISCOVERY = "discovery-service"
HEX = re.compile(r"[0-9a-f]{64}\Z")
REV = re.compile(r"[0-9a-f]{40}\Z")
ID = re.compile(r"sha256:[0-9a-f]{64}\Z")
DOCKER = ("docker", "--host", "unix:///var/run/docker.sock")
TARGET = Path("/etc/roomscanner-testing/target.json")
KEY = Path("/etc/roomscanner-testing/handoff.pub")
RETIRED_KEY = KEY.with_name("handoff-retired.pub")
TRUST_COMMISSIONED = KEY.with_name("handoff-retired-commissioned.json")
MAX_TRUST_RECORDS = 1024
MACHINE = Path("/etc/machine-id")
COMPOSE_FILES = ("compose.dev.yml", "compose.demo-memory.yml", "compose.feature.yml",
                 "compose.testing-ingress.yml")
ENGAGEMENT_COMPOSE = "compose.engagement.yml"
GOOGLE_COMPOSE = "compose.google-oauth.yml"
GOOGLE_NETWORK = "google-oauth"
GOOGLE_HOST = "oauth2.googleapis.com"
GMAIL_COMPOSE = "compose.gmail-smtp.yml"
GMAIL_ACTIVE_COMPOSE = "compose.gmail-smtp-active.yml"
ENGAGEMENT_ROOT = Path("/etc/roomscanner-testing/engagement")
ENGAGEMENT_ENVS = (".env.testing-engagement-gateway", ".env.testing-engagement-event",
                   ".env.testing-engagement-notification", ".env.testing-engagement-redis")
INGRESS_CONFIG = "nginx/testing.conf"
INGRESS_TARGET = "/etc/nginx/conf.d/default.conf"
# Fixed operator diagnostic only; never derived from a request or exception string.
FAILURE_STAGE = "startup"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


OPEN = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def need(ok, message):
    if not ok:
        raise RuntimeError(message)


def registry_identity(unit, data):
    # The seven clients advertise the Compose app-network IP and construct the
    # registration ID from service name, Docker HOSTNAME and server port.
    container_id = data.get("Id")
    hostname = (data.get("Config") or {}).get("Hostname")
    networks = (data.get("NetworkSettings") or {}).get("Networks") or {}
    address = (networks.get(f"{PROJECT}_app") or {}).get("IPAddress")
    need(isinstance(container_id, str) and HEX.fullmatch(container_id)
         and isinstance(hostname, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]{0,252}", hostname)
         and isinstance(address, str) and re.fullmatch(r"[0-9.]+", address),
         f"missing current registry identity: {unit}")
    return container_id, hostname, address


def run(*cmd, timeout=60):
    # Avoid choosing a remote Docker daemon from inherited CI or SSH env.
    env = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "HOME": "/nonexistent", "LANG": "C.UTF-8"}
    return subprocess.run(cmd, check=True, capture_output=True, text=True, env=env,
                          timeout=timeout).stdout.strip()


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def path_present(path):
    """Only a genuine absent entry is absent; unreadable protected state holds."""
    try:
        path.lstat()
        return True
    except FileNotFoundError:
        return False
    except OSError:
        raise RuntimeError("protected state entry cannot be inspected") from None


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


def trusted_mail_store(path, owner=0):
    """Only the root-controlled, public Testing truststore may be mounted."""
    root_chain(path.parent)
    need(path.resolve(strict=True) == path, "mail truststore path not canonical")
    secure(path, owner)
    info = path.lstat()
    need(info.st_nlink == 1 and stat.S_IMODE(info.st_mode) in (0o444, 0o644)
         and 0 < info.st_size <= 1024 * 1024, "untrusted mail truststore")


def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        need(key not in result, "duplicate protected JSON field")
        result[key] = value
    return result


def trust_policy_digest(trust):
    return hashlib.sha256(json.dumps(trust, sort_keys=True, separators=(",", ":"),
                                    allow_nan=False).encode("utf-8")).hexdigest()


def require_commissioned_trust(trust):
    """Root-owned installation attestation, never created by guest deployment code."""
    need(os.path.lexists(TRUST_COMMISSIONED), "retired trust has not been commissioned")
    root_chain(TRUST_COMMISSIONED.parent)
    secure(TRUST_COMMISSIONED, 0)
    info = TRUST_COMMISSIONED.lstat()
    need(info.st_nlink == 1 and 0 < info.st_size <= 4096, "invalid trust commissioning marker")
    with TRUST_COMMISSIONED.open("rb") as stream:
        raw = stream.read(4097)
    need(0 < len(raw) <= 4096, "invalid trust commissioning marker")
    marker = json.loads(raw, object_pairs_hook=unique_fields)
    expected = {"schema": 1, "anchor_revision": trust["anchor_revision"],
                "accepted_state_sha256": trust["accepted_state_sha256"],
                "trust_policy_sha256": trust_policy_digest(trust)}
    need(isinstance(marker, dict) and type(marker.get("schema")) is int and marker == expected,
         "trust commissioning marker differs from reviewed policy")


def trust_records(target, *, preflight=False):
    """Optional root-reviewed immutable historical authority; no signer fallback."""
    if "retired_trust" not in target:
        need(not preflight and not os.path.lexists(RETIRED_KEY) and not os.path.lexists(TRUST_COMMISSIONED),
             "retired trust configuration missing")
        return None
    trust = target["retired_trust"]
    need(isinstance(trust, dict) and set(trust) == {
        "schema", "active_key_sha256", "retired_key_sha256", "anchor_revision", "accepted_state_sha256", "records"
    } and type(trust["schema"]) is int and trust["schema"] == 1,
         "invalid retired trust configuration")
    canonical_keys = []
    for field, key in (("active_key_sha256", KEY), ("retired_key_sha256", RETIRED_KEY)):
        digest = trust[field]
        need(isinstance(digest, str) and HEX.fullmatch(digest), "invalid verification key pin")
        root_chain(key.parent)
        secure(key, 0)
        info = key.lstat()
        need(info.st_nlink == 1 and 0 < info.st_size <= 65536 and sha(key) == digest,
             "verification key differs from reviewed pin")
        canonical_keys.append(run("openssl", "pkey", "-pubin", "-in", str(key), "-pubout"))
    need(trust["active_key_sha256"] != trust["retired_key_sha256"] and all(canonical_keys)
         and canonical_keys[0] != canonical_keys[1], "verification key pins must differ")
    records = trust["records"]
    anchor, state_digest = trust["anchor_revision"], trust["accepted_state_sha256"]
    need(isinstance(records, dict) and 0 < len(records) <= MAX_TRUST_RECORDS,
         "invalid retired trust record count")
    need(isinstance(anchor, str) and REV.fullmatch(anchor) and anchor in records
         and isinstance(state_digest, str) and HEX.fullmatch(state_digest), "invalid retired trust anchor")
    for revision, record in records.items():
        need(isinstance(revision, str) and REV.fullmatch(revision) and isinstance(record, dict)
             and set(record) == {"manifest_sha256", "signature_sha256"}
             and all(isinstance(value, str) and HEX.fullmatch(value) for value in record.values()),
             "invalid retired trust record")
    if preflight:
        need(not os.path.lexists(TRUST_COMMISSIONED), "retired trust is already commissioned")
    else:
        require_commissioned_trust(trust)
    return records


def accepted_lineage(active):
    need(isinstance(active, dict), "invalid accepted deployment state")
    previous = active.get("previous")
    unchanged = active.get("unchanged", [])
    need(isinstance(unchanged, list) and (previous is not None or not unchanged),
         "invalid retained lineage")
    lineage = [active.get("revision"), *unchanged]
    if previous is not None:
        need(isinstance(previous, dict), "invalid retained previous checkpoint")
        lineage.append(previous.get("revision"))
    need(all(isinstance(revision, str) and REV.fullmatch(revision) for revision in lineage)
         and len(set(lineage)) == len(lineage), "invalid retained lineage")
    return lineage


def check_retained_bundle(inbox, revision, base, records):
    """Only callers walking the current accepted rollback lineage use this path."""
    bundle = inbox / revision
    need(bundle.is_dir() and not bundle.is_symlink(), f"missing retained bundle: {revision}")
    manifest = bundle / "testing-manifest.json"
    signature = bundle / "testing-manifest.sig"
    for path in (manifest, signature):
        secure(path, os.geteuid())
        if records is not None:
            need(path.stat().st_nlink == 1 and 0 < path.stat().st_size <= 65536,
                 "invalid retained signed pair")
    if records is not None and revision in records:
        record = records[revision]
        # Bind verification and JSON parsing to the same immutable pinned bytes.
        with manifest.open("rb") as stream:
            body = stream.read(65537)
        with signature.open("rb") as stream:
            signed = stream.read(65537)
        need(0 < len(body) <= 65536 and 0 < len(signed) <= 65536
             and hashlib.sha256(body).hexdigest() == record["manifest_sha256"]
             and hashlib.sha256(signed).hexdigest() == record["signature_sha256"],
             "retained signed pair differs from independently reviewed pin")
        with tempfile.TemporaryDirectory(prefix="testing-retained-proof-") as directory:
            exact_manifest = Path(directory) / "manifest"
            exact_signature = Path(directory) / "signature"
            exact_manifest.write_bytes(body)
            exact_signature.write_bytes(signed)
            run("openssl", "dgst", "-sha256", "-verify", str(RETIRED_KEY),
                "-signature", str(exact_signature), str(exact_manifest))
        need(sha(manifest) == record["manifest_sha256"] and sha(signature) == record["signature_sha256"],
             "retained signed pair changed during verification")
        data = json.loads(body, object_pairs_hook=unique_fields)
    else:
        # Ordinary and unlisted accepted records require only the active signer.
        # Never fall back to the retired key after a verification error.
        run("openssl", "dgst", "-sha256", "-verify", str(KEY), "-signature", str(signature), str(manifest))
        data = json.loads(manifest.read_text(), object_pairs_hook=unique_fields)
    need(data["revision"] == revision and data["target"] == TARGET_INTENT and
         data["repository"] == REPOSITORY and data["ref"] == "refs/heads/main",
         f"wrong retained manifest: {revision}")
    need(base is None or data["base_revision"] == base, f"rollback base mismatch: {revision}")
    if records is not None:
        signed_base = data.get("base_revision")
        need(type(data.get("schema")) is int and data["schema"] == 1 and
             isinstance(signed_base, str) and (signed_base == "bootstrap" or REV.fullmatch(signed_base))
             and signed_base != revision and isinstance(data.get("images"), dict),
             "invalid retained manifest schema")
    for unit in data["images"]:
        need(unit in PORTS, "unknown service")
        secure(bundle / f"{unit}.tar.gz", os.geteuid())
    return data


def verify_migrated_lineage(state_file, target, *, preflight=False, journal_file=None):
    records = trust_records(target, preflight=preflight)
    if records is None:
        return
    if preflight:
        need(journal_file is not None and not os.path.lexists(journal_file),
             "pending deployment blocks trust commissioning")
    # A transition is for settled, previously accepted records only, never bootstrap.
    secure(state_file, os.geteuid())
    with state_file.open("rb") as stream:
        state_bytes = stream.read(1024 * 1024 + 1)
    need(0 < len(state_bytes) <= 1024 * 1024, "invalid accepted deployment state size")
    active = json.loads(state_bytes, object_pairs_hook=unique_fields)
    lineage = accepted_lineage(active)
    trust = target["retired_trust"]
    anchor = trust["anchor_revision"]
    if preflight:
        need(lineage[0] == anchor, "trust commissioning must start at original accepted anchor")
    if lineage[0] == anchor:
        # Initial enrollment must preserve every previously accepted record, not
        # just whichever old pairs happen still to verify against either key.
        need(hashlib.sha256(state_bytes).hexdigest() == trust["accepted_state_sha256"]
             and set(lineage) == set(records), "initial retired trust anchor or lineage differs from reviewed pin")
    else:
        historical = [revision for revision in lineage if revision in records]
        need(lineage[0] not in records and (not historical or
             (historical[0] == anchor and lineage[-len(historical):] == historical)),
             "invalid historical continuation of accepted lineage")
    inbox = Path(target["inbox"])
    root_chain(inbox.parent)
    info = inbox.lstat()
    need(stat.S_ISDIR(info.st_mode) and info.st_uid == os.geteuid() and not info.st_mode & 0o077,
         "unsafe testing inbox")
    for revision, base in zip(lineage, [*lineage[1:], None]):
        check_retained_bundle(inbox, revision, base, records)


def check_target(*, trust_preflight=False):
    for path in (TARGET, KEY, MACHINE):
        root_chain(path.parent)
        secure(path, 0)
    need(0 < TARGET.stat().st_size <= 512 * 1024, "invalid protected target size")
    target = json.loads(TARGET.read_text(), object_pairs_hook=unique_fields)
    need(target["machine_id"] == MACHINE.read_text().strip(), "wrong VM machine ID")
    need(target["project"] == PROJECT, "wrong Compose project")
    trust_records(target, preflight=trust_preflight)
    source = Path(target["stack_directory"])
    need(source.name == "roomscanner-feature-test", "unexpected stack directory")
    root_chain(source)
    for name in (*COMPOSE_FILES, ".env"):
        secure(source / name, 0)
    if os.path.lexists(source / GOOGLE_COMPOSE):
        secure(source / GOOGLE_COMPOSE, 0)
    if os.path.lexists(source / ENGAGEMENT_COMPOSE):
        secure(source / ENGAGEMENT_COMPOSE, 0)
        root_chain(ENGAGEMENT_ROOT)
        for file in (*(source / name for name in ENGAGEMENT_ENVS),
                     *(ENGAGEMENT_ROOT / name for name in ("event.p12", "notification.p12", "ca.crt"))):
            secure(file, 0)
        for file in (*(source / name for name in ENGAGEMENT_ENVS),
                     ENGAGEMENT_ROOT / "event.p12", ENGAGEMENT_ROOT / "notification.p12"):
            need(not file.stat().st_mode & 0o007, f"private file has public permissions: {file.name}")

    root_chain(source / "data")
    for name in ("kafka-tls.sh", "kafka.sh", "postgres.sql"):
        secure(source / "data" / name, 0)
    root_chain((source / INGRESS_CONFIG).parent)
    secure(source / INGRESS_CONFIG, 0)
    root_chain(Path(target["state_directory"]).parent)
    need(not run("ip", "route", "show", "default") and
         not run("ip", "-6", "route", "show", "default"), "VM has a default route")
    return source, target


def load_bundle(path, target, source_sha):
    global FAILURE_STAGE
    FAILURE_STAGE = "bundle-validation"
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
    FAILURE_STAGE = "bundle-signature"
    trust_records(target)
    # An ordinary new bundle or journal replay always requires the active signer,
    # even when the supplied revision also appears in the historical pin set.
    run("openssl", "dgst", "-sha256", "-verify", str(KEY), "-signature", str(signature),
        str(manifest_file))
    FAILURE_STAGE = "bundle-validation"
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
        FAILURE_STAGE = "archive-checksum"
        file = path / f"{unit}.tar.gz"
        secure(file, owner)
        need(HEX.fullmatch(spec.get("sha256", "")) and spec["sha256"] == sha(file) and
             ID.fullmatch(spec.get("id", "")), f"checksum or image-id mismatch: {unit}")
        source = spec.get("source_revision", "")
        need(REV.fullmatch(source), f"invalid component source revision: {unit}")
        tag = f"roomscanner/{unit}:ci-{source}"
        FAILURE_STAGE = "archive-provenance"
        ids = check_archive(file, unit, tag, source, spec["id"])
        candidates[unit] = (file, tag, ids, source)
    return revision, base, candidates


def check_archive(path, unit, tag, revision, expected):
    metadata = config_bytes = index = None
    manifest_blobs = {}
    duplicate_blobs = set()
    seen_blobs = set()
    digest = expected[7:]
    candidates = {f"blobs/sha256/{digest}", f"{digest}.json"}
    config_name = None
    with tarfile.open(path, "r|gz") as archive:
        for member in archive:
            if member.name == "manifest.json":
                need(metadata is None and member.isfile() and member.size < 65536,
                     "invalid Docker manifest")
                metadata = json.load(archive.extractfile(member))
            elif member.name == "index.json":
                need(index is None and member.isfile() and 0 < member.size < 65536,
                     "invalid OCI image index")
                index = json.load(archive.extractfile(member))
                need(isinstance(index, dict), "invalid OCI image index")
            elif member.name in candidates:
                need(config_bytes is None and member.isfile() and member.size < 1024 * 1024,
                     "invalid Docker config member")
                config_name = member.name
                config_bytes = archive.extractfile(member).read()
            elif re.fullmatch(r"blobs/sha256/[0-9a-f]{64}", member.name):
                if member.name in seen_blobs:
                    duplicate_blobs.add(member.name)
                seen_blobs.add(member.name)
                if member.isfile() and 0 < member.size < 65536:
                    contents = archive.extractfile(member).read()
                    if contents.lstrip().startswith(b"{"):
                        need(len(manifest_blobs) < 128, "too many OCI metadata blobs")
                        manifest_blobs[member.name] = contents
    need(isinstance(metadata, list) and len(metadata) == 1 and
         metadata[0].get("RepoTags") == [tag], f"non-canonical archive tag: {unit}")
    need(config_bytes and metadata[0].get("Config") == config_name and
         hashlib.sha256(config_bytes).hexdigest() == digest, f"archive config ID mismatch: {unit}")
    labels = json.loads(config_bytes).get("config", {}).get("Labels") or {}
    need(labels.get("org.opencontainers.image.revision") == revision and
         labels.get("org.opencontainers.image.source") == REPOSITORY,
         f"archive provenance mismatch: {unit}")
    if index is None:
        return expected
    oci_media = "application/vnd.oci.image.manifest.v1+json"
    descriptors = index.get("manifests")
    need(index.get("schemaVersion") == 2 and isinstance(descriptors, list) and
         len(descriptors) == 1 and isinstance(descriptors[0], dict),
         f"ambiguous OCI manifest: {unit}")
    desc = descriptors[0]
    oci_id = desc.get("digest", "")
    need(desc.get("mediaType") == oci_media and isinstance(oci_id, str) and
         ID.fullmatch(oci_id), f"invalid OCI descriptor: {unit}")
    path = f"blobs/sha256/{oci_id[7:]}"
    body = manifest_blobs.get(path)
    need(path not in duplicate_blobs and body is not None and
         len(body) == desc.get("size") and hashlib.sha256(body).hexdigest() == oci_id[7:],
         f"archive OCI manifest digest mismatch: {unit}")
    manifest = json.loads(body)
    conf = manifest.get("config", {})
    layers = manifest.get("layers")
    need(manifest.get("schemaVersion") == 2 and
         manifest.get("mediaType", oci_media) == oci_media and
         conf.get("digest") == expected and conf.get("size") == len(config_bytes) and
         isinstance(layers, list) and all(isinstance(x, dict) and
         isinstance(x.get("digest"), str) and ID.fullmatch(x["digest"]) for x in layers) and
         metadata[0].get("Layers") == [f"blobs/sha256/{x['digest'][7:]}" for x in layers],
         f"archive OCI manifest does not bind the verified config and layers: {unit}")
    return (expected, oci_id)


def verify_testing_fixture_once(provider=False, *, timeout=8):
    """Exercise the browser route, not a container health endpoint or Vite mock."""
    url = ("http://127.0.0.1:3000/api/providers/search?"
           "city=Tokyo&country=JP&cityCode=JP-TYO&providerName=Bay")
    with OPEN.open(url, timeout=timeout) as response:
        result = json.loads(response.read(256 * 1024))
        need(response.status == 200 and isinstance(result, dict) and
             any(isinstance(item, dict) and item.get("providerName") == "Tokyo Bay Hotel"
                 and item.get("providerId") == "01a1f640-bc00-7cf6-bcad-121d5cd73070"
                 for item in (result.get("items") or [])),
             "Testing browser route did not return the expected Tokyo Bay fixture")
    if provider:
        url = ("http://127.0.0.1:3000/api/providers/01a1f640-bc00-7cf6-bcad-121d5cd73070/rooms"
               "?cityCode=JP-TYO&roomQuantity=1")
        with OPEN.open(url, timeout=timeout) as response:
            result = json.loads(response.read(256 * 1024))
            need(response.status == 200 and isinstance(result, dict) and
                 result.get("providerName") == "Tokyo Bay Hotel" and
                 isinstance(result.get("rooms"), list) and
                 any(isinstance(room, dict) and room.get("roomId") for room in result["rooms"]),
                 "Testing gateway did not return Tokyo Bay rooms")


FIXTURE_CHECK_SECONDS = 90


def verify_testing_fixture(provider=False):
    # A single success can precede a stale registry refresh. Require a second
    # successful browser response after the observed 13-second recovery gap.
    deadline = time.monotonic() + FIXTURE_CHECK_SECONDS
    previous_success = False
    while (remaining := deadline - time.monotonic()) > 0:
        try:
            def expired(signum, frame):
                raise TimeoutError("Testing fixture deadline exceeded")

            previous_handler = signal.signal(signal.SIGALRM, expired)
            try:
                signal.setitimer(signal.ITIMER_REAL, remaining)
                verify_testing_fixture_once(provider=provider, timeout=min(8, remaining))
            finally:
                signal.setitimer(signal.ITIMER_REAL, 0)
                signal.signal(signal.SIGALRM, previous_handler)
        except (OSError, ValueError, RuntimeError):
            previous_success = False
            delay = 2
        else:
            if previous_success and time.monotonic() <= deadline:
                return
            previous_success = True
            delay = 15
        time.sleep(min(delay, max(0, deadline - time.monotonic())))
    raise RuntimeError(f"Testing browser route did not stabilize within {FIXTURE_CHECK_SECONDS} seconds")


def accepted_image(actual, expected):
    return actual == expected if isinstance(expected, str) else actual in expected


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
    allowed_ports = {"nginx": {("3000", 8080)}, "service-registry": {("8761", 8761)}}
    binds = {
        "kafka-tls": {("data", "/bootstrap", True), (".kafka-tls", "/tls", False)},
        "kafka-init": {("data", "/bootstrap", True), (".kafka-tls/ca", "/tls", True)},
        "kafka": {(".kafka-tls/broker", "/etc/kafka/tls/broker", True),
                  (".kafka-tls/ca", "/etc/kafka/tls/ca", True)},
        "postgres": {("data/postgres.sql", "/docker-entrypoint-initdb.d/010-service-databases.sql", True)},
        "nginx": {(INGRESS_CONFIG, INGRESS_TARGET, True)},
    }
    static_volumes = {"postgres": ("postgres-data", "/var/lib/postgresql/data"),
                      "kafka": ("kafka-data", "/var/lib/kafka/data")}
    for name in PORTS:
        if name not in ("web", "api-gateway", "service-registry"):
            binds[name] = {(".kafka-tls/ca", "/etc/roomscanner/kafka-tls", True)}
            cache = "redis-" + name.removesuffix("-service")
            static_volumes[cache] = (cache + "-data", "/data")
    binds["identity-service"].add(("data/rs508-mail-ca.p12", "/etc/roomscanner/mail/ca.p12", True))
    private_network = config.get("networks", {}).get("engagement-private")
    if private_network is not None:
        need(private_network.get("internal") is True, "engagement network must be internal")
        peers = {name for name, service in config["services"].items()
                 if "engagement-private" in (service.get("networks") or {})}
        need(peers == {"event-service", "notification-service"}, "unexpected engagement network peers")
        for name, key in (("event-service", "event.p12"), ("notification-service", "notification.p12")):
            binds[name].update({(str(ENGAGEMENT_ROOT / key), "/run/roomscanner/engagement/workload.p12", True),
                                (str(ENGAGEMENT_ROOT / "ca.crt"), "/run/roomscanner/engagement/ca.crt", True)})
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
                if target == "/etc/roomscanner/mail/ca.p12":
                    trusted_mail_store(Path(source))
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


def guard_google_oauth(config, enabled):
    """The optional installed overlay is the only approved Google path on Testing."""
    services = config["services"]
    identity = services.get("identity-service", {})
    network = config.get("networks", {}).get(GOOGLE_NETWORK)
    members = {name for name, service in services.items()
               if GOOGLE_NETWORK in (service.get("networks") or {})}
    mappings = []
    for name, service in services.items():
        for entry in service.get("extra_hosts", []) or []:
            host, sep, address = entry.partition("=")
            if host.rstrip(".").lower() == GOOGLE_HOST:
                mappings.append((name, host, sep, address))
    if not enabled:
        need(network is None and not members and not mappings, "unexpected Google OAuth path")
        environment = identity.get("environment", {}) or {}
        need(all(str(environment.get(key, "false")).lower() == "false"
                 for key in ("roomscanner.identity.sso.enabled", "ROOMSCANNER_IDENTITY_SSO_ENABLED")),
             "Google SSO requires the approved Testing overlay")
        return

    need(network is not None and members == {"identity-service"}, "unexpected Google OAuth network peers")
    need(network.get("internal") is True and not network.get("external")
         and not network.get("enable_ipv6") and network.get("enable_ipv4", True)
         and not network.get("attachable"), "Google OAuth network must be private and internal")
    ipam = network.get("ipam") or {}
    configs = ipam.get("config") or []
    attachment = identity["networks"][GOOGLE_NETWORK]
    try:
        need(set(ipam) <= {"driver", "config"} and ipam.get("driver", "default") == "default"
             and len(configs) == 1 and set(configs[0]) == {"subnet", "gateway"}
             and set(attachment) == {"interface_name", "ipv4_address"}
             and attachment["interface_name"] == "eth4", "unexpected Google OAuth bridge configuration")
        subnet = ipaddress.IPv4Network(configs[0]["subnet"], strict=True)
        gateway = ipaddress.IPv4Address(configs[0]["gateway"])
        workload = ipaddress.IPv4Address(attachment["ipv4_address"])
        rfc1918 = tuple(ipaddress.IPv4Network(value) for value in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
        need(subnet.prefixlen == 29 and any(subnet.subnet_of(private) for private in rfc1918)
             and gateway != workload and gateway in subnet.hosts() and workload in subnet.hosts(),
             "unexpected Google OAuth bridge addresses")
        for key, other in config.get("networks", {}).items():
            if key != GOOGLE_NETWORK:
                for item in (other.get("ipam") or {}).get("config", []):
                    if item.get("subnet"):
                        address_range = ipaddress.ip_network(item["subnet"])
                        need(address_range.version != 4 or not subnet.overlaps(address_range),
                             "Google OAuth bridge overlaps another configured network")
    except (KeyError, TypeError, ValueError):
        raise RuntimeError("invalid Google OAuth bridge configuration") from None
    need(mappings == [("identity-service", GOOGLE_HOST, "=", str(gateway))],
         "unexpected Google OAuth host mapping")


def gateway_networks_ok(names):
    """The commerce routes also check signed-out sessions in redis-identity."""
    return names - {"cache-identity"} == {"app", "edge"}


def guard_ingress(config, directory):
    """guard_compose only refuses extras. The ingress must also be complete."""
    nginx, web = config["services"]["nginx"], config["services"]["web"]
    ports = [(port.get("host_ip"), str(port.get("published")), port.get("target"), port.get("protocol", "tcp"))
             for port in nginx.get("ports", [])]
    mounts = [(volume["type"], volume["source"], volume["target"], volume.get("read_only"))
              for volume in nginx.get("volumes", [])]
    need(ports == [("127.0.0.1", "3000", 8080, "tcp")]
         and mounts == [("bind", str(directory / INGRESS_CONFIG), INGRESS_TARGET, True)]
         and set(nginx.get("networks") or ()) == {"edge"}, "incomplete ingress configuration: nginx")
    need(not web.get("ports") and set(web.get("networks") or ()) == {"edge"},
         "web must be reachable only through the ingress")
    gateway = config["services"]["api-gateway"]
    need(not gateway.get("ports") and gateway_networks_ok(set(gateway.get("networks") or ())),
         "gateway may only use the app, edge and session cache networks")


class Stack:
    def __init__(self, directory, state_dir, engagement=None, *, gmail_mode="ordinary"):
        self.directory = directory
        self.engagement = os.path.lexists(directory / ENGAGEMENT_COMPOSE) if engagement is None else engagement
        self.google_oauth = os.path.lexists(directory / GOOGLE_COMPOSE)
        self.cmd = (*DOCKER, "compose", "--project-name", PROJECT, "--project-directory",
                    str(directory), "--env-file", str(directory / ".env"))
        for file in COMPOSE_FILES:
            self.cmd += ("-f", str(directory / file))
        if self.engagement:
            self.cmd += ("-f", str(directory / ENGAGEMENT_COMPOSE))
        if self.google_oauth:
            self.cmd += ("-f", str(directory / GOOGLE_COMPOSE))

        need(gmail_mode in ("ordinary", "disabled", "enabled"), "invalid selected Gmail configuration")
        self.gmail_mode = gmail_mode
        self.gmail_files = (() if gmail_mode == "ordinary" else (GMAIL_COMPOSE,) if gmail_mode == "disabled"
                            else (GMAIL_COMPOSE, GMAIL_ACTIVE_COMPOSE))
        for name in self.gmail_files:
            secure(directory / name, 0)
            self.cmd += ("-f", str(directory / name))
        self.overlay = state_dir / "images.json"

    def _guard_selected_gmail_credentials(self):
        pinned = getattr(self, "gmail_credential_snapshot", None)
        if self.gmail_mode != "ordinary" or pinned is not None:
            # A selected mode may be preserved by unattended signed images,
            # but never render or recreate from a widened credential file.
            from types import SimpleNamespace
            import gmail_smtp_guest
            observed = gmail_smtp_guest.credential_inputs(
                SimpleNamespace(root_chain=root_chain, secure=secure, path_present=path_present), self)
            need(pinned is None or observed == pinned, "Gmail credential input protections changed before Compose")

    def compose(self, *args, overlay=False, timeout=60):
        self._guard_selected_gmail_credentials()
        cmd = self.cmd + (("-f", str(self.overlay)) if overlay else ())
        return run(*cmd, *args, timeout=timeout)

    def rehearsal_hashes(self, overlay):
        """Render an independently derived pair model without altering the active overlay."""
        self._guard_selected_gmail_credentials()
        with tempfile.TemporaryDirectory(prefix=".rehearsal-model-", dir=self.overlay.parent) as temporary:
            model = Path(temporary) / "images.json"
            model.write_text(json.dumps(overlay), encoding="utf-8")
            return run(*self.cmd, "-f", str(model), "config", "--hash", "*")

    def config(self):
        config = json.loads(self.compose("config", "--format", "json"))
        need(config.get("name") == PROJECT and set(config["services"]) == set(PORTS) | {
                 "nginx", "postgres", "kafka", "kafka-init", "kafka-tls", *(
                     "redis-" + p.removesuffix("-service") for p in PORTS if p.endswith("-service")
                     and p != "service-registry")},
             "unexpected Compose configuration")
        guard_compose(config, self.directory)
        guard_google_oauth(config, self.google_oauth)
        if self.gmail_mode == "ordinary":
            need("gmail-smtp" not in (config.get("networks") or {}) and
                 not any("gmail-smtp" in (service.get("networks") or {}) or
                         any(entry.split("=", 1)[0].split(":", 1)[0].rstrip(".").lower() == "smtp.gmail.com"
                             for entry in service.get("extra_hosts", []) or [])
                         for service in config["services"].values()), "unexpected unselected Gmail path")
        else:
            import gmail_smtp_guest
            gmail_smtp_guest.guard_presence(config, True)
        guard_ingress(config, self.directory)
        return config

    def inspect(self, unit, *, allow_absent=False, allow_rehearsal_absent=False):
        ids = self.compose("ps", "--all", "--quiet", unit, overlay=unit == PROVIDER).splitlines()
        # Ordinary Google maintenance keeps its existing Identity-only
        # absence allowance. A matched, consumed rehearsal may separately
        # account for a missing approved application/fixture, never data.
        if not ids and ((allow_absent and unit == "identity-service") or
                        (allow_rehearsal_absent and unit in (*PORTS, PROVIDER))):
            return None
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

    def verify_ingress(self):
        """The files can be new while the containers are still the old ones, so check what runs."""
        nginx, web = self.inspect("nginx"), self.inspect("web")
        for unit, data in (("nginx", nginx), ("web", web)):
            need(data["State"]["Running"] and not data["State"]["OOMKilled"]
                 and set(data["NetworkSettings"]["Networks"]) == {f"{PROJECT}_edge"},
                 f"ingress is not running on the edge network: {unit}")
        published = {port: rows for port, rows in nginx["NetworkSettings"]["Ports"].items() if rows}
        mounts = [(mount["Type"], mount["Source"], mount["Destination"], mount["RW"]) for mount in nginx["Mounts"]]
        need(published == {"8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "3000"}]}
             and mounts == [("bind", str(self.directory / INGRESS_CONFIG), INGRESS_TARGET, False)],
             "running ingress differs from the reviewed one")
        gateway = self.inspect("api-gateway")
        need(gateway_networks_ok({name.removeprefix(f"{PROJECT}_") for name in gateway["NetworkSettings"]["Networks"]}),
             "running gateway has unexpected networks")
        for unit, data in (("web", web), ("gateway", gateway)):
            need(not data["HostConfig"].get("PortBindings") and not any(data["NetworkSettings"]["Ports"].values()),
                 f"running {unit} bypasses the ingress")

    def verify_engagement(self, config):
        network = f"{PROJECT}_engagement-private"
        info = json.loads(run(*DOCKER, "network", "inspect", network))[0]
        need(info.get("Internal") is True, "engagement network is not internal")
        peers = {entry["Name"] for entry in info.get("Containers", {}).values()}
        expected = set()
        for unit, key, alias in (("event-service", "event.p12", "event-suggestion-private"),
                                 ("notification-service", "notification.p12", "notification-suggestion-private")):
            data = self.inspect(unit)
            expected.add(data["Name"].removeprefix("/"))
            networks = data["NetworkSettings"]["Networks"]
            configured = {f"{PROJECT}_{name}" for name in config["services"][unit]["networks"]}
            need(set(networks) == configured and alias in networks[network].get("Aliases", []),
                 f"unexpected engagement networks: {unit}")
            mounts = {(m["Source"], m["Destination"], m["RW"]) for m in data["Mounts"]}
            need((str(ENGAGEMENT_ROOT / key), "/run/roomscanner/engagement/workload.p12", False) in mounts
                 and (str(ENGAGEMENT_ROOT / "ca.crt"), "/run/roomscanner/engagement/ca.crt", False) in mounts,
                 f"unexpected engagement mounts: {unit}")
            need(not data["HostConfig"].get("PortBindings") and not any(data["NetworkSettings"]["Ports"].values()),
                 f"engagement listener is published: {unit}")
            environment = dict(value.split("=", 1) for value in data["Config"]["Env"] if "=" in value)
            need(environment.get("JDK_JAVA_OPTIONS") ==
                 "-Dsun.net.httpserver.maxReqTime=10 -Dsun.net.httpserver.maxRspTime=15",
                 f"engagement timeouts are missing: {unit}")
        need(peers == expected, "unexpected live engagement network peers")

    def verify_google_oauth(self, config, identity):
        """Check the live workload boundary, not just the staged Compose files."""
        name = f"{PROJECT}_{GOOGLE_NETWORK}"
        networks = identity.get("NetworkSettings", {}).get("Networks") or {}
        host_config = identity.get("HostConfig") or {}
        mappings = []
        for entry in host_config.get("ExtraHosts") or []:
            host, sep, address = entry.partition("=")
            if not sep:
                host, sep, address = entry.partition(":")
            if host.rstrip(".").lower() == GOOGLE_HOST:
                mappings.append((host, address))
        environment = dict(value.split("=", 1) for value in identity.get("Config", {}).get("Env") or []
                           if "=" in value)
        keys = ("roomscanner.identity.sso.enabled", "ROOMSCANNER_IDENTITY_SSO_ENABLED")
        if not self.google_oauth:
            need(name not in networks and not mappings and
                 all(str(environment.get(key, "false")).lower() == "false" for key in keys),
                 "unexpected live Google OAuth path")
            return

        service = config["services"]["identity-service"]
        declared = config["networks"][GOOGLE_NETWORK]["ipam"]["config"][0]
        address = service["networks"][GOOGLE_NETWORK]["ipv4_address"]
        subnet, gateway = declared["subnet"], declared["gateway"]
        configured = {f"{PROJECT}_{network}" for network in service["networks"]}
        need(set(networks) == configured and mappings == [(GOOGLE_HOST, gateway)] and
             not host_config.get("PortBindings") and
             not any((identity.get("NetworkSettings", {}).get("Ports") or {}).values()),
             "unexpected live Google OAuth workload layout")
        settings = service.get("environment") or {}
        need(all(str(environment.get(key, "false")).lower() ==
                 str(settings.get(key, "false")).lower() for key in keys),
             "running Google OAuth switch differs from the reviewed configuration")

        rows = json.loads(run(*DOCKER, "network", "inspect", name))
        need(len(rows) == 1, "unexpected live Google OAuth network count")
        network = rows[0]
        ipam = network.get("IPAM", {}).get("Config") or []
        peers = network.get("Containers") or {}
        endpoint = networks[name]
        # Newer Docker engines report these ordinary defaults rather than an empty map.
        options = network.get("Options")
        defaults = {"com.docker.network.enable_ipv4": "true",
                    "com.docker.network.enable_ipv6": "false"}
        safe_options = options is None or (
            isinstance(options, dict)
            and all(key in defaults and value == defaults[key] for key, value in options.items()))
        need(network.get("Name") == name and network.get("Driver") == "bridge" and
             network.get("Scope") == "local" and network.get("Internal") is True and
             network.get("EnableIPv4", True) is True and not network.get("EnableIPv6") and
             not network.get("Attachable") and safe_options and
             len(ipam) == 1 and ipam[0].get("Subnet") == subnet and ipam[0].get("Gateway") == gateway,
             "unexpected live Google OAuth network configuration")
        need(HEX.fullmatch(identity.get("Id", "")) and HEX.fullmatch(network.get("Id", "")) and
             set(peers) == {identity.get("Id")} and
             peers[identity["Id"]].get("Name") == identity.get("Name", "").removeprefix("/") and
             peers[identity["Id"]].get("IPv4Address") == f"{address}/29" and
             not peers[identity["Id"]].get("IPv6Address") and
             endpoint.get("NetworkID") == network.get("Id") and
             endpoint.get("IPAddress") == address and endpoint.get("IPPrefixLen") == 29,
             "unexpected live Google OAuth network peer")

    def verify_gmail(self, config, identity):
        if self.gmail_mode == "ordinary":
            networks = identity.get("NetworkSettings", {}).get("Networks") or {}
            entries = (identity.get("HostConfig") or {}).get("ExtraHosts") or []
            need(f"{PROJECT}_gmail-smtp" not in networks and not any(
                entry.split("=", 1)[0].split(":", 1)[0].rstrip(".").lower() == "smtp.gmail.com"
                for entry in entries), "unexpected unselected live Gmail path")
        else:
            from types import SimpleNamespace
            import gmail_smtp_guest
            gmail_smtp_guest.verify_network(SimpleNamespace(PROJECT=PROJECT, DOCKER=DOCKER, run=run),
                                            self, config, identity)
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
                self.verify_ingress()
                observations = {}
                for unit, image in expected.items():
                    data = self.inspect(unit)
                    if unit not in ("web", "service-registry"):
                        observations[unit] = registry_identity(unit, data)
                    st = data["State"]
                    need(data["Image"] == image and st["Running"] and not st["OOMKilled"] and
                         data["RestartCount"] == 0, f"unexpected runtime state: {unit}")
                    if unit == "identity-service":
                        self.verify_google_oauth(config, data)
                        self.verify_gmail(config, data)
                for unit, port in PORTS.items():
                    if unit in ("web", "service-registry"):
                        continue
                    need(unit in observations, f"missing current registry identity: {unit}")
                    _, _, address = observations[unit]
                    with OPEN.open(f"http://{address}:{port}/actuator/health/readiness",
                                   timeout=4) as response:
                        need(json.load(response).get("status") == "UP", f"readiness failed: {unit}")
                get = lambda path: OPEN.open(path, timeout=4)
                with get("http://127.0.0.1:3000/healthz") as response:
                    need(response.read() == b"ok\n", "web health failed")
                with get("http://127.0.0.1:3000/") as response:
                    need(b"RoomScanner" in response.read(128 * 1024), "not the RoomScanner frontend")
                env = config["services"]["service-registry"]["environment"]
                user = env.get("REGISTRY_USER", "registry")
                credential = base64.b64encode(f"{user}:{env['REGISTRY_PASSWORD']}".encode()).decode()
                registry = self.address("service-registry")
                for unit in (name for name in PORTS if name not in ("web", "service-registry")):
                    request = urllib.request.Request(f"http://{registry}:8761/eureka/apps/{unit.upper()}",
                        headers={"Accept": "application/xml", "Authorization": "Basic " + credential})
                    with OPEN.open(request, timeout=4) as response:
                        document = ET.fromstring(response.read(128 * 1024))
                    # An old UP lease can survive a replacement, even with a reused
                    # app IP. Do not count a new instance either if readiness was
                    # observed on another container, including the same image.
                    current = self.inspect(unit)
                    state = current["State"]
                    need(current["Image"] == expected.get(unit) and state["Running"] and
                         not state["OOMKilled"] and current["RestartCount"] == 0,
                         f"unexpected runtime state: {unit}")
                    need(registry_identity(unit, current) == observations[unit],
                         f"registry client changed during verification: {unit}")
                    _, hostname, address = observations[unit]
                    port = str(PORTS[unit])
                    instance_id = f"{unit}:{hostname}:{port}"
                    instances = [node for node in document.findall("./instance")
                                 if node.findtext("instanceId") == instance_id]
                    ports = instances[0].findall("port") if len(instances) == 1 else []
                    need(len(instances) == 1 and instances[0].findtext("status") == "UP" and
                         instances[0].findtext("ipAddr") == address and len(ports) == 1 and
                         ports[0].get("enabled") == "true" and ports[0].text == port,
                         f"registry has no current ready instance: {unit}")
                if self.engagement:
                    self.verify_engagement(config)
                return
            except (OSError, ValueError, RuntimeError, subprocess.SubprocessError, ET.ParseError):
                if time.monotonic() >= deadline:
                    raise
                time.sleep(2)

    def image_overlay(self, images, provider=False):
        """The exact ordinary signed image/profile overlay, without side effects."""
        services = {}
        for unit, image in images.items():
            need(ID.fullmatch(image), "invalid persisted image id")
            tag = f"roomscanner/{unit}:testing-{image[7:]}"
            services[unit] = {"image": tag, "pull_policy": "never", "restart": "unless-stopped"}
        if provider:
            # Only the payout page needs a browser, so only its switch opens the ingress network.
            env = self.directory / ".env"
            payouts = env.exists() and "FIXTURE_PAYOUTS=true" in env.read_text().splitlines()
            # Both containers use the same signed Testing image, with disjoint entry points.
            services[PROVIDER] = {
                **services[DISCOVERY], "networks": ["data", "edge"] if payouts else ["data"], "mem_limit": "176m",
                "cap_drop": ["ALL"], "security_opt": ["no-new-privileges:true"],
                "volumes": ["./.kafka-tls/ca:/etc/roomscanner/kafka-tls:ro"],
                "entrypoint": ["java", "-cp", "fixtures:classes:libs/*",
                               "io.roomscanner.customer.discovery.fixtures.TestingProvider"],
                "command": [],
                "environment": {
                    "SPRING_PROFILES_ACTIVE": "local", "ROOMSCANNER_SERVICE_PASSWORD": "unused",
                    "FIXTURE_PROVIDER_KAFKA_PASSWORD": "${FIXTURE_PROVIDER_KAFKA_PASSWORD:?missing fixture login}",
                    "FIXTURE_BOOKINGS": "${FIXTURE_BOOKINGS:-false}",
                    # Bridge first: ordinary signed apply (including fallback) must never initialize
                    # an epoch unreadable by its pre-bridge rollback image. Do not interpolate .env.
                    "FIXTURE_PP_USD_QUOTE_CUTOVER": "false",
                    "FIXTURE_EVENTS": "${FIXTURE_EVENTS:-false}",
                    "FIXTURE_PAYOUTS": str(payouts).lower(),
                    "DISCOVERY_CATALOGUE_PMS": "${DISCOVERY_CATALOGUE_PMS:-false}",
                    "FIXTURE_PMS_KAFKA_PASSWORD": "${FIXTURE_PMS_KAFKA_PASSWORD:-}",
                    "FIXTURE_PMS_BOOKINGS": "${FIXTURE_PMS_BOOKINGS:-false}",
                    "FIXTURE_PMS_RATINGS": "${FIXTURE_PMS_RATINGS:-false}",
                    "JAVA_TOOL_OPTIONS": "-Xms24m -Xmx64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1",
                },
            }
            services[DISCOVERY].update({
                "entrypoint": ["java", "-cp", "classes:libs/*",
                               "io.roomscanner.customer.discovery.DiscoveryServiceApplication",
                               "--server.address=0.0.0.0"],
                "command": [],
                "environment": {"DISCOVERY_CATALOGUE_ENABLED": "true",
                                "DISCOVERY_CATALOGUE_ROOMS": "true",
                                "DISCOVERY_CATALOGUE_PMS": "${DISCOVERY_CATALOGUE_PMS:-false}",
                                "DISCOVERY_CATALOGUE_REPLY_GROUP": "roomscanner.cp.discovery.testing-replies"},
            })
            services["api-gateway"]["environment"] = {
                "DISCOVERY_CATALOGUE_ENABLED": "true",
                "ROOMSCANNER_TESTING_ROOMS": "true",
            }
        return {"services": services}

    def use_images(self, images, changed, provider=False, *, rehearsal_mutation=None, refresh_provider=True):
        # The ordinary path keeps its existing behavior. Only the already
        # authenticated rehearsal supplies the durable per-unit observer.
        need(refresh_provider or rehearsal_mutation is not None, "fixture reconciliation cannot be suppressed")
        overlay = self.image_overlay(images, provider)
        for unit, image in images.items():
            run(*DOCKER, "image", "tag", image, overlay["services"][unit]["image"])
        if not provider and self.overlay.exists() and PROVIDER in json.loads(self.overlay.read_text())["services"]:
            self.compose("rm", "--stop", "--force", PROVIDER, overlay=True)
        atomic_json(self.overlay, overlay)
        if provider:
            if refresh_provider:
                if rehearsal_mutation is not None:
                    rehearsal_mutation(PROVIDER, False)
                self.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never",
                             PROVIDER, overlay=True, timeout=90)
                self.verify_provider(images)
                if rehearsal_mutation is not None:
                    rehearsal_mutation(PROVIDER, True)
            else:
                self.verify_provider(images)
        for unit in ORDER:
            if unit in changed:
                if rehearsal_mutation is not None:
                    rehearsal_mutation(unit, False)
                self.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never",
                             unit, overlay=True, timeout=90)
                if rehearsal_mutation is not None:
                    rehearsal_mutation(unit, True)
    def verify_provider(self, images):
        info = self.inspect(PROVIDER)
        need(info["Image"] == images[DISCOVERY] and info["State"]["Running"]
             and not info["State"]["OOMKilled"], "wrong or stopped Testing provider")

    def verify_restored_mode(self, images, provider):
        if provider:
            self.verify_provider(images)
        else:
            ids = run(*DOCKER, "ps", "--all", "--quiet",
                      "--filter", f"label=com.docker.compose.project={PROJECT}",
                      "--filter", f"label=com.docker.compose.service={PROVIDER}")
            need(not ids.strip(), "unexpected Testing provider in legacy mode")


def verify_recovery(stack, images, config, provider):
    stack.verify(images, config)
    stack.verify_restored_mode(images, provider)
    verify_testing_fixture(provider)


def transact(stack, state_file, journal_file, revision, base, candidates, config):
    global FAILURE_STAGE
    FAILURE_STAGE = "baseline-verification"
    state = json.loads(state_file.read_text()) if state_file.exists() else None
    had_provider = bool(state and state.get("provider"))
    if journal_file.exists():
        FAILURE_STAGE = "rollback-verification"
        journal = json.loads(journal_file.read_text())
        if state and state["revision"] == journal["next_revision"]:
            verify_recovery(stack, state["images"], config, had_provider)
        else:
            stack.use_images(journal["previous"], journal["changed"], had_provider)
            verify_recovery(stack, journal["previous"], config, had_provider)
        journal_file.unlink()
        FAILURE_STAGE = "baseline-verification"
    if state and state["revision"] == revision:
        need(all(accepted_image(state["images"].get(unit), image) for unit, (_, _, image, _) in candidates.items()),
             "replayed revision has conflicting image IDs")
        if had_provider:
            stack.use_images(state["images"], [], True)
            verify_testing_fixture(True)
        stack.verify(state["images"], config)
        return []
    need((state and state["revision"] == base) or (not state and base == "bootstrap"
         and set(candidates) == set(PORTS)), "stale or incomplete deployment base")
    running = {unit: stack.inspect(unit) for unit in PORTS}
    previous = {unit: data["Image"] for unit, data in running.items()}
    need(not state or previous == state["images"], "runtime drift since last known good")
    stack.verify(previous, config)
    next_images = previous.copy()
    provider = had_provider
    # The previous adapter may already have accepted the signed Testing image.
    labels = running[DISCOVERY].get("Config", {}).get("Labels") or {}
    if state and not provider and DISCOVERY not in candidates and labels.get(PROVIDER_LABEL) == "1":
        image = json.loads(run(*DOCKER, "image", "inspect", previous[DISCOVERY]))[0]
        provider = (image["Config"]["Labels"] or {}).get(PROVIDER_LABEL) == "1"
    FAILURE_STAGE = "image-validation"
    for unit, (archive, tag, expected, source) in candidates.items():
        already_running = accepted_image(previous[unit], expected)
        if not already_running:
            run(*DOCKER, "image", "load", "-i", str(archive), timeout=1800)
        meta = json.loads(run(*DOCKER, "image", "inspect", previous[unit] if already_running
                              else tag))[0]
        labels = meta["Config"]["Labels"] or {}
        need(accepted_image(meta["Id"], expected) and labels.get("org.opencontainers.image.revision") == source
             and labels.get("org.opencontainers.image.source") == REPOSITORY,
             f"provenance or image-id mismatch: {unit}")
        next_images[unit] = meta["Id"]
        if unit == DISCOVERY:
            provider = labels.get(PROVIDER_LABEL) == "1"
            need(provider or not had_provider, "Testing image lost the provider fixture")
    source_revisions = (state or {}).get("source_revisions", {}) | {
        unit: source for unit, (_, _, _, source) in candidates.items()}
    changed = [unit for unit in ORDER if next_images[unit] != previous[unit]]
    if provider != had_provider:
        for unit in (DISCOVERY, "api-gateway"):
            if unit not in changed:
                changed.append(unit)
    FAILURE_STAGE = "workload-apply"
    atomic_json(journal_file, {"previous": previous, "changed": changed,
                              "next_revision": revision})
    try:
        if changed or provider:
            stack.use_images(next_images, changed, provider)
        FAILURE_STAGE = "workload-verification"
        stack.verify(next_images, config)
        verify_testing_fixture(provider)
        FAILURE_STAGE = "checkpoint-write"
        checkpoint = {"revision": revision, "images": next_images, "source_revisions": source_revisions}
        if provider:
            checkpoint["provider"] = True
        if state:
            if not changed and "previous" in state:
                # Same images: keep the last different set, and the signed revisions since it.
                checkpoint["previous"] = state["previous"]
                checkpoint["unchanged"] = [state["revision"], *state.get("unchanged", [])]
            else:
                checkpoint["previous"] = {k: v for k, v in state.items()
                                          if k not in ("previous", "unchanged")}
        atomic_json(state_file, checkpoint)
    except BaseException:
        signal.signal(signal.SIGTERM, signal.SIG_IGN)  # a rollback that has started must finish
        committed = (state_file.exists() and
                     json.loads(state_file.read_text())["revision"] == revision)
        if not committed:
            try:
                stack.use_images(previous, changed, had_provider)
                verify_recovery(stack, previous, config, had_provider)
                journal_file.unlink()
            except Exception as rollback:
                FAILURE_STAGE = "rollback-verification"
                raise RuntimeError("rollback not verified: journal retained for recovery") from rollback
        raise
    journal_file.unlink()
    return changed


ENGAGEMENT_UNITS = ("commerce-service", "event-service", "notification-service", "api-gateway")


def engagement_config(stack, state_dir, action):
    """Apply a reviewed config change using only the accepted, signed image IDs."""
    state_file, journal_file = state_dir / "active.json", state_dir / "pending.json"
    marker = state_dir / "engagement-config.pending"
    need(not journal_file.exists() and state_file.exists(), "deployment must be settled")
    need(stack.engagement == (action == "apply"), "install or remove the engagement overlay first")
    if marker.exists():
        secure(marker, os.geteuid())
        need(action == "revert" or json.loads(marker.read_text()) == {"action": "armed"},
             "engagement recovery is required")
    state = json.loads(state_file.read_text())
    need(REV.fullmatch(state.get("revision", "")) and set(state["images"]) == set(PORTS),
         "invalid accepted deployment state")
    secure(state_dir / "images.json", os.geteuid())
    overlay = json.loads((state_dir / "images.json").read_text())["services"]
    for unit in PORTS:
        image = state["images"][unit]
        need(ID.fullmatch(image) and stack.inspect(unit)["Image"] == image, f"runtime image drift: {unit}")
        tag = f"roomscanner/{unit}:testing-{image[7:]}"
        spec = overlay[unit]
        need(spec.get("image") == tag and spec.get("pull_policy") == "never"
             and run(*DOCKER, "image", "inspect", "--format", "{{.Id}}", tag) == image,
             f"unexpected accepted image overlay: {unit}")
    config = stack.config()
    atomic_json(marker, {"action": action, "revision": state["revision"]})
    try:
        stack.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never", "--force-recreate",
                      *ENGAGEMENT_UNITS, overlay=True, timeout=180)
        stack.verify(state["images"], config)
    except BaseException:
        if action == "apply":
            # The installed overlay is left for the operator to remove. Block all
            # ordinary deployments until an explicit revert has been verified.
            previous = Stack(stack.directory, state_dir, engagement=False)
            previous.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never",
                             "--force-recreate", *ENGAGEMENT_UNITS, overlay=True, timeout=180)
            previous.verify(state["images"], previous.config())
        raise
    marker.unlink()


def google_oauth_config(stack, state_dir, action):
    """Recreate Identity only, with the accepted images and operator-reviewed configuration."""
    state_file, journal_file = state_dir / "active.json", state_dir / "pending.json"
    marker = state_dir / "google-oauth-config.pending"
    need(not journal_file.exists() and state_file.exists(), "deployment must be settled")
    pending = os.path.lexists(marker)
    need(action in ("apply", "revert", "reconcile") and
         (not pending or action in ("revert", "reconcile")) and
         (action != "reconcile" or pending), "Google OAuth configuration recovery is required")
    need(action == "reconcile" or stack.google_oauth == (action == "apply"),
         "install or remove the Google OAuth overlay first")
    state = json.loads(state_file.read_text())
    need(REV.fullmatch(state.get("revision", "")) and set(state["images"]) == set(PORTS),
         "invalid accepted deployment state")
    owner = os.geteuid()
    if pending:
        secure(marker, owner)
        previous = json.loads(marker.read_text())
        need(previous.get("action") in ("apply", "revert", "reconcile") and
             previous.get("revision") == state["revision"], "unexpected Google OAuth recovery marker")
    secure(state_dir / "images.json", owner)
    overlay = json.loads((state_dir / "images.json").read_text())["services"]
    for unit in PORTS:
        image = state["images"][unit]
        # An interrupted Compose recreate may have removed Identity before
        # replacing it. Only the validated pending recovery permits absence.
        recovering_identity = pending and unit == "identity-service"
        current = stack.inspect(unit, allow_absent=True) if recovering_identity else stack.inspect(unit)
        need(ID.fullmatch(image) and ((recovering_identity and current is None) or
             (current is not None and current["Image"] == image)), f"runtime image drift: {unit}")
        tag = f"roomscanner/{unit}:testing-{image[7:]}"
        spec = overlay[unit]
        need(spec.get("image") == tag and spec.get("pull_policy") == "never"
             and run(*DOCKER, "image", "inspect", "--format", "{{.Id}}", tag) == image,
             f"unexpected accepted image overlay: {unit}")
    config = stack.config()
    # A config-only action cannot be reconstructed from image IDs. Preserve the
    # hold on interruption or a failed readiness check until an operator has
    # restored the reviewed protected configuration and explicitly reconciles.
    atomic_json(marker, {"action": action, "revision": state["revision"]})
    stack.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never", "--force-recreate",
                  "identity-service", overlay=True, timeout=180)
    stack.verify(state["images"], config)
    verify_testing_fixture(bool(state.get("provider", False)))
    marker.unlink()


def current_revision(stack, state_file, journal_file, config=None):
    need(not journal_file.exists(), "pending deployment: replay its retained signed bundle to recover")
    stack.verify_ingress()
    if not state_file.exists():
        return "bootstrap"
    state = json.loads(state_file.read_text())
    need(REV.fullmatch(state.get("revision", "")) and set(state["images"]) == set(PORTS),
         "invalid accepted deployment state")
    expected = state["images"].copy()
    if state.get("provider"):
        expected[PROVIDER] = expected[DISCOVERY]
    for unit, image in expected.items():
        data = stack.inspect(unit)
        need(data["Image"] == image and data["State"]["Running"] and
             not data["State"]["OOMKilled"], f"runtime drift: {unit}")
        if unit == "identity-service" and (config is not None or getattr(stack, "gmail_mode", "ordinary") != "ordinary"):
            selected = config if config is not None else stack.config()
            stack.verify_google_oauth(selected, data)
            stack.verify_gmail(selected, data)
    return state["revision"]


def retain(stack, state_file, journal_file, inbox, *, preview, target=None):
    """Called with the deployment lock held. Uploads hold the inbox lock through apply."""
    root_chain(inbox.parent)
    info = inbox.lstat()
    need(stat.S_ISDIR(info.st_mode) and info.st_uid == os.geteuid() and not info.st_mode & 0o077,
         "unsafe testing inbox")
    fd = os.open(inbox, os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print("Retention deferred: upload in progress")
            return
        if journal_file.exists() or not state_file.exists():
            print("Retention deferred: no settled deployment")
            return
        current_revision(stack, state_file, journal_file)
        active = json.loads(state_file.read_text())
        previous = active.get("previous")
        if not previous:
            print("Retention deferred: no rollback checkpoint")
            return
        if previous["images"] == active["images"]:
            print("Retention deferred: no different release to roll back to")
            return
        lineage = accepted_lineage(active)
        records = trust_records(target) if target is not None else None
        keep, protected = set(), set()
        for revision, base in zip(lineage, [*lineage[1:], None]):
            check_retained_bundle(inbox, revision, base, records)
            keep.add(revision)
        for release in (active, previous):
            need(set(release["images"]) == set(PORTS), "incomplete rollback checkpoint")
            for unit, image in release["images"].items():
                need(ID.fullmatch(image), "invalid checkpoint image")
                protected.add(image)

        # A partial deployment may still use images built many revisions ago.
        inventory = run(*DOCKER, "image", "ls", "--no-trunc", "--format",
                        "{{.Repository}} {{.Tag}} {{.ID}}").splitlines()
        rows = [line.split() for line in inventory]
        tags = {f"{repo}:{tag}": image for repo, tag, image in rows}
        for release in (active, previous):
            for unit, image in release["images"].items():
                need(tags.get(f"roomscanner/{unit}:testing-{image[7:]}") == image,
                     f"missing rollback image: {unit}")
        used = run(*DOCKER, "ps", "-aq", "--no-trunc").splitlines()
        if used:
            protected.update(run(*DOCKER, "container", "inspect", "--format", "{{.Image}}",
                                 *used).splitlines())
        expired = []
        repositories = {f"roomscanner/{u}" for u in PORTS}
        for repo, tag, image in rows:
            if image in protected or repo not in repositories:
                continue
            if tag == f"testing-{image[7:]}" or re.fullmatch(r"ci-[a-f0-9]{40}", tag):
                expired.append(f"{repo}:{tag}")
        allowed = {"testing-manifest.json", "testing-manifest.sig"} | {f"{u}.tar.gz" for u in PORTS}
        for folder in sorted(inbox.iterdir()):
            if folder.name in keep or not REV.fullmatch(folder.name):
                continue
            if folder.is_symlink() or not folder.is_dir() or folder.stat().st_uid != os.geteuid():
                continue
            files = list(folder.iterdir())
            if any(p.name not in allowed or p.is_symlink() or not p.is_file() for p in files):
                continue
            print("expire bundle", folder.name)
            if not preview:
                for path in files:
                    path.unlink()
                folder.rmdir()
        print("keep", active["revision"], previous["revision"], "expire tags", len(expired))
        if expired and not preview:
            run(*DOCKER, "image", "rm", "--no-prune", *expired, timeout=180)
    finally:
        os.close(fd)


def main():
    global FAILURE_STAGE
    FAILURE_STAGE = "startup"
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--current", action="store_true")
    modes.add_argument("--engagement-config", choices=("apply", "revert"))
    modes.add_argument("--google-oauth-config", choices=("apply", "revert", "reconcile"))
    modes.add_argument("--retain", choices=("preview", "apply"))
    # Proposed local administrator maintenance only. No transport input can
    # choose this selector; a fixed root-only inherited record must authenticate it.
    modes.add_argument("--rehearsal", choices=("begin", "recover", "dispose"))
    modes.add_argument("--retired-trust-preflight", action="store_true")
    modes.add_argument("--gmail-smtp-config", choices=("apply", "recover"))
    parser.add_argument("--source-sha")
    parser.add_argument("--bundle", type=Path)
    args = parser.parse_args()
    if args.rehearsal or args.gmail_smtp_config:
        if args.source_sha or args.bundle:
            parser.error("operator configuration does not accept a selected bundle")
    elif args.engagement_config or args.google_oauth_config:
        if args.source_sha or args.bundle:
            parser.error("configuration does not accept a bundle")
    elif args.retain or args.retired_trust_preflight:
        if args.source_sha or args.bundle:
            parser.error("retention or trust preflight does not accept a bundle")
    elif args.current and (args.source_sha or args.bundle) or not args.current and not (
            args.source_sha and args.bundle and args.bundle.is_absolute()):
        parser.error("use --current or --source-sha FULL_SHA --bundle /absolute/path")
    os.umask(0o077)
    FAILURE_STAGE = "target-validation"
    stack_dir, target = check_target(trust_preflight=args.retired_trust_preflight)
    state_dir = Path(target["state_directory"])
    need(state_dir.resolve(strict=True) == state_dir, "deployment state path not canonical")
    info = state_dir.lstat()
    need(stat.S_ISDIR(info.st_mode) and info.st_uid == os.geteuid() and not info.st_mode & 0o077,
         "deployment state directory not private")
    state_file, journal_file = state_dir / "active.json", state_dir / "pending.json"
    lock_path = state_dir / "lock"
    secure(lock_path, os.geteuid())
    FAILURE_STAGE = "deployment-lock"
    with lock_path.open("r" if args.current else "a") as lock:
        try:
            fcntl.flock(lock, (fcntl.LOCK_SH if args.current else fcntl.LOCK_EX) | fcntl.LOCK_NB)
        except BlockingIOError:
            if not args.retain:
                raise
            print("Retention deferred: deployment busy")
            return
        marker = state_dir / "engagement-config.pending"
        need(not path_present(marker) or args.engagement_config in ("apply", "revert"),
             "engagement recovery is required")
        google_marker = state_dir / "google-oauth-config.pending"
        need(not path_present(google_marker) or args.google_oauth_config in ("revert", "reconcile"),
             "Google OAuth configuration recovery is required")
        rehearsal_enrolled = ("rehearsal" in target or path_present(state_dir / "rehearsal.sqlite") or args.rehearsal)
        gmail_enrolled = ("gmail_smtp" in target or path_present(state_dir / "gmail-smtp-config.json") or
                          path_present(TARGET.parent / "gmail-smtp-config-request.json") or args.gmail_smtp_config)
        if args.retired_trust_preflight:
            FAILURE_STAGE = "bundle-signature"
            need(not path_present(marker) and not path_present(google_marker),
                 "configuration recovery blocks trust commissioning")
            need(not rehearsal_enrolled,
                 "rehearsal enrollment requires separately reviewed trust commissioning")
            need(not gmail_enrolled,
                 "Gmail configuration enrollment requires separately reviewed trust commissioning")
            verify_migrated_lineage(state_file, target, preflight=True, journal_file=journal_file)
            FAILURE_STAGE = "current-verification"
            stack = Stack(stack_dir, state_dir)
            need(current_revision(stack, state_file, journal_file, stack.config()) ==
                 target["retired_trust"]["anchor_revision"], "original accepted runtime anchor is not reconciled")
            print("Testing historical trust preflight verified; operator commissioning still required.")
            return
        if "retired_trust" in target:
            FAILURE_STAGE = "bundle-signature"
            verify_migrated_lineage(state_file, target)
        if rehearsal_enrolled or gmail_enrolled:
            from types import SimpleNamespace
            api = SimpleNamespace(TARGET=TARGET, KEY=KEY, RETIRED_KEY=RETIRED_KEY,
                                  TRUST_COMMISSIONED=TRUST_COMMISSIONED, root_chain=root_chain, secure=secure,
                                  path_present=path_present, atomic_json=atomic_json, PROJECT=PROJECT,
                                  COMPOSE_FILES=COMPOSE_FILES, ENGAGEMENT_COMPOSE=ENGAGEMENT_COMPOSE,
                                  ENGAGEMENT_ENVS=ENGAGEMENT_ENVS, ENGAGEMENT_ROOT=ENGAGEMENT_ROOT,
                                  GOOGLE_COMPOSE=GOOGLE_COMPOSE,
                                  INGRESS_CONFIG=INGRESS_CONFIG, trusted_mail_store=trusted_mail_store,
                                  sha=sha, load_bundle=load_bundle, PORTS=PORTS, DOCKER=DOCKER,
                                  run=run, DISCOVERY=DISCOVERY, PROVIDER=PROVIDER, PROVIDER_LABEL=PROVIDER_LABEL,
                                  REPOSITORY=REPOSITORY, accepted_image=accepted_image, verify_recovery=verify_recovery)
        mode = "ordinary"
        stacks = {}
        def stack_for(selected):
            # Preserve the existing stack constructor for all unselected
            # actions; the proved selected stack retains its credential snapshot.
            if selected not in stacks:
                stacks[selected] = (Stack(stack_dir, state_dir) if selected == "ordinary" else
                                    Stack(stack_dir, state_dir, gmail_mode=selected))
            return stacks[selected]
        if gmail_enrolled:
            import gmail_smtp_caller
            import gmail_smtp_guest
            gmail = gmail_smtp_caller.Enrollment(target, state_dir, TARGET.parent, api)
            if not args.gmail_smtp_config:
                record = gmail.ordinary()
                if record is not None and record.get("mode", "ordinary") != "ordinary":
                    mode = record["mode"]
                    snapshots = gmail_smtp_guest.render_pair(api, stack_for, (mode,), gmail.approved)
                    need(snapshots[mode][1] == record["configuration"], "accepted Gmail protected configuration changed")
                    need(not (args.google_oauth_config or args.engagement_config),
                         "selected Gmail configuration requires separate reviewed maintenance coordination")
        stack = stack_for(mode)
        if rehearsal_enrolled:
            import rehearsal_guest
            enrollment = rehearsal_guest.Enrollment(target, state_dir, TARGET.parent, api)
            if not args.rehearsal:
                enrollment.require_ordinary()
            else:
                need(enrollment.enabled, "operator rehearsal not commissioned")
                inbox = Path(target["inbox"])
                root_chain(inbox.parent)
                info = inbox.lstat()
                need(inbox.resolve(strict=True) == inbox and stat.S_ISDIR(info.st_mode) and
                     info.st_uid == os.geteuid() and not info.st_mode & 0o077, "unsafe testing inbox")
                fd = os.open(inbox, os.O_DIRECTORY | os.O_NOFOLLOW)
                try:
                    # Retention and transport use this same lock. Never wait
                    # while holding the deployment lock (transport locks in reverse order).
                    def exclusive():
                        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    exclusive()
                    record = rehearsal_guest.run_operator(args.rehearsal, api, stack, target, state_file,
                                                          journal_file, enrollment, exclusive)
                    # Deliberately distinct from the ordinary successful apply receipt.
                    print("Testing rehearsal operator result (not an active deployment).")
                    print(json.dumps(record, sort_keys=True))
                finally:
                    os.close(fd)
                return
        if args.gmail_smtp_config:
            FAILURE_STAGE = "configuration-verification"
            need(gmail.enabled, "Gmail configuration not commissioned")
            inbox = Path(target["inbox"])
            root_chain(inbox.parent)
            info = inbox.lstat()
            need(inbox.resolve(strict=True) == inbox and stat.S_ISDIR(info.st_mode) and
                 info.st_uid == os.geteuid() and not info.st_mode & 0o077, "unsafe testing inbox")
            fd = os.open(inbox, os.O_DIRECTORY | os.O_NOFOLLOW)
            try:
                def exclusive():
                    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                exclusive()
                runtime = gmail_smtp_guest.Runtime(api, stack_for, target, state_file, journal_file, gmail, exclusive)
                operator = gmail_smtp_caller.Caller(gmail, runtime)
                if args.gmail_smtp_config == "apply":
                    operator.apply()
                else:
                    operator.recover()
                print("Testing Gmail configuration verified (not an image deployment or mailbox receipt).")
            finally:
                os.close(fd)
            return
        if args.google_oauth_config:
            FAILURE_STAGE = "configuration-verification"
            google_oauth_config(stack, state_dir, args.google_oauth_config)
            print("Testing Google OAuth workload configuration verified.")
            return
        if args.engagement_config:
            FAILURE_STAGE = "configuration-verification"
            engagement_config(stack, state_dir, args.engagement_config)
            print("Testing engagement configuration verified.")
            return
        if args.retain:
            FAILURE_STAGE = "retention-verification"
            retain(stack, state_file, journal_file, Path(target["inbox"]), preview=args.retain == "preview", target=target)
            return
        if args.current:
            FAILURE_STAGE = "current-verification"
            config = stack.config()
            print(current_revision(stack, state_file, journal_file, config))
            return
        FAILURE_STAGE = "bundle-validation"
        revision, base, images = load_bundle(args.bundle, target, args.source_sha)
        FAILURE_STAGE = "configuration-verification"
        config = stack.config()
        updated = transact(stack, state_file, journal_file, revision, base, images, config)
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
    except (OSError, KeyError, TypeError, ValueError, RuntimeError, tarfile.TarError, subprocess.SubprocessError) as error:
        # Emit the fixed label before any dynamic exception detail. The transport
        # accepts only this first line; legacy diagnostics cannot inject a label
        # later in their error text. The remaining stderr is never forwarded.
        print(f"RS_TESTING_FAILURE_STAGE={FAILURE_STAGE}", file=sys.stderr)
        print(f"Testing deployment failed: {error}", file=sys.stderr)
        sys.exit(1)
