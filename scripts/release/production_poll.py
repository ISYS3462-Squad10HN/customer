"""Production pull controller: deploy the newest published release of each service.

Install this reviewed copy next to testing_poll.py. Never run a release's checkout.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Timer
from zipfile import ZipFile

from testing_poll import (DIGEST, REPO_ID, REPOSITORY, SHA, UNITS, Github, Pending, Refused,
                          image_id, insist, locked, materialize, sign_manifest)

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
NUMBER = "(0|[1-9][0-9]{0,8})"
VERSION = re.compile(rf"v{NUMBER}\.{NUMBER}\.{NUMBER}")
MAX_RELEASE_PAGES = 10
BUNDLE = ("manifest.json", "manifest.sig", "image.tar.gz")
# A server may first finish an earlier rollback. Applying also covers the upload and its own rollback.
CURRENT_SECONDS = 600
APPLY_SECONDS = 1800


def version_key(version):
    match = VERSION.fullmatch(version)
    insist(match, "invalid version")
    return tuple(map(int, match.groups()))


class ReleaseGithub(Github):
    def release_runs(self, tag):
        return self.many("/actions/workflows/release.yml/runs", {"event": "release", "branch": tag}, "workflow_runs")


def poll(api, servers, state, key, sign):
    """Return a line per service that needed attention, and whether all is well."""
    messages, healthy, current = [], True, {}
    for role in HOSTS:
        try:
            current[role] = servers.current(role)
        except (Refused, OSError, ValueError, subprocess.SubprocessError):
            messages.append(f"{role}: server did not report its versions; its services were skipped")
            healthy = False
    newest = newest_releases(api)
    for component in ORDER:
        if component not in newest:
            continue
        version = newest[component]
        try:
            roles = outdated(component, version, current)
            if roles:
                deploy(api, servers, (component, version, roles), state, lambda data, out: sign(key, data, out))
                messages.append(f"deployed {component} {version} to {', '.join(roles)}")
        except Pending as error:
            messages.append(f"waiting: {component} {version}: {error}")
        except Refused as error:
            messages.append(f"refused: {component} {version}: {error}")
            healthy = False
        except Exception as error:
            # One damaged download must not stop the other services.
            # The error text may hold a signed storage URL, so name only its type.
            messages.append(f"failed: {component} {version}: {type(error).__name__}")
            healthy = False
    return messages, healthy


def newest_releases(api):
    newest = {}
    for page in range(1, MAX_RELEASE_PAGES + 1):
        releases = api.data(f"/releases?per_page=100&page={page}")
        for release in releases:
            component, _, version = release["tag_name"].partition("/")
            if release["draft"] or release["prerelease"] or component not in UNITS or not VERSION.fullmatch(version):
                continue
            newest[component] = max(version, newest.get(component, version), key=version_key)
        if len(releases) < 100:
            return newest
    raise Refused("too many releases to verify the newest version")


def outdated(component, version, current):
    """List the servers that need this version, or refuse when one cannot take it."""
    roles = [role for role, components in HOSTS.items() if component in components]
    insist(all(role in current for role in roles), "a server that runs it is unavailable")
    installed = {role: current[role][component] for role in roles}
    behind = [role for role in roles if version_key(installed[role]["version"]) < version_key(version)]
    failed = [role for role in behind if installed[role]["failed"] == version]
    insist(not failed, f"it failed on {', '.join(failed)} and was rolled back; publish a newer release")
    return behind


def deploy(api, servers, target, state, sign):
    component, version, roles = target
    run = release_run(api, f"{component}/{version}")
    with TemporaryDirectory(prefix="release-", dir=state) as temp:
        temp = Path(temp)
        record = release_record(api, run, (component, version), temp)
        archive_zip = temp / "image.zip"
        api.download(artifact(api, run, f"image-{component}"), archive_zip)
        archive, checksum = materialize(archive_zip, temp, component)
        archive_zip.unlink()
        image_id(archive, component, record["commit"])
        bundle = temp / "bundle"
        bundle.mkdir()
        archive.rename(bundle / "image.tar.gz")
        for role in roles:
            manifest = bundle / "manifest.json"
            manifest.write_text(json.dumps({"schema": 1, "target": "roomscanner-production", "role": role,
                                            "archive": checksum, **record}, sort_keys=True))
            sign(manifest, bundle / "manifest.sig")
            servers.apply(role, bundle)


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
    main = api.branch()
    insist(run["head_sha"] == main or api.ancestor(run["head_sha"], main), "its commit is not on reviewed main")
    return run


def artifact(api, run, name):
    matches = [item for item in api.artifacts(run) if item["name"] == name]
    insist(matches, f"missing artifact {name}")
    newest = max(matches, key=lambda item: item["id"])  # Re-running a build adds a second copy.
    insist(newest["expired"] is False and DIGEST.fullmatch(newest.get("digest") or ""),
           f"artifact {name} has expired; publish a newer release")
    return newest


def release_record(api, run, release, temp):
    component, version = release
    path = temp / "release.zip"
    api.download(artifact(api, run, f"release-{component}"), path)
    with ZipFile(path) as archive:
        files = archive.infolist()
        insist([f.filename for f in files] == ["component-release.json"] and files[0].file_size <= 4096,
               "unexpected release record contents")
        record = json.loads(archive.read(files[0]))
    expected = {"component": component, "version": version, "commit": run["head_sha"],
                "image": f"ghcr.io/isys3462-squad10hn/customer-{component}"}
    insist(isinstance(record, dict) and DIGEST.fullmatch(str(record.get("digest")))
           and record == {**expected, "digest": record["digest"]}, "release record does not match its tag and commit")
    return record


class SshServers:
    """Each server accepts one forced command; the request travels on standard input."""

    def __init__(self, command):
        self.command = command

    def current(self, role):
        answer = subprocess.run(self.command(role), input=b"current\n", stdout=subprocess.PIPE,
                                timeout=CURRENT_SECONDS, check=True).stdout
        insist(len(answer) <= 4096, "oversized version report")
        report = json.loads(answer)
        insist(isinstance(report, dict) and set(report) == set(HOSTS[role]), "unexpected services in version report")
        for service in report.values():
            version_key(service["version"])
            if service["failed"] is not None:
                version_key(service["failed"])
        return report

    def apply(self, role, bundle):
        files = [bundle / name for name in BUNDLE]
        with subprocess.Popen(self.command(role), stdin=subprocess.PIPE, stdout=subprocess.DEVNULL) as link:
            deadline = Timer(APPLY_SECONDS, link.kill)  # Also ends a write that the server never reads.
            deadline.start()
            try:
                with link.stdin as request:
                    request.write(b"apply %d %d %d\n" % tuple(path.stat().st_size for path in files))
                    for path in files:
                        with path.open("rb") as source:
                            shutil.copyfileobj(source, request, 1024**2)
            except BrokenPipeError:
                pass  # The server refused early or was given up; the exit status below says so.
            finally:
                status = link.wait()
                deadline.cancel()
        insist(status == 0, f"{role} did not accept it; its reason is in the log line above")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state-dir", type=Path, required=True)
    parser.add_argument("--ssh-config", type=Path, required=True)
    args = parser.parse_args()
    os.umask(0o077)
    credentials = Path(os.environ["CREDENTIALS_DIRECTORY"])
    token = (credentials / "github-read-token").read_text().strip()
    servers = SshServers(lambda role: ["/usr/bin/ssh", "-F", str(args.ssh_config), "-T",
                                       f"roomscanner-production-{role}"])
    try:
        with locked(args.state_dir / "production.lock"):
            for left_over in args.state_dir.glob("release-*"):
                shutil.rmtree(left_over)
            messages, healthy = poll(ReleaseGithub(token), servers, args.state_dir,
                                     credentials / "production-signing-key", sign_manifest)
    except BlockingIOError:
        print("waiting: another check is still running")
        return 0
    except (Refused, OSError, ValueError, KeyError, TypeError) as error:
        print(f"could not read releases from GitHub: {type(error).__name__}", file=sys.stderr)
        return 1
    print("\n".join(messages) or "every service runs its newest release")
    return 0 if healthy else 1


if __name__ == "__main__":
    sys.exit(main())
