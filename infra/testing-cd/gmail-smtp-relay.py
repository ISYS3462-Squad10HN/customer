#!/usr/bin/env python3
"""Staged managed Identity-only Gmail STARTTLS roles; default disabled.

No service or listener is installed by this source. Existing OAuth entry
points cannot select this separate fixed-purpose role.
"""
import argparse
import asyncio
import os
from pathlib import Path
import stat
import sys
from types import ModuleType


ENABLE = "ROOMSCANNER_GMAIL_SUBMISSION_ENABLED"
MODE = "ROOMSCANNER_GMAIL_SUBMISSION_MODE"


def _protected_source(path):
    """Load only the two operator-installed, root-controlled source files."""
    if os.name != "posix" or not path.is_absolute() or path.resolve(strict=True) != path:
        raise RuntimeError("managed Gmail source is not a protected canonical path")
    for parent in (path.parent, *path.parent.parents):
        info = parent.lstat()
        if not stat.S_ISDIR(info.st_mode) or info.st_uid != 0 or info.st_mode & 0o022:
            raise RuntimeError("managed Gmail source directory is not protected")
    info = path.lstat()
    if (not stat.S_ISREG(info.st_mode) or info.st_uid != 0 or info.st_nlink != 1
            or info.st_mode & 0o022):
        raise RuntimeError("managed Gmail source file is not protected")


def _load_transport():
    launcher = Path(__file__).absolute()
    source = launcher.with_name("google-oauth-relay.py")
    _protected_source(launcher)
    _protected_source(source)
    name = "roomscanner_reviewed_google_transport"
    # Compile the protected source bytes, not a separately cached .pyc file.
    # The exact reviewed helper must be installed by the authorized operator.
    try:
        code = compile(source.read_bytes(), str(source), "exec")
    except (OSError, SyntaxError) as error:
        raise RuntimeError("managed Gmail source loader is unavailable") from error
    module = ModuleType(name)
    module.__file__ = str(source)
    sys.modules[name] = module
    exec(code, module.__dict__)
    return module


class ManagedArguments(argparse.ArgumentParser):
    def error(self, _message):
        # Do not echo operator-provided private argument values in logs.
        super().error("invalid managed Gmail role arguments")


def _arguments(argv=None):
    parser = ManagedArguments(description=__doc__)
    roles = parser.add_subparsers(dest="role", required=True)
    vm = roles.add_parser("vm")
    for role in (vm, roles.add_parser("egress")):
        role.add_argument("--link-interface", required=True)
        role.add_argument("--link-local", required=True)
        role.add_argument("--link-peer", required=True)
        role.add_argument("--link-port", required=True, type=int)
        if role is vm:
            role.add_argument("--identity-bridge", required=True)
            role.add_argument("--identity-bind", required=True)
            role.add_argument("--identity-peer", required=True)
    return parser.parse_args(argv)


async def main(argv=None):
    # These are separate operator settings, not a release, manifest, ordinary
    # mail credential, or OAuth setting. They can never establish lifecycle
    # approval alone; a reviewed deployment must first provision the normal
    # Identity-only overlay and exact inherited socket. No default or fallback.
    if os.environ.get(ENABLE) != "true" or os.environ.get(MODE) != "normal":
        raise RuntimeError("managed Gmail submission is disabled outside the approved normal mode")
    args = _arguments(argv)
    transport = _load_transport()
    link = transport.ScopedLink.approved(args.link_local, args.link_peer, args.link_interface, args.link_port)
    if args.role == "vm":
        binding = transport.GmailSubmissionBinding.approved(args.identity_bind, args.identity_peer,
                                                           args.identity_bridge)
        connector = link.connect
    else:
        binding = link
        connector = transport.connect_gmail_submission
    service = transport.GoogleRelay(binding, connector)
    listener = transport.inherited_listener(binding)
    try:
        server = await asyncio.start_server(service.handle, sock=listener)
        async with server:
            await server.serve_forever()
    finally:
        listener.close()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except (OSError, RuntimeError, ValueError):
        # Do not print source paths, address arguments or upstream details.
        raise SystemExit("managed Gmail submission refused") from None
