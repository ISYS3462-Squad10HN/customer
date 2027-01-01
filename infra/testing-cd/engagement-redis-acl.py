#!/usr/bin/env python3
"""Install or check the dedicated Testing Notification revocation reader."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import socket
import stat
import subprocess

STACK = Path("/srv/roomscanner-feature-test")
ENV = STACK / ".env.testing-engagement-redis"
CONTAINER = "roomscanner-feature-testing-redis-identity-1"
DOCKER = ["docker", "--host", "unix:///var/run/docker.sock"]


def command(*args, data=None):
    result = subprocess.run([*DOCKER, *args], input=data, capture_output=True, check=True, timeout=15)
    return result.stdout


def resp(parts):
    encoded = [part.encode() for part in parts]
    return b"*" + str(len(encoded)).encode() + b"\r\n" + b"".join(
        b"$" + str(len(part)).encode() + b"\r\n" + part + b"\r\n" for part in encoded
    )


def redis(*args):
    return command("exec", CONTAINER, "sh", "-c",
                   'export REDISCLI_AUTH="$REDIS_PASSWORD"; exec redis-cli --raw "$@"',
                   "sh", *args).decode().strip()


def password():
    info = ENV.lstat()
    if (not stat.S_ISREG(info.st_mode) or info.st_uid != 0 or info.st_mode & 0o027
            or ENV.resolve() != ENV):
        raise RuntimeError("Untrusted Redis credential file")
    match = re.fullmatch(r"NOTIFICATION_REDIS_PASSWORD=([0-9a-f]{64})\n?", ENV.read_text())
    if not match:
        raise RuntimeError("Invalid Redis credential file")
    return match[1]


def check(secret):
    raw = command("exec", CONTAINER, "sh", "-c",
                  'export REDISCLI_AUTH="$REDIS_PASSWORD"; exec redis-cli --json ACL GETUSER notification-reader')
    user = json.loads(raw)
    commands = {"-@all", "+exists", "+ping", "+hello", "+auth", "+client|setname", "+client|setinfo"}
    if (not isinstance(user, dict) or set(user.get("flags", [])) != {"on", "sanitize-payload"}
            or set(user.get("commands", "").split()) != commands
            or user.get("keys") != "~identity:revoked:*" or user.get("channels") != ""
            or user.get("selectors") != []
            or user.get("passwords") != [hashlib.sha256(secret.encode()).hexdigest()]):
        raise RuntimeError("Notification reader configuration is unexpected")
    authenticated = command("exec", "-i", CONTAINER, "sh", "-c",
                            'IFS= read -r secret; export REDISCLI_AUTH="$secret"; '
                            'exec redis-cli --user notification-reader --raw EXISTS identity:revoked:synthetic',
                            data=(secret + "\n").encode()).decode().strip()
    if not authenticated.isdecimal():
        raise RuntimeError("Notification reader authentication failed")
    for args, allowed in [
        (("EXISTS", "identity:revoked:synthetic"), True),
        (("EXISTS", "other:synthetic"), False),
        (("SET", "identity:revoked:synthetic", "value"), False),
        (("DEL", "identity:revoked:synthetic"), False),
        (("EXPIRE", "identity:revoked:synthetic", "1"), False),
        (("FLUSHALL",), False),
        (("ACL", "SETUSER", "synthetic"), False),
    ]:
        answer = redis("ACL", "DRYRUN", "notification-reader", *args)
        if (answer == "OK") != allowed:
            raise RuntimeError("Notification reader permissions are unexpected")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    if os.geteuid() != 0 or socket.gethostname() != "roomscanner-testing":
        raise RuntimeError("Run only as root on the Testing guest")
    labels = command("inspect", "--format",
                     '{{index .Config.Labels "com.docker.compose.project"}}/'
                     '{{index .Config.Labels "com.docker.compose.service"}}', CONTAINER).decode().strip()
    if labels != "roomscanner-feature-testing/redis-identity":
        raise RuntimeError("Unexpected Redis container")
    secret = password()
    if args.apply:
        if "notification-reader" in redis("ACL", "USERS").splitlines():
            raise RuntimeError("Reader already exists; use check and review before rotation")
        parts = ["ACL", "SETUSER", "notification-reader", "reset", "on", ">" + secret,
                 "~identity:revoked:*", "resetchannels", "-@all", "+exists", "+ping",
                 "+hello", "+auth", "+client|setname", "+client|setinfo"]
        result = command("exec", "-i", CONTAINER, "sh", "-c",
                         'export REDISCLI_AUTH="$REDIS_PASSWORD"; exec redis-cli --pipe',
                         data=resp(parts))
        if not re.search(rb"errors: 0, replies: 1", result):
            raise RuntimeError("Redis did not acknowledge the reader")
    check(secret)
    print("Testing Notification revocation permissions verified.")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        raise SystemExit("Testing Notification revocation setup failed") from None
