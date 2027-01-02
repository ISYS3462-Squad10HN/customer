"""Production pull controller: deploy the newest published release of each service.

Install this reviewed copy next to testing_poll.py. Never run a release's checkout.
"""
import argparse
from collections.abc import Callable, Iterable
from contextlib import contextmanager
from functools import partial
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory, TemporaryFile
from threading import Timer
import time
from typing import BinaryIO, NamedTuple, Protocol
from urllib.request import Request, urlopen
from zipfile import ZipFile

from production_public_smoke import PublicSmokeError, check as public_smoke
from testing_poll import (DIGEST, MAX_BYTES, REPO_ID, REPOSITORY, SHA, UNITS, Github, Pending, Refused,
                          insist, locked, sign_manifest)

HOSTS = {
    "backend-a": ("identity-service", "discovery-service", "commerce-service", "review-service"),
    "backend-b": ("identity-service", "event-service", "notification-service", "review-service"),
    "infra": ("service-registry", "api-gateway"),
    "web": ("web",),
}
# Services register with the registry, and web calls them through the gateway.
ORDER = ("service-registry", "identity-service", "discovery-service", "commerce-service", "event-service",
         "notification-service", "review-service", "api-gateway", "web")
RELEASE_WORKFLOW = ".github/workflows/release.yml"
# Waits for a person's approval in GitHub and signs it. The image is transferred privately.
APPROVAL_WORKFLOW = ".github/workflows/production-approval.yml"
APPROVAL_EVENTS = ("workflow_run", "workflow_dispatch")
OPERATOR_CONFIGURATION = Path("/etc/roomscanner-production-controller")
NUMBER = "(0|[1-9][0-9]{0,8})"
VERSION = re.compile(rf"v{NUMBER}\.{NUMBER}\.{NUMBER}")
MAX_RELEASE_PAGES = 10
# A refused release is a large download, so it is not tried again at every check.
RETRY_SECONDS = 600
COMPATIBILITY = re.compile(r"(?mi)^compatibility:(.*)$")
MAX_ALERT = 1900
MAX_RECORD = 8192
MAX_MANIFEST = 65536
MAX_ATTESTATION = 4 * 1024**2
# A server may first finish an earlier rollback. Applying also covers the upload and its own rollback.
CURRENT_SECONDS = 900
APPLY_SECONDS = 2700


class ApplyFailed(Refused):
    """A server did not confirm a deployment, so its state is unknown until it reports again."""


class Part(NamedTuple):
    size: int
    open: Callable[[], BinaryIO]


def version_key(version):
    match = VERSION.fullmatch(version)
    insist(match, "invalid version")
    return tuple(map(int, match.groups()))


class ReleaseGithub(Github):
    def release_runs(self, tag):
        return self.many("/actions/workflows/release.yml/runs", {"event": "release", "branch": tag}, "workflow_runs")

    def download(self, artifact, destination):
        raise Refused("public deployment archive download is forbidden on Production")


class PrivateCandidate(NamedTuple):
    """Receipt fields supplied by the independently authorized private handoff.

    Its commissioned producer must independently authenticate the receipt and
    verify both signatures for the exact release and current approval, then bind
    these fields to the archive bytes. This tuple is not itself an approval,
    signature, or handoff protocol; no untrusted producer may supply it.
    """
    release_run: int
    release_attempt: int
    approval_run: int
    image_digest: str
    archive_digest: str
    archive_size: int


class PrivateCandidateSource(Protocol):
    """Local private input only. The commissioned adapter must authenticate the
    producer and enforce the approved boundary, expiry and immutable receipt.
    It may not discover or fetch a public deployment archive.
    """
    def candidates(self, release_run: int, release_attempt: int) -> Iterable[PrivateCandidate]: ...

    def stage(self, receipt: PrivateCandidate, destination: Path) -> None: ...


def private_candidate_source():
    # No independently authorized producer-to-controller bundle interface is
    # commissioned yet. Do not invent a path, grant access, or use GitHub as a fallback.
    raise Refused("the authorized private candidate source is not commissioned")


def poll(api, servers, state, key, sign, public_check, only=None, *, private_source: PrivateCandidateSource):
    """Return a line per service that needed attention, and whether all is well."""
    public_hold = state / "public-smoke.halted"
    if public_hold.exists():
        # The existing current request reconciles an already authorized, unfinished guest operation.
        # The operator may need this after clearing a repaired guest stop; a public hold never sends
        # a new release request, signs a release, or clears itself.
        _, stopped = server_reports(servers)
        return ["public authenticated check: deployment is held pending operator review", *stopped], False
    current, stopped = server_reports(servers)
    if stopped:
        return [*stopped, "no release is deployed until every server reports that it is not stopped"], False
    messages = [f"rehearsal: only {only} is checked"] if only else []
    releases = published_releases(api)
    uneven = uneven_services(current)
    messages += uneven.values()
    healthy = not uneven
    for component in ORDER:
        if public_hold.exists():
            return [*messages, "public authenticated check: deployment is held pending operator review"], False
        if component not in releases or only not in (None, component) or (uneven and component not in uneven):
            continue
        version = max(releases[component], key=version_key)
        refusal = state / f"{component}.refused"
        try:
            roles = outdated(component, version, current)
            if roles:
                check_compatibility(releases[component], version, [current[role][component] for role in roles])
                raise_recent_refusal(refusal, version)
                deploy(api, servers, (component, version, roles), state, current, partial(sign, key),
                       public_check, private_source)
                messages.append(f"deployed {component} {version} to {', '.join(roles)}")
        except PublicSmokeError as error:
            return [*messages, str(error)], False
        except Pending as error:
            messages.append(f"waiting: {component} {version}: {error}")
        except ApplyFailed as error:
            reason = f"{error}. It is tried again every {RETRY_SECONDS // 60} minutes"
            messages.append(f"refused: {component} {version}: {reason}")
            healthy = False
            refusal.write_text(f"{version}\n{reason}")
            # The server may have failed to roll back, so ask before anything else is deployed.
            current, stopped = server_reports(servers)
            uneven = uneven_services(current)
            if stopped or uneven:
                return [*dict.fromkeys([*messages, *stopped, *uneven.values()])], False
        except Refused as error:
            messages.append(f"refused: {component} {version}: {error}")
            healthy = False
        except Exception as error:
            # One damaged download must not stop the other services.
            # The error text may hold a signed storage URL, so name only its type.
            messages.append(f"failed: {component} {version}: {type(error).__name__}")
            healthy = False
    return messages, healthy


def raise_recent_refusal(refusal, version):
    if refusal.exists() and time.time() - refusal.stat().st_mtime < RETRY_SECONDS:
        refused, _, reason = refusal.read_text().partition("\n")
        insist(refused != version, reason)


def uneven_services(current):
    """Describe each service whose servers run different versions. The other services wait until they match."""
    versions = {component: {services[component]["version"] for services in current.values() if component in services}
                for component in ORDER}
    return {component: f"held: servers run different versions of {component}, so no other service is deployed"
            for component, found in versions.items() if len(found) > 1}


def check_compatibility(releases, version, installed):
    """Refuse a release that must ship together with another one, or that would skip over such a release."""
    oldest = min(version_key(service["version"]) for service in installed)
    unclear = sorted((name for name, notes in releases.items()
                      if oldest < version_key(name) <= version_key(version) and not rolls_out_alone(notes)),
                     key=version_key)
    insist(not unclear, f"the notes of {', '.join(unclear)} do not say 'Compatibility: rolling-compatible'; "
                        "roll it out by hand in a reviewed order")


def rolls_out_alone(notes):
    return [value.strip().lower() for value in COMPATIBILITY.findall(notes or "")] == ["rolling-compatible"]


def server_reports(servers):
    """Ask every server for its versions, and list the ones that are stopped or cannot say."""
    current, stopped = {}, []
    for role in HOSTS:
        try:
            report = servers.current(role)
        except (Refused, OSError, ValueError, subprocess.SubprocessError):
            stopped.append(f"{role}: server did not report its state")
            continue
        current[role] = report["services"]
        if report["halted"] is not None:
            stopped.append(f"{role}: stopped: {report['halted']}")
    return current, stopped


def published_releases(api):
    """Return the notes of every stable release, by service and version."""
    found = {}
    for page in range(1, MAX_RELEASE_PAGES + 1):
        releases = api.data(f"/releases?per_page=100&page={page}")
        for release in releases:
            component, _, version = release["tag_name"].partition("/")
            if release["draft"] or release["prerelease"] or component not in UNITS or not VERSION.fullmatch(version):
                continue
            found.setdefault(component, {})[version] = release["body"]
        if len(releases) < 100:
            return found
    raise Refused("too many releases to verify the newest version")


def outdated(component, version, current):
    """List the servers that need this version, or refuse when one cannot take it."""
    installed = {role: services[component] for role, services in current.items() if component in services}
    behind = [role for role, service in installed.items() if version_key(service["version"]) < version_key(version)]
    failed = [role for role in behind if installed[role]["failed"] == version]
    insist(not failed, f"it failed on {', '.join(failed)} and was rolled back; publish a newer release")
    return behind


def deploy(api, servers, target, state, current, sign, public_check, private_source):
    component, version, roles = target
    run = release_run(api, f"{component}/{version}")
    for role in roles:
        deployed = current[role][component]["commit"]
        insist(deployed == run["head_sha"] or api.ancestor(deployed, run["head_sha"]),
               f"its commit does not include the one deployed on {role}")
    receipt = candidate(api, run, private_source)
    # Avoid staging a large private candidate while the public prerequisite is unavailable.
    # The per-replica check immediately before sending the request still applies.
    check_public(public_check, "before deployment candidate staging", component, roles[0])
    with TemporaryDirectory(prefix="release-", dir=state) as temp:
        temp = Path(temp)
        path = temp / "candidate.zip"
        private_source.stage(receipt, path)
        with verified_archive(path, receipt) as archive:
            record = candidate_record(archive, run, (component, version))
            insist(record["digest"] == receipt.image_digest, "private receipt does not match the candidate digest")
            image = image_parts(archive, record["digest"])
            started = False
            try:
                for role in roles:
                    request, signature = temp / "request.json", temp / "request.sig"
                    request.write_text(json.dumps({"schema": 2, "target": "roomscanner-production", "role": role,
                                                   **record}, sort_keys=True))
                    sign(request, signature)
                    parts = [*map(file_part, (request, signature)), *image]
                    check_public(public_check, "before deployment", component, role)
                    # Persist intent first: an interrupted controller must not forget an unverified post-check.
                    hold = state / "public-smoke.halted"
                    previous = {name: current[role][component][name] for name in ("version", "commit")}
                    persist_public_hold(hold, {
                        "role": role, "component": component,
                        "previous": previous,
                        "candidate": {name: record[name] for name in ("version", "commit", "digest")},
                    })
                    started = True
                    try:
                        servers.apply(role, parts)
                    except Exception:
                        # "current" reconciles any unfinished guest rollback. Ask before checking the public
                        # journey, or it could pass while the guest is still replacing the container.
                        try:
                            report = servers.current(role)
                            recovered = report["services"][component]
                            expected = (previous, {name: record[name] for name in ("version", "commit")})
                            insist(report["halted"] is None and
                                   {name: recovered[name] for name in ("version", "commit")} in expected,
                                   "guest recovery is unverified")
                        except Exception:
                            raise PublicSmokeError(f"{component} on {role}: guest recovery is unverified; "
                                                   "public deployment remains held") from None
                        check_public(public_check, "after failed apply or rollback", component, role)
                        # "current" reports the saved revision, not a positive local smoke result. A
                        # rejection before any guest journal was created can report that same revision
                        # while its running digest, service health or authenticated local path is wrong.
                        # Only a successful apply acknowledgement provides that local proof here.
                        # Keep the durable hold for the existing authorized recovery procedure.
                        raise PublicSmokeError(f"{component} on {role}: apply failed; "
                                               "local recovery needs operator verification; "
                                               "deployment remains held") from None
                    check_public(public_check, "after deployment", component, role)
                    clear_public_hold(hold)
            except (ApplyFailed, PublicSmokeError):
                raise
            except Exception as error:
                if not started:
                    raise
                # A previous replica may already have changed. Reconcile before continuing.
                raise ApplyFailed(f"rollout interrupted on {role}: {type(error).__name__}") from error


def sync_directory(path):
    fd = os.open(path, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0))
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def persist_public_hold(hold, record):
    """Persist intent, including both expected revisions, before any remote apply request."""
    try:
        # Exclusive creation cannot overwrite a previous hold. A failure leaves the marker, even
        # if it is incomplete. If creation itself fails, no new request is sent or retried this tick.
        with hold.open("x", encoding="utf-8") as output:
            output.write(json.dumps(record, sort_keys=True) + "\n")
            output.flush()
            os.fsync(output.fileno())
        # A file sync alone does not make the new directory entry durable across a restart.
        sync_directory(hold.parent)
    except OSError:
        raise PublicSmokeError("could not persist the public verification hold; no release sent") from None


def clear_public_hold(hold):
    try:
        hold.unlink()
        sync_directory(hold.parent)
    except OSError:
        raise PublicSmokeError("could not clear the public authenticated check record; delivery stopped") from None


def check_public(check, phase, component, role):
    try:
        check()
    except Exception:
        # Never include probe output, account details or transport exception text in the journal or alert.
        raise PublicSmokeError(f"{component} on {role}: public authenticated check failed {phase}") from None


def release_run(api, tag):
    runs = [run for run in api.release_runs(tag) if run["head_branch"] == tag]
    if not runs:
        raise Pending("its release build has not started")
    run = max(runs, key=lambda row: row["id"])
    insist(run["path"] == RELEASE_WORKFLOW and run["event"] == "release" and SHA.fullmatch(run["head_sha"])
           and all(run[key]["id"] == REPO_ID and run[key]["full_name"] == REPOSITORY
                   for key in ("repository", "head_repository")), "untrusted release build")
    if run["status"] != "completed":
        raise Pending("its release build is still running")
    insist(run["conclusion"] == "success", "its release build did not succeed")
    insist(on_main(api, run["head_sha"]), "its commit is not on reviewed main")
    return run


def candidate(api, run, private_source):
    """Select an authorized private receipt bound to the exact newest release attempt."""
    matches = [receipt for receipt in private_source.candidates(run["id"], run["run_attempt"])
               if (isinstance(receipt, PrivateCandidate)
                   and all(type(number) is int and number > 0 for number in (
                       receipt.release_run, receipt.release_attempt, receipt.approval_run, receipt.archive_size))
                   and receipt.release_run == run["id"] and receipt.release_attempt == run["run_attempt"]
                   and receipt.archive_size <= MAX_BYTES
                   and DIGEST.fullmatch(str(receipt.archive_digest))
                   and DIGEST.fullmatch(str(receipt.image_digest))
                   and verified_on_main(api, receipt.approval_run))]
    if not matches:
        raise Pending("the exact current release has no authorized private candidate")
    newest = max(matches, key=lambda receipt: receipt.approval_run)
    insist(all(receipt == newest for receipt in matches if receipt.approval_run == newest.approval_run),
           "conflicting private receipts for the same approval run")
    return newest


def verified_on_main(api, run_id):
    # A private archive's name alone proves nothing about the approval.
    run = api.data(f"/actions/runs/{int(run_id)}")
    return (run["id"] == run_id and run["path"] == APPROVAL_WORKFLOW and run["event"] in APPROVAL_EVENTS
            and run["head_branch"] == "main" and run["status"] == "completed" and run["conclusion"] == "success"
            and run["run_attempt"] == 1
            and all(run[key]["id"] == REPO_ID for key in ("repository", "head_repository"))
            and on_main(api, run["head_sha"]))  # A tag can be named main too.


@contextmanager
def verified_archive(path, receipt):
    """Parse only an anonymous controller-owned snapshot of the verified bytes."""
    # The provider stages a new file in the controller's private temporary directory.
    # A retained writer could still change that inode, even without permission changes.
    # Stream a bounded copy into a separate anonymous temporary file that is never
    # supplied to the provider. Hash exactly the bytes copied, not a mutable source
    # we will later read again. Neither the whole archive nor its layers live in RAM.
    # Never follow a link or block on a special file. Production runs on Linux.
    with TemporaryFile(mode="w+b", dir=path.parent) as snapshot:
        with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as staged:
            info = os.fstat(staged.fileno())
            insist(stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid()
                   and not info.st_mode & 0o077 and info.st_nlink == 1
                   and info.st_size == receipt.archive_size,
                   "private candidate archive is unprotected or its size does not match its receipt")
            digest = hashlib.sha256()
            size = 0
            for chunk in iter(lambda: staged.read(1024 ** 2), b""):
                size += len(chunk)
                insist(size <= receipt.archive_size, "private candidate archive size exceeds its receipt")
                insist(snapshot.write(chunk) == len(chunk), "private candidate snapshot is incomplete")
                digest.update(chunk)
            insist(size == receipt.archive_size and "sha256:" + digest.hexdigest() == receipt.archive_digest,
                   "private candidate archive checksum mismatch")
        snapshot.flush()
        snapshot.seek(0)
        with ZipFile(snapshot) as archive:
            yield archive

def on_main(api, commit):
    main = api.branch()
    return commit == main or api.ancestor(commit, main)


def candidate_record(archive, run, release):
    component, version = release
    record = json.loads(read_small(archive, "candidate.json", MAX_RECORD))["record"]
    expected = {"component": component, "version": version, "commit": run["head_sha"],
                "image": f"ghcr.io/isys3462-squad10hn/customer-{component}", "digest": record["digest"]}
    insist(DIGEST.fullmatch(str(record["digest"])) and all(record[key] == value for key, value in expected.items()),
           "verified candidate does not match its tag and commit")
    return expected


def image_parts(archive, digest):
    """List what a server needs, in the order it reads them: manifest, attestation, approval, then each image part."""
    evidence = "evidence/" + digest.removeprefix("sha256:")
    manifest = read_small(archive, f"{evidence}.manifest", MAX_MANIFEST)
    insist("sha256:" + hashlib.sha256(manifest).hexdigest() == digest, "manifest is not the released digest")
    attestation = read_small(archive, f"{evidence}.jsonl", MAX_ATTESTATION)
    approval = read_small(archive, f"{evidence}.approval.json", MAX_ATTESTATION)
    content = json.loads(manifest)
    parts = [Part(len(data), partial(io.BytesIO, data)) for data in (manifest, attestation, approval)]
    for part in dict.fromkeys((part["digest"], part["size"]) for part in (content["config"], *content["layers"])):
        name = "image/" + part[0].removeprefix("sha256:")
        insist(name in archive.namelist() and archive.getinfo(name).file_size == part[1], "image is incomplete")
        parts.append(Part(part[1], partial(archive.open, name)))
    return parts


def read_small(archive, name, limit):
    insist(name in archive.namelist() and 0 < archive.getinfo(name).file_size <= limit, f"unusable {Path(name).name}")
    return archive.read(name)


def file_part(path):
    return Part(path.stat().st_size, partial(path.open, "rb"))


class SshServers:
    """Each server accepts one forced command; the request travels on standard input."""

    def __init__(self, command):
        self.command = command

    def current(self, role):
        answer = subprocess.run(self.command(role), input=b"current\n", stdout=subprocess.PIPE,
                                timeout=CURRENT_SECONDS, check=True).stdout
        insist(len(answer) <= 4096, "oversized version report")
        report = json.loads(answer)
        insist(isinstance(report, dict) and set(report) == {"halted", "services"}
               and set(report["services"]) == set(HOSTS[role]), "unexpected services in version report")
        for service in report["services"].values():
            version_key(service["version"])
            insist(SHA.fullmatch(str(service["commit"])), "invalid commit in version report")
            if service["failed"] is not None:
                version_key(service["failed"])
        return report

    def apply(self, role, parts):
        with subprocess.Popen(self.command(role), stdin=subprocess.PIPE, stdout=subprocess.DEVNULL) as link:
            deadline = Timer(APPLY_SECONDS, link.kill)  # Also ends a write that the server never reads.
            deadline.start()
            try:
                with link.stdin as request:
                    # The attested manifest states the size of every later part.
                    request.write(b"apply %d %d %d %d %d\n" % tuple(part.size for part in parts[:5]))
                    for part in parts:
                        with part.open() as source:
                            shutil.copyfileobj(source, request, 1024**2)
            except BrokenPipeError:
                pass  # The server refused early or was given up; the exit status below says so.
            finally:
                status = link.wait()
                deadline.cancel()
        if status:
            raise ApplyFailed(f"{role} did not accept it; the controller's journal has the reason")


def alert(state, address, messages, healthy):
    """Tell the operator once about each new problem, and once when it is over."""
    told = state / "alerted"
    if healthy and any(line.startswith("waiting") for line in messages):
        return True  # The release that repairs an earlier problem may still be on its way.
    problems = [] if healthy else [line for line in messages if not line.startswith(("deployed", "waiting"))]
    problem = "\n".join(sorted(problems))
    if problem == (told.read_text() if told.exists() else ""):
        return True
    text = f"Production delivery needs attention:\n{problem}" if problem else "Production delivery is working again."
    try:
        urlopen(Request(address, json.dumps({"content": text[:MAX_ALERT]}).encode(), {
            "Content-Type": "application/json", "User-Agent": "roomscanner-production-cd"}), timeout=15).close()
    except (OSError, ValueError) as error:
        print(f"the operator could not be alerted: {type(error).__name__}", file=sys.stderr)
        return False
    told.write_text(problem)
    return True


def require_automatic_authorization():
    # No file, variable or release can switch this on. Remove it in a reviewed change once the signed-in checks of
    # ADR-004 pass on Production.
    raise Refused("automatic delivery is switched off: the signed-in checks of ADR-004 have not passed on Production")


def require_operator_directory():
    reason = "the operator configuration directory is not protected"
    try:
        insist(OPERATOR_CONFIGURATION.is_absolute() and ".." not in OPERATOR_CONFIGURATION.parts, reason)
        for directory in (OPERATOR_CONFIGURATION, *OPERATOR_CONFIGURATION.parents):
            item = directory.lstat()
            insist(stat.S_ISDIR(item.st_mode) and item.st_uid == 0 and not item.st_mode & 0o022, reason)
    except OSError:
        raise Refused(reason) from None


def protected_operator_record(item):
    return (stat.S_ISREG(item.st_mode) and item.st_uid == 0 and not item.st_mode & 0o022
            and item.st_nlink == 1 and item.st_size > 0)


def require_rollout_scope(only):
    # Mirror the existing timer and one-off rehearsal policy at the command entry point.
    # These fixed, operator-controlled records are not created here and do not establish approval.
    require_operator_directory()
    if only is None:
        # The operator has to explicitly finish/clear rehearsal selection before an ordinary poll.
        try:
            (OPERATOR_CONFIGURATION / "rehearsal").lstat()
        except FileNotFoundError:
            pass
        except OSError:
            raise Refused("the operator rehearsal record cannot be inspected; ordinary delivery held") from None
        else:
            raise Refused("the operator rehearsal record is still present; ordinary delivery held")
        name = "rollback-verified"
        reason = "ordinary delivery requires the operator's verified Production rollback record"
    else:
        insist(sum(only in components for components in HOSTS.values()) == 1,
               "a rehearsal must select one service that runs on exactly one server")
        name = "rehearsal"
        reason = "the operator rehearsal record is missing or unusable"
    path = OPERATOR_CONFIGURATION / name
    try:
        record = path.lstat()
        insist(protected_operator_record(record), reason)
        if only is not None:
            expected = f"ONLY=--only={only}".encode("ascii")
            # Existing EnvironmentFile selection is a single canonical line. Check the actual
            # record, not an environment variable that a direct invocation could supply itself.
            with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
                opened = os.fstat(stream.fileno())
                insist(protected_operator_record(opened) and (record.st_dev, record.st_ino) ==
                       (opened.st_dev, opened.st_ino), reason)
                insist(stream.read(len(expected) + 2) in (expected, expected + b"\n"),
                       "the operator rehearsal record does not select the requested service")
    except OSError:
        raise Refused(reason) from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state-dir", type=Path, required=True)
    parser.add_argument("--ssh-config", type=Path, required=True)
    parser.add_argument("--only", choices=ORDER, help="deploy this service and leave the others, for a rehearsal")
    args = parser.parse_args()
    try:
        require_automatic_authorization()
        require_rollout_scope(args.only)
        private_source = private_candidate_source()
    except Refused as error:
        print(str(error), file=sys.stderr)
        return 1
    os.umask(0o077)
    credentials = Path(os.environ["CREDENTIALS_DIRECTORY"])
    token = (credentials / "github-read-token").read_text().strip()
    try:
        with locked(args.state_dir / "production.lock"):
            # The authorized operator serializes changes to these records with the controller.
            # Still recheck after acquiring the lock: the early check may no longer be current.
            try:
                require_rollout_scope(args.only)
            except Refused:
                print("operator rollout scope changed before the controller acquired its lock; delivery held",
                      file=sys.stderr)
                return 1
            servers = SshServers(lambda role: ["/usr/bin/ssh", "-F", str(args.ssh_config), "-T",
                                               f"roomscanner-production-{role}"])
            for left_over in args.state_dir.glob("release-*"):
                shutil.rmtree(left_over)
            try:
                messages, healthy = poll(ReleaseGithub(token), servers, args.state_dir,
                                         credentials / "production-signing-key", sign_manifest,
                                         partial(public_smoke, credentials / "public-smoke-account"), args.only,
                                          private_source=private_source)
            except (Refused, OSError, ValueError, KeyError, TypeError) as error:
                messages, healthy = [f"could not read releases from GitHub: {type(error).__name__}"], False
            print("\n".join(messages) or "every service runs its newest release")
            alerted = alert(args.state_dir, (credentials / "alert-url").read_text().strip(), messages, healthy)
    except BlockingIOError:
        print("waiting: another check is still running")
        return 0
    return 0 if healthy and alerted else 1


if __name__ == "__main__":
    sys.exit(main())
