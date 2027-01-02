#!/usr/bin/python3
"""Narrow link-local SSH transport and socket-activated ingestion (separate users)."""
import argparse
import fcntl
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory

SSH = ["/usr/bin/ssh", "-F", "/etc/roomscanner-testing-controller/ssh_config",
       "-T", "roomscanner-testing-ingest"]
APPLY = "/usr/local/sbin/roomscanner-apply-testing"
INBOX = Path("/var/lib/roomscanner-testing/inbox")
SHA = re.compile("[0-9a-f]{40}")
MEMBER = re.compile("(?:api-gateway|commerce-service|discovery-service|event-service|identity-service|"
                    "notification-service|review-service|service-registry|web)[.]tar[.]gz")
REQUIRED = {"testing-manifest.json", "testing-manifest.sig"}
MAX_ARCHIVE = 1_800_000_000
MAX_TOTAL = 8_000_000_000
# Seconds. Replacing all nine services took over 14 minutes on the 2 GB guest, and a rollback
# replaces them again. The guest's service also spends time on the upload before either starts.
# Every limit outside these three must be longer than their sum; a test checks the order.
UPLOAD_LIMIT = 15 * 60
APPLY_LIMIT = 25 * 60
ROLLBACK_LIMIT = 12 * 60
SEND_LIMIT = 57 * 60

# Only trusted adapter stage labels are eligible for the guest operator journal.
APPLY_STAGES = frozenset({"startup", "target-validation", "deployment-lock",
                          "current-verification", "bundle-validation", "bundle-signature",
                          "archive-checksum", "archive-provenance", "configuration-verification",
                          "baseline-verification", "image-validation", "workload-apply",
                          "workload-verification", "checkpoint-write", "rollback-verification",
                          "retention-verification"})
INTAKE_REASONS = {"unsafe or oversized upload": "upload-rejected",
                  "insufficient free space for testing upload": "insufficient-space",
                  "incomplete signed upload": "incomplete-upload",
                  "different signed artifact for same revision; retain original for recovery":
                      "retained-manifest-conflict",
                  "retained manifest is invalid": "retained-manifest-invalid"}


def apply_stage(stderr):
    # Only the reviewed adapter's first line is a stage marker. A legacy error
    # starts with its diagnostic prefix and may contain arbitrary later lines.
    # Require the complete marker/diagnostic framing and expose no raw text.
    if not isinstance(stderr, str) or not stderr.endswith("\n"):
        return "unknown"
    first, separator, remainder = stderr.partition("\n")
    if not separator or not remainder.startswith("Testing deployment failed: "):
        return "unknown"
    prefix = "RS_TESTING_FAILURE_STAGE="
    stage = first[len(prefix):] if first.startswith(prefix) else ""
    return stage if stage in APPLY_STAGES else "unknown"


def safe_name(name):
    return name in REQUIRED or MEMBER.fullmatch(name) is not None


def send(revision, bundle):
    if not SHA.fullmatch(revision) or not bundle.is_absolute() or bundle.name != revision:
        raise ValueError("invalid bundle argument")
    files = sorted(bundle.iterdir())
    if not REQUIRED <= {p.name for p in files} or not all(
            p.is_file() and not p.is_symlink() and safe_name(p.name) for p in files):
        raise ValueError("invalid bundle contents")
    with subprocess.Popen([*SSH, "apply", revision], stdin=subprocess.PIPE,
                          stdout=subprocess.DEVNULL) as link:
        with tarfile.open(fileobj=link.stdin, mode="w|", format=tarfile.USTAR_FORMAT) as output:
            for p in files:
                output.add(p, arcname=p.name, recursive=False)
        link.stdin.close()
        if link.wait(timeout=SEND_LIMIT) != 0:
            raise RuntimeError("testing apply not verified")


def receive(revision, source, inbox, deploy):
    if not SHA.fullmatch(revision):
        raise ValueError("unrecognised revision")
    # This process runs as the apply account; SSH intake cannot write this inbox.
    with TemporaryDirectory(prefix=".receiving-", dir=inbox) as incoming:
        pending = Path(incoming) / "bundle"
        pending.mkdir(mode=0o700)
        names, total = set(), 0
        with tarfile.open(fileobj=source, mode="r|", format=tarfile.USTAR_FORMAT) as archive:
            for f in archive:
                limit = MAX_ARCHIVE if MEMBER.fullmatch(f.name) else 65536
                total += f.size
                if (not f.isfile() or f.pax_headers or not safe_name(f.name) or f.name in names
                        or not 0 < f.size <= limit or total > MAX_TOTAL):
                    raise ValueError("unsafe or oversized upload")
                if shutil.disk_usage(inbox).free < f.size + 2 * 1024**3:
                    raise OSError("insufficient free space for testing upload")
                names.add(f.name)
                with archive.extractfile(f) as src, (pending / f.name).open("xb") as out:
                    shutil.copyfileobj(src, out, 1024**2)
        if not REQUIRED <= names:
            raise ValueError("incomplete signed upload")
        # Final path is immutable to the SSH account. Existing same-revision bundles
        # remain available for recovery; no replacement while a journal may use them.
        final = inbox / revision
        try:
            os.rename(pending, final)
        except OSError:
            if not final.is_dir() or final.is_symlink():
                raise
            original = final / "testing-manifest.json"
            if not original.is_file() or original.is_symlink() or original.stat().st_size > 65536:
                raise ValueError("retained manifest is invalid")
            if original.read_bytes() != (pending / "testing-manifest.json").read_bytes():
                raise ValueError("different signed artifact for same revision; retain original for recovery")
        return deploy("--source-sha", revision, "--bundle", str(final))


def local_apply(*args):
    command = [APPLY, *args]
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as process:
        try:
            output, stderr = process.communicate(timeout=APPLY_LIMIT)
        except subprocess.TimeoutExpired:
            # A kill would leave the services half replaced. SIGTERM makes the deployer roll back.
            print("testing apply passed its time limit; asking it to roll back", file=sys.stderr, flush=True)
            process.terminate()
            try:
                output, stderr = process.communicate(timeout=ROLLBACK_LIMIT)
            except subprocess.TimeoutExpired:
                process.kill()
                raise
    if process.returncode:
        print("Testing apply refused; stage=" + apply_stage(stderr), file=sys.stderr, flush=True)
        raise subprocess.CalledProcessError(process.returncode, command)
    return output


def upload_expired(_signal, _frame):
    raise TimeoutError("testing upload passed its time limit")


def serve(source):
    command = source.readline(100).decode("ascii").rstrip("\n")
    if command == "current":
        value = local_apply("--current").strip()
        if value != "bootstrap" and not SHA.fullmatch(value):
            raise ValueError("unrecognised checkpoint")
        return value
    mode, _, revision = command.partition(" ")
    if mode != "apply":
        raise ValueError("unrecognised request")
    applying = False
    def deploy(*args):
        nonlocal applying
        applying = True
        signal.setitimer(signal.ITIMER_REAL, 0)  # the update has its own limits
        return local_apply(*args)

    # Serialize intake with retention, including the rename-to-apply interval.
    fd = os.open(INBOX, os.O_DIRECTORY | os.O_NOFOLLOW)
    previous = signal.signal(signal.SIGALRM, upload_expired)
    signal.setitimer(signal.ITIMER_REAL, UPLOAD_LIMIT)  # includes the wait for the lock
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        receive(revision, source, INBOX, deploy)
    except TimeoutError:
        print("Testing intake refused; stage=upload-timeout", file=sys.stderr, flush=True)
        raise
    except (OSError, ValueError, tarfile.TarError) as error:
        if applying:
            print("Testing apply refused; stage=unknown", file=sys.stderr, flush=True)
        else:
            print("Testing intake refused; stage=" + INTAKE_REASONS.get(str(error), "unknown"),
                  file=sys.stderr, flush=True)
        raise
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        signal.signal(signal.SIGALRM, previous)
        os.close(fd)
    return "applied"


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    parser.add_argument("--source-sha")
    parser.add_argument("--bundle", type=Path)
    parser.add_argument("--current", action="store_true")
    parser.add_argument("--serve", action="store_true")
    args = parser.parse_args()
    try:
        if args.serve and not (args.current or args.source_sha or args.bundle):
            # Status line on the socket; the forced command translates to SSH exit status.
            print("ok " + serve(sys.stdin.buffer), flush=True)
        elif args.current and not (args.serve or args.source_sha or args.bundle):
            result = subprocess.check_output([*SSH, "current"], text=True, timeout=45).strip()
            if result != "bootstrap" and not SHA.fullmatch(result):
                raise ValueError("invalid remote checkpoint")
            print(result)
        elif args.source_sha and args.bundle and not (args.serve or args.current):
            send(args.source_sha, args.bundle)
        else:
            parser.error("choose one transport operation")
    except (OSError, ValueError, tarfile.TarError, subprocess.SubprocessError, RuntimeError):
        if args.serve:
            print("error", flush=True)
        else:
            print("roomscanner testing transport refused request", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
