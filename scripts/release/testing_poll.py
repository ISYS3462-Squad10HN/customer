"""Testing-only pull controller. Install this reviewed copy, never a run's checkout."""
import argparse
from contextlib import contextmanager
from dataclasses import dataclass
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
from urllib.error import HTTPError
from urllib.parse import urlencode, urlsplit
from urllib.request import build_opener, HTTPRedirectHandler, ProxyHandler, Request
from zipfile import ZipFile

REPOSITORY = "ISYS3462-Squad10HN/customer"
REPO_ID = 1464521760
WORKFLOW = ".github/workflows/main-validation.yml"
UNITS = ("api-gateway", "commerce-service", "discovery-service", "event-service",
         "identity-service", "notification-service", "review-service", "service-registry", "web")
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
PROOF = re.compile(r"Testing source v2 / (bootstrap|[0-9a-f]{40}) / (0|[1-9][0-9]{0,2})")
CONFIG = re.compile(r"(?:blobs/sha256/)?([0-9a-f]{64})(?:\.json)?")
FULL = (1 << len(UNITS)) - 1
MAX_BYTES = 1_800_000_000
MAX_HISTORY = 30
ADAPTER = "/usr/local/libexec/roomscanner-testing-transport"
TRANSPORT_LIMIT = 60 * 60  # includes the upload
PREPARATION = "rehearsal-preparation"
REGISTRY_CLIENTS = frozenset(UNITS) - {"service-registry", "web"}
# Fixed operator-only diagnostics; no stage or printed reason comes from input.
CONTROLLER_STAGE = "arguments"
CONTROLLER_STAGES = frozenset({"arguments", "public-source-gate", "credential-setup",
                               "controller-lock", "controller-startup", "preparation-mode",
                               "preparation-hold", "preparation-retention", "workflow-identity",
                               "protected-main", "guest-current", "source-proof", "bundle-staging",
                               "artifact-selection", "artifact-download", "artifact-digest",
                               "artifact-verification", "bundle-signing", "candidate-revalidation",
                               "candidate-current-recheck", "transport-apply", "transport-confirmation"})
WAITING_REASONS = frozenset({"exact main has no canonical push run yet",
                             "latest canonical attempt for this exact main is not green",
                             "documentation-only main push; Testing checkpoint unchanged",
                             "main or installed checkpoint advanced while downloading; discarding bundle",
                             "another run attempt superseded the release",
                             "main advanced immediately before activation"})


def report_stage():
    stage = CONTROLLER_STAGE if CONTROLLER_STAGE in CONTROLLER_STAGES else "unknown"
    print("Testing controller refused; stage=" + stage, file=sys.stderr, flush=True)


def report_refusal():
    # Process boundary only: no exception, pathname, signed storage URL,
    # credential, child output or traceback is forwarded to the journal.
    print("testing rollout refused; the previous successful checkpoint remains authoritative", file=sys.stderr)
    report_stage()
    return 1


class ControllerParser(argparse.ArgumentParser):
    def error(self, _message):
        # argparse's default error can include arbitrary malformed arguments.
        report_stage()
        self.exit(2)


class Refused(RuntimeError):
    """Invalid or superseded release."""


class Pending(Refused):
    """Release is not ready; retry on next tick."""


def insist(value, reason):
    if not value:
        raise Refused(reason)


def image_hash(p):
    with p.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


class RejectRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class Github:
    def __init__(self, token):
        self.token = token
        self.client = build_opener(ProxyHandler({}), RejectRedirect())

    def request(self, endpoint):
        insist(endpoint.startswith("/") and not endpoint.startswith("//"), "unsafe REST path")
        return Request(f"https://api.github.com/repos/{REPOSITORY}{endpoint}",
                       headers={"Accept": "application/vnd.github+json",
                                "Authorization": f"Bearer {self.token}",
                                "User-Agent": "roomscanner-testing-source-v2"})

    def data(self, endpoint):
        with self.client.open(self.request(endpoint), timeout=25) as result:
            raw = result.read(12_000_001)
            insist(len(raw) <= 12_000_000, "REST response exceeds limit")
            return json.loads(raw)

    def many(self, endpoint, params, field, limit=1):
        rows = []
        for page in range(1, limit + 1):
            payload = self.data(f"{endpoint}?{urlencode({**params, 'per_page': 100, 'page': page})}")
            results = payload[field]
            rows.extend(results)
            if len(results) < 100 or len(rows) >= payload["total_count"]:
                break
        else:
            if field != "workflow_runs":
                raise Refused(f"too many {field} for bounded verification")
        return rows

    def workflow_id(self):
        payload = self.data("/actions/workflows/main-validation.yml")
        insist(payload["state"] == "active" and payload["path"] == WORKFLOW
                and type(payload["id"]) is int and payload["id"] > 0, "untrusted workflow definition")
        return payload["id"]

    def branch(self):
        branch = self.data("/branches/main")
        insist(branch["name"] == "main" and branch["protected"] is True
                and SHA.fullmatch(branch["commit"]["sha"]), "main is not a protected exact ref")
        return branch["commit"]["sha"]

    def runs(self, workflow, sha):
        query = {"branch": "main", "event": "push"}
        if sha:
            query["head_sha"] = sha
        return self.many(f"/actions/workflows/{workflow}/runs", query, "workflow_runs")

    def jobs(self, run):
        return self.many(f"/actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs",
                         {}, "jobs", limit=3)

    def artifacts(self, run):
        return self.many(f"/actions/runs/{run['id']}/artifacts", {}, "artifacts", limit=3)

    def ancestor(self, base, head):
        insist(SHA.fullmatch(base) and SHA.fullmatch(head) and base != head, "invalid comparison refs")
        compare = self.data(f"/compare/{base}...{head}?per_page=1")
        return compare["merge_base_commit"]["sha"] == base and compare["ahead_by"] > 0

    def download(self, artifact, dest):
        global CONTROLLER_STAGE
        CONTROLLER_STAGE = "artifact-download"
        source = None
        try:
            source = self.client.open(self.request(f"/actions/artifacts/{artifact['id']}/zip"), timeout=30)
        except HTTPError as err:
            if err.code not in (301, 302, 303, 307, 308):
                raise
            try:
                location = err.headers.get("Location", "")
                u = urlsplit(location)
                insist(u.scheme == "https" and not u.username and not u.password and not u.port
                        and not u.fragment and u.hostname and
                        u.hostname.endswith((".blob.core.windows.net", ".actions.githubusercontent.com",
                                             ".githubusercontent.com")),
                        "artifact redirect is not trusted HTTPS storage")
            finally:
                err.close()
            # No authorisation header follows the signed storage redirect.
            source = self.client.open(Request(location, headers={"User-Agent": "roomscanner-testing-source-v2"}),
                                      timeout=60)
        with source, dest.open("xb") as out:
            h = hashlib.sha256()
            total = 0
            while chunk := source.read(1024 * 1024):
                total += len(chunk)
                insist(total <= MAX_BYTES, "artifact is larger than the download limit")
                h.update(chunk)
                out.write(chunk)
        CONTROLLER_STAGE = "artifact-digest"
        insist(f"sha256:{h.hexdigest()}" == artifact["digest"], "GitHub artifact ZIP digest mismatch")


def valid_run(run, workflow):
    return (type(run["id"]) is int and run["id"] > 0 and type(run["run_attempt"]) is int
            and run["run_attempt"] > 0 and run["path"] == WORKFLOW and run["workflow_id"] == workflow
            and run["event"] == "push" and run["head_branch"] == "main"
            and run["status"] == "completed" and run["conclusion"] == "success"
            and all(run[key]["id"] == REPO_ID and run[key]["full_name"] == REPOSITORY
                    for key in ("repository", "head_repository")))


def get_proof(api, run, required=True):
    jobs = api.jobs(run)
    markers = [job for job in jobs if job["name"].startswith("Testing source v2 / ")]
    # A skipped proof alone also occurs when delivery is disabled. Only the
    # selector's successful step on this exact run attempt explains a docs skip.
    reports = [(job["conclusion"], step["conclusion"])
               for job in jobs if job["name"] == "base"
               for step in job.get("steps", []) if step["name"] == "Report documentation-only push"]
    if reports and reports != [("success", "skipped")]:
        insist(reports == [("success", "success")]
               and len(markers) == 1 and markers[0]["conclusion"] == "skipped",
               "ambiguous or unsuccessful documentation-only report")
        return None
    if not required and (not markers or all(job["conclusion"] == "skipped" for job in markers)):
        return None
    insist(len(markers) == 1, "missing or ambiguous testing source proof")
    job = markers[0]
    match = PROOF.fullmatch(job["name"])
    insist(match is not None, "missing or ambiguous testing source proof")
    if not required and job["conclusion"] != "success":
        return None
    step = [x for x in job["steps"] if x["name"] == "Public source-only CI proof"]
    insist(job["conclusion"] == "success" and len(step) == 1 and step[0]["conclusion"] == "success",
           "testing source proof did not succeed")
    base, mask = match[1], int(match[2])
    insist(mask <= FULL and (base != "bootstrap" or mask == FULL), "invalid source selection proof")
    return base, mask


@dataclass(frozen=True)
class Release:
    sha: str
    current: str
    runs: tuple
    images: dict


def newest_run(api, workflow, sha):
    matching = [r for r in api.runs(workflow, sha) if r["head_sha"] == sha]
    if not matching:
        raise Pending("exact main has no canonical push run yet")
    run = max(matching, key=lambda row: row["id"])
    if not valid_run(run, workflow):
        raise Pending("latest canonical attempt for this exact main is not green")
    return run


def resolve(api, workflow, sha, current):
    insist(SHA.fullmatch(sha) and (current == "bootstrap" or SHA.fullmatch(current)), "invalid checkpoint")
    if sha == current:
        return Release(sha, current, (), {})
    tip = sha
    seen = set()
    selected = {}
    chain = []
    for _ in range(MAX_HISTORY):
        if tip == current:
            break
        insist(tip not in seen, "cycle in source proofs")
        seen.add(tip)
        run = newest_run(api, workflow, tip)
        proof = get_proof(api, run)
        if proof is None:
            insist(tip == sha, "runtime proof references a documentation-only base")
            raise Pending("documentation-only main push; Testing checkpoint unchanged")
        base, mask = proof
        chain.append((tip, run["id"], run["run_attempt"], base, mask))
        for bit, unit in enumerate(UNITS):
            if mask & (1 << bit):
                selected.setdefault(unit, (tip, run))
        if base == "bootstrap":
            insist(set(selected) == set(UNITS), "full recovery release incomplete")
            break
        insist(api.ancestor(base, tip), "source proof base is not an ancestor")
        tip = base
    else:
        raise Refused("verified ancestry exceeded the bounded history; build a full protected-main recovery")
    return Release(sha, current, tuple(chain), selected)


def select_artifact(api, run, unit):
    match = [a for a in api.artifacts(run) if a["name"] == f"image-{unit}"]
    insist(len(match) == 1, f"missing or duplicate image artifact for {unit}")
    a = match[0]
    insist(type(a["id"]) is int and a["id"] > 0 and a["expired"] is False
           and DIGEST.fullmatch(a.get("digest") or ""), f"invalid or expired image artifact for {unit}")
    return a


def materialize(zip_path, bundle, unit):
    members = {f"{unit}.sha256", f"{unit}.tar.gz"}
    with ZipFile(zip_path) as z:
        files = z.infolist()
        insist(len(files) == 2 and {f.filename for f in files} == members and
               all(0 < f.file_size <= MAX_BYTES for f in files), "unexpected image artifact entries")
        meta = z.getinfo(f"{unit}.sha256")
        insist(meta.file_size <= 256, "oversized image checksum")
        parts = z.read(meta).decode("ascii").split()
        insist(len(parts) == 2 and re.fullmatch("[0-9a-f]{64}", parts[0]) and
               parts[1] == f"ci-images/{unit}.tar.gz", "invalid image checksum record")
        archive = bundle / f"{unit}.tar.gz"
        with z.open(f"{unit}.tar.gz") as src, archive.open("xb") as out:
            shutil.copyfileobj(src, out, 1024 * 1024)
        insist(image_hash(archive) == parts[0], "image archive checksum mismatch")
        return archive, parts[0]


def image_id(archive, unit, source):
    """Read bounded Docker metadata in isolation; no Docker daemon or tar extraction."""
    records = {}
    manifest = None
    with tarfile.open(archive, "r|gz") as stream:
        for count, f in enumerate(stream):
            insist(count < 80, "too many Docker save records")
            name = f.name.removeprefix("./")
            if not f.isfile() or f.size > 1_000_000:
                continue
            if name == "manifest.json":
                insist(manifest is None, "duplicate docker manifest")
                manifest = json.load(stream.extractfile(f))
            elif CONFIG.fullmatch(name):
                insist(name not in records and len(records) < 40, "duplicate/overfull docker metadata")
                records[name] = stream.extractfile(f).read()
    insist(isinstance(manifest, list) and len(manifest) == 1, "archive must hold exactly one Docker image")
    entry = manifest[0]
    config = entry["Config"].removeprefix("./")
    check = CONFIG.fullmatch(config)
    insist(check is not None and config in records and hashlib.sha256(records[config]).hexdigest() == check[1],
           "Docker config image ID mismatch")
    insist(entry["RepoTags"] == [f"roomscanner/{unit}:ci-{source}"], "wrong Docker image tag")
    info = json.loads(records[config])
    labels = info["config"]["Labels"]
    insist(info["os"] == "linux" and info["architecture"] == "amd64"
           and labels["org.opencontainers.image.source"] == f"https://github.com/{REPOSITORY}"
           and labels["org.opencontainers.image.revision"] == source, "Docker image provenance mismatch")
    return "sha256:" + check[1]


def build_verified_bundle(api, workflow, transport, release, work, key, sign):
    global CONTROLLER_STAGE
    CONTROLLER_STAGE = "bundle-staging"
    sha, current = release.sha, release.current
    bundle = work / sha
    bundle.mkdir(mode=0o700)
    identities = {}
    images = {}
    for unit in sorted(release.images):
        CONTROLLER_STAGE = "artifact-selection"
        source, run = release.images[unit]
        artifact = select_artifact(api, run, unit)
        identities[unit] = (artifact["id"], artifact["digest"])
        archive_zip = work / f"{unit}.zip"
        CONTROLLER_STAGE = "artifact-download"
        api.download(artifact, archive_zip)
        CONTROLLER_STAGE = "artifact-verification"
        archive, compressed_hash = materialize(archive_zip, bundle, unit)
        archive_zip.unlink()
        images[unit] = {"sha256": compressed_hash, "source_revision": source,
                        "id": image_id(archive, unit, source)}
    CONTROLLER_STAGE = "bundle-signing"
    manifest = {"schema": 1, "target": "roomscanner-main-testing",
                "repository": f"https://github.com/{REPOSITORY}", "ref": "refs/heads/main",
                "revision": sha, "base_revision": current, "images": images,
                # Each image's source_revision names the run here that built it.
                "workflow": {"id": workflow, "path": WORKFLOW},
                "runs": [{"revision": revision, "id": run, "attempt": attempt}
                         for revision, run, attempt, _, _ in release.runs]}
    data = bundle / "testing-manifest.json"
    data.write_text(json.dumps(manifest, sort_keys=True, separators=(",", ":")) + "\n")
    sign(key, data, bundle / "testing-manifest.sig")
    CONTROLLER_STAGE = "candidate-revalidation"
    if api.branch() != sha:
        raise Pending("main or installed checkpoint advanced while downloading; discarding bundle")
    CONTROLLER_STAGE = "candidate-current-recheck"
    if transport("--current").strip() != current:
        raise Pending("main or installed checkpoint advanced while downloading; discarding bundle")
    CONTROLLER_STAGE = "candidate-revalidation"
    fresh = resolve(api, workflow, sha, current)
    if fresh.runs != release.runs or any(
            (item["id"], item["digest"]) != identities[unit]
            for unit, (_, run) in fresh.images.items() for item in [select_artifact(api, run, unit)]):
        raise Pending("another run attempt superseded the release")
    if api.branch() != sha:
        raise Pending("main advanced immediately before activation")
    return bundle, images, identities


def require_no_preparation(state):
    # A missing hold is the normal installation. An unreadable, partial or
    # complete preparation cannot be assumed empty or released by a poll.
    try:
        (state / PREPARATION).lstat()
    except FileNotFoundError:
        return
    raise Refused("Testing rehearsal preparation requires operator disposition")


def sync_directory(path):
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def retain_preparation(hold, bundle, release, identities):
    # Same private filesystem: the durable folder itself is the hold; a
    # completion file is written only after the exact signed bytes are retained.
    # Never try to resume/re-sign/clear an interrupted preparation automatically.
    signature = bundle / "testing-manifest.sig"
    insist(signature.is_file() and signature.stat().st_size > 0,
           "prepared candidate signature missing")
    record = {"schema": 1, "target": "roomscanner-main-testing",
              "base_revision": release.current, "revision": release.sha,
              "manifest_sha256": image_hash(bundle / "testing-manifest.json"),
              "signature_sha256": image_hash(signature),
              "artifacts": {unit: {"id": identifier, "digest": digest}
                            for unit, (identifier, digest) in identities.items()}}
    for path in bundle.iterdir():
        with path.open("r+b") as stream:
            os.fsync(stream.fileno())
    sync_directory(bundle)
    temporary_parent = bundle.parent
    bundle.rename(hold / release.sha)
    sync_directory(temporary_parent)
    sync_directory(hold)
    pending = hold / "prepared.pending"
    with pending.open("x", encoding="utf-8") as out:
        json.dump(record, out, sort_keys=True, separators=(",", ":"))
        out.write("\n")
        out.flush()
        os.fsync(out.fileno())
    pending.rename(hold / "prepared.json")
    sync_directory(hold)
    return record


def poll(api, workflow, transport, state, key, sign, *, prepare=False):
    global CONTROLLER_STAGE
    # main() holds the existing controller lock for both modes.
    CONTROLLER_STAGE = "preparation-hold"
    require_no_preparation(state)
    CONTROLLER_STAGE = "workflow-identity"
    insist(api.workflow_id() == workflow, "installed workflow identity no longer matches GitHub")
    CONTROLLER_STAGE = "protected-main"
    sha = api.branch()
    CONTROLLER_STAGE = "guest-current"
    current = transport("--current").strip()
    CONTROLLER_STAGE = "source-proof"
    release = resolve(api, workflow, sha, current)
    if prepare:
        # This is the scoped #389 replacement proposal, not bootstrap or a
        # general accepted-release rollback. Actual changed IDs and baseline
        # configuration still need independent guest-side verification.
        insist(current != "bootstrap" and release.runs and REGISTRY_CLIENTS <= release.images.keys(),
               "preparation requires signed images for all seven registry clients against an active baseline")
        CONTROLLER_STAGE = "bundle-staging"
        hold = state / PREPARATION
        hold.mkdir(mode=0o700)
        sync_directory(state)
        with TemporaryDirectory(prefix="candidate-", dir=hold) as tmp:
            bundle, _, identities = build_verified_bundle(api, workflow, transport, release, Path(tmp), key, sign)
            CONTROLLER_STAGE = "preparation-retention"
            record = retain_preparation(hold, bundle, release, identities)
        return f"testing prepared (not applied) {sha} from {current}; manifest sha256 {record['manifest_sha256']}"
    if not release.runs:
        return "already on exact main"
    CONTROLLER_STAGE = "bundle-staging"
    with TemporaryDirectory(prefix="candidate-", dir=state) as tmp:
        bundle, images, _ = build_verified_bundle(api, workflow, transport, release, Path(tmp), key, sign)
        CONTROLLER_STAGE = "transport-apply"
        transport("--source-sha", sha, "--bundle", str(bundle))
        CONTROLLER_STAGE = "transport-confirmation"
        insist(transport("--current").strip() == sha, "transport returned without verified activation")
    return f"testing applied {sha} ({len(images)} changed app images)"


def sign_manifest(key, data, signature):
    subprocess.run(["/usr/bin/openssl", "dgst", "-sha256", "-sign", str(key),
                    "-out", str(signature), str(data)], check=True, capture_output=True)


def transport_cmd(*args):
    return subprocess.check_output([ADAPTER, *args], timeout=TRANSPORT_LIMIT, text=True,
                                   stderr=subprocess.PIPE, env={"PATH": "/usr/bin:/bin"})


@contextmanager
def locked(path):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w"):
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def main():
    global CONTROLLER_STAGE
    CONTROLLER_STAGE = "arguments"
    parser = ControllerParser()
    parser.add_argument("--workflow-id", type=int, required=True)
    parser.add_argument("--state-dir", type=Path, required=True)
    args = parser.parse_args()
    CONTROLLER_STAGE = "public-source-gate"
    if os.environ.get("ROOMSCANNER_PUBLIC_SOURCE_AUDITED") != "true":
        print("controller disabled until existing public artifact content is reviewed", file=sys.stderr)
        report_stage()
        return 1
    # The existing root-owned poll.env selects the reviewed preparation-only
    # invocation during a maintenance window. Neither a manifest nor the
    # ordinary SSH intake can select it. This does not authorize a rehearsal.
    CONTROLLER_STAGE = "preparation-mode"
    mode = os.environ.get("ROOMSCANNER_TESTING_REHEARSAL_PREPARE_ONLY", "false")
    if mode not in ("true", "false"):
        report_stage()
        raise SystemExit("invalid Testing preparation mode")
    try:
        CONTROLLER_STAGE = "credential-setup"
        creds = Path(os.environ["CREDENTIALS_DIRECTORY"])
        token = (creds / "github-read-token").read_text().strip()
        insist(token and not re.search(r"\s", token), "GitHub read credential unavailable")
        os.umask(0o077)
    except Exception:
        return report_refusal()
    try:
        CONTROLLER_STAGE = "controller-lock"
        with locked(args.state_dir / "testing.lock"):
            CONTROLLER_STAGE = "controller-startup"
            print(poll(Github(token), args.workflow_id, transport_cmd, args.state_dir,
                       creds / "testing-signing-key", sign_manifest, prepare=mode == "true"))
    except Pending as error:
        reason = str(error)
        print("waiting: " + (reason if reason in WAITING_REASONS else "release pending"))
        if mode == "true":
            return 1  # An operator preparation did not complete; not a successful service run.
    except BlockingIOError:
        print("waiting: controller lock or local resource busy")
        if mode == "true":
            return 1
    except Exception:
        return report_refusal()
    return 0


if __name__ == "__main__":
    sys.exit(main())
