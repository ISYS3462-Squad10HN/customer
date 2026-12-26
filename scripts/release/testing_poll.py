"""Testing-only pull controller. Install this reviewed copy, never a run's checkout."""
import argparse
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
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
from typing import Callable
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
TARGET = "roomscanner-main-testing"
FIXTURE_LABEL = "io.roomscanner.fixture"
REGISTRY_MANIFESTS = "registry-manifests"
ACCEPTANCE_LIFETIME = timedelta(days=14)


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
    return named_artifact(api, run, f"image-{unit}")


def named_artifact(api, run, name):
    match = [a for a in api.artifacts(run) if a["name"] == name]
    insist(len(match) == 1, f"missing or duplicate artifact {name}")
    a = match[0]
    insist(type(a["id"]) is int and a["id"] > 0 and a["expired"] is False
           and DIGEST.fullmatch(a.get("digest") or ""), f"invalid or expired artifact {name}")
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


def inspect_image(archive, unit, source):
    """Return the image ID and whether it is a fixture build. Uses no Docker daemon or tar extraction."""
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
    return "sha256:" + check[1], FIXTURE_LABEL in labels


def registry_manifests(api, run, scratch):
    """Read the registry manifests of the images that this main run published, by component."""
    if not any(artifact["name"] == REGISTRY_MANIFESTS for artifact in api.artifacts(run)):
        return {}
    path = scratch / f"{REGISTRY_MANIFESTS}-{run['id']}.zip"
    api.download(named_artifact(api, run, REGISTRY_MANIFESTS), path)
    with ZipFile(path) as z:
        files = z.infolist()
        insist(len({f.filename for f in files}) == len(files)
               and {f.filename for f in files} <= {f"{unit}.json" for unit in UNITS}
               and all(0 < f.file_size <= 1_000_000 for f in files), "unexpected registry manifest entries")
        return {f.filename.removesuffix(".json"): z.read(f) for f in files}


def acceptance_records(api, release, inspected, scratch):
    """Describe each deployed image that a release could promote. Fixture builds never qualify."""
    published = {}
    records = []
    for unit, (source, run) in sorted(release.images.items()):
        config_id, fixture = inspected[unit]
        if fixture:
            continue
        if run["id"] not in published:
            published[run["id"]] = registry_manifests(api, run, scratch)
        manifest = published[run["id"]].get(unit)
        if manifest is None:
            print(f"{unit} has no registry copy from its main run, so it cannot be accepted", file=sys.stderr)
            continue
        # The digest is the hash of these bytes, so they prove which image the registry holds.
        insist(json.loads(manifest)["config"]["digest"] == config_id, f"registry holds a different image for {unit}")
        records.append({"schema": 1, "target": TARGET, "repository": f"https://github.com/{REPOSITORY}",
                        "component": unit, "source_revision": source,
                        "image": f"ghcr.io/{REPOSITORY.lower()}-{unit}",
                        "registry_digest": "sha256:" + hashlib.sha256(manifest).hexdigest(),
                        "image_config_id": config_id, "testing_revision": release.sha,
                        "build_run": {"id": run["id"], "attempt": run["run_attempt"]}})
    return records


@dataclass(frozen=True)
class Acceptances:
    """Signs what a poll just deployed. Records stay in the state folder until they are delivered.

    The records are saved before activation, so a lost answer or a failed write does not lose the acceptance.
    They count only once the guest reports that revision as its healthy state, so a failed update gets nothing.
    """

    state: Path
    folder: Path
    key: Path
    sign: Callable
    now: Callable = lambda: datetime.now(timezone.utc)

    @property
    def pending(self):
        return self.state / "pending.json"

    def read_pending(self):
        """Return the revision and records that a deployment saved. A damaged file only loses that recovery."""
        try:
            saved = json.loads(self.pending.read_text())
            revision, records = saved["revision"], saved["records"]
            if not (isinstance(records, list) and all(isinstance(record, dict) for record in records)):
                raise ValueError("records must be a list of objects")
            return revision, records
        except FileNotFoundError:
            return None, []
        except (OSError, ValueError, KeyError, TypeError) as error:
            print(f"{self.pending.name} not readable ({type(error).__name__})", file=sys.stderr)
            return None, []

    def prepare(self, revision, records):
        saved_revision, saved = self.read_pending()
        # A replay reports only the revision. With two different sets it cannot tell which images Testing runs.
        if saved_revision == revision and without_run(saved) != without_run(records):
            records = []
        try:
            self.pending.unlink(missing_ok=True)
            self.save({"revision": revision, "records": records}, self.pending)
        except OSError as error:
            print(f"acceptance not prepared ({type(error).__name__})", file=sys.stderr)

    def recover(self, current):
        """Accept what an earlier poll deployed when the guest now reports that revision as healthy."""
        revision, records = self.read_pending()
        if revision == current:
            self.accept(revision, records)

    def accept(self, revision, records):
        now = self.now()
        times = {"accepted_at": utc(now), "expires_at": utc(now + ACCEPTANCE_LIFETIME)}
        try:
            if records:
                self.save([{**record, **times} for record in records], self.state / f"accepted-{revision}.json")
            self.pending.unlink(missing_ok=True)
        except OSError as error:
            print(f"acceptance not recorded ({type(error).__name__}); the next poll will retry", file=sys.stderr)

    def save(self, content, path):
        partial = self.state / f"partial-{path.name}"
        partial.write_text(json.dumps(content))
        partial.replace(path)

    def deliver_waiting(self):
        """Testing itself is healthy, so a missing folder or a damaged file must not stop its deployments."""
        for waiting in sorted(self.state.glob("accepted-*.json")):
            try:
                for record in json.loads(waiting.read_text()):
                    self.deliver(record)
                waiting.unlink()
            except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
                print(f"{waiting.name} not delivered ({type(error).__name__}); the next poll will retry",
                      file=sys.stderr)

    def deliver(self, record):
        name = f"testing-acceptance-{record['component']}-{record['source_revision']}.json"
        with TemporaryDirectory(prefix=".incoming-", dir=self.folder) as tmp:
            data, signature = Path(tmp) / name, Path(tmp) / f"{name}.sig"
            data.write_text(json.dumps(record, sort_keys=True, separators=(",", ":")) + "\n")
            self.sign(self.key, data, signature)
            # The record goes last, so a reader that finds one always finds its signature.
            for path in (signature, data):
                path.chmod(0o644)
                path.replace(self.folder / path.name)


def without_run(records):
    """A re-run can deliver the same images again, so only the run may differ."""
    return [{key: value for key, value in record.items() if key != "build_run"} for record in records]


def utc(moment):
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")


def poll(api, workflow, transport, state, key, sign, acceptances=None):
    insist(api.workflow_id() == workflow, "installed workflow identity no longer matches GitHub")
    sha = api.branch()
    current = transport("--current").strip()
    if acceptances:
        acceptances.recover(current)
        acceptances.deliver_waiting()
    release = resolve(api, workflow, sha, current)
    if not release.runs:
        return "already on exact main"
    identities = {}
    with TemporaryDirectory(prefix="candidate-", dir=state) as tmp:
        bundle = Path(tmp) / sha
        bundle.mkdir(mode=0o700)
        images = {}
        inspected = {}
        for unit in sorted(release.images):
            source, run = release.images[unit]
            artifact = select_artifact(api, run, unit)
            identities[unit] = (artifact["id"], artifact["digest"])
            archive_zip = Path(tmp) / f"{unit}.zip"
            api.download(artifact, archive_zip)
            archive, compressed_hash = materialize(archive_zip, bundle, unit)
            archive_zip.unlink()
            inspected[unit] = inspect_image(archive, unit, source)
            images[unit] = {"sha256": compressed_hash, "source_revision": source, "id": inspected[unit][0]}
        records = acceptance_records(api, release, inspected, Path(tmp)) if acceptances else []
        manifest = {"schema": 1, "target": TARGET,
                    "repository": f"https://github.com/{REPOSITORY}", "ref": "refs/heads/main",
                    "revision": sha, "base_revision": current, "images": images,
                    # Each image's source_revision names the run here that built it.
                    "workflow": {"id": workflow, "path": WORKFLOW},
                    "runs": [{"revision": revision, "id": run, "attempt": attempt}
                             for revision, run, attempt, _, _ in release.runs]}
        data = bundle / "testing-manifest.json"
        data.write_text(json.dumps(manifest, sort_keys=True, separators=(",", ":")) + "\n")
        sign(key, data, bundle / "testing-manifest.sig")
        if api.branch() != sha or transport("--current").strip() != current:
            raise Pending("main or installed checkpoint advanced while downloading; discarding bundle")
        fresh = resolve(api, workflow, sha, current)
        if fresh.runs != release.runs or any(
                (item["id"], item["digest"]) != identities[unit]
                for unit, (_, run) in fresh.images.items() for item in [select_artifact(api, run, unit)]):
            raise Pending("another run attempt superseded the release")
        if api.branch() != sha:
            raise Pending("main advanced immediately before activation")
        if acceptances:
            acceptances.prepare(sha, records)
        transport("--source-sha", sha, "--bundle", str(bundle))
        insist(transport("--current").strip() == sha, "transport returned without verified activation")
        if acceptances:
            acceptances.accept(sha, records)
            acceptances.deliver_waiting()
    return f"testing applied {sha} ({len(images)} changed app images)"


def sign_manifest(key, data, signature):
    subprocess.run(["/usr/bin/openssl", "dgst", "-sha256", "-sign", str(key),
                    "-out", str(signature), str(data)], check=True)


def transport_cmd(*args):
    return subprocess.check_output([ADAPTER, *args], timeout=900, text=True,
                                   env={"PATH": "/usr/bin:/bin"})


@contextmanager
def locked(path):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w"):
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--workflow-id", type=int, required=True)
    parser.add_argument("--state-dir", type=Path, required=True)
    args = parser.parse_args()
    if os.environ.get("ROOMSCANNER_PUBLIC_SOURCE_AUDITED") != "true":
        raise SystemExit("controller disabled until existing public artifact content is reviewed")
    creds = Path(os.environ["CREDENTIALS_DIRECTORY"])
    token = (creds / "github-read-token").read_text().strip()
    insist(token and not re.search(r"\s", token), "GitHub read credential unavailable")
    os.umask(0o077)
    folder = os.environ.get("ROOMSCANNER_ACCEPTANCE_DIR")
    acceptances = Acceptances(args.state_dir, Path(folder), creds / "testing-acceptance-key",
                              sign_manifest) if folder else None
    try:
        with locked(args.state_dir / "testing.lock"):
            print(poll(Github(token), args.workflow_id, transport_cmd, args.state_dir,
                       creds / "testing-signing-key", sign_manifest, acceptances))
    except (Pending, BlockingIOError) as error:
        print(f"waiting: {error}")
    except (Refused, OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
        # Do not log authentication headers, signed storage URLs, or adapter output.
        print("testing rollout refused; the previous successful checkpoint remains authoritative", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
