#!/usr/bin/python3
"""SSH forced command. No Docker, filesystem intake, or arbitrary commands."""
import os
import re
import shutil
import socket
import sys

ANSWER_LIMIT = 41 * 60
COMMAND = re.compile(r"current|apply [0-9a-f]{40}")


def main():
    command = os.environ.get("SSH_ORIGINAL_COMMAND", "")
    if not COMMAND.fullmatch(command):
        return 1
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as link:
            link.settimeout(ANSWER_LIMIT)
            link.connect("/run/roomscanner-testing-ingress.sock")
            link.sendall((command + "\n").encode("ascii"))
            if command != "current":
                with link.makefile("wb") as out:
                    shutil.copyfileobj(sys.stdin.buffer, out, 1024**2)
            link.shutdown(socket.SHUT_WR)
            with link.makefile("rb") as inp:
                answer = inp.readline(100)
            if command == "current" and re.fullmatch(rb"ok (?:bootstrap|[0-9a-f]{40})\n", answer):
                sys.stdout.buffer.write(answer[3:])
                return 0
            if command != "current" and answer == b"ok applied\n":
                return 0
    except OSError:
        pass
    return 1


if __name__ == "__main__":
    sys.exit(main())
