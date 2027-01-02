#!/usr/bin/env python3
"""Testing Identity-only TLS transport; both roles require an approved inherited socket."""
import argparse
import asyncio
import ipaddress
import os
import socket
from dataclasses import dataclass
from enum import Enum

GOOGLE_HOST = "oauth2.googleapis.com"
HTTPS_PORT = 443
GMAIL_SUBMISSION_HOST = "smtp.gmail.com"
GMAIL_SUBMISSION_PORT = 587


class _GoogleService(Enum):
    """Only reviewed fixed provider endpoints; never a client or CLI destination."""
    OAUTH = (GOOGLE_HOST, HTTPS_PORT)
    GMAIL_SUBMISSION = (GMAIL_SUBMISSION_HOST, GMAIL_SUBMISSION_PORT)

PRIVATE = tuple(ipaddress.ip_network(value) for value in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7"))
MAX_CONNECTIONS = 8
SESSION_SECONDS = 20
CONNECT_SECONDS = 5


def private_literal(value):
    try:
        address = ipaddress.ip_address(value)
    except ValueError:
        raise ValueError("expected a canonical private address") from None
    if (str(address) != value or getattr(address, "scope_id", None) is not None
            or not any(address in network for network in PRIVATE)):
        raise ValueError("expected a canonical private address")
    return address


def link_literal(value):
    try:
        address = ipaddress.IPv6Address(value)
    except ValueError:
        raise ValueError("expected a canonical IPv6 link-local address") from None
    if str(address) != value or address.scope_id is not None or not address.is_link_local:
        raise ValueError("expected a canonical IPv6 link-local address")
    return address


def interface_index(interface):
    index = socket.if_nametoindex(interface)
    if index <= 0:
        raise ValueError("expected an existing approved interface")
    return index


def require_device(listener, interface):
    # Linux managed socket units bind the exact device. Do not accept an
    # unbound or differently scoped listener even if its IP happens to match.
    option = getattr(socket, "SO_BINDTODEVICE", None)
    if option is None:
        raise ValueError("managed listener device verification unavailable")
    if listener.getsockopt(socket.SOL_SOCKET, option, 16).rstrip(b"\0") != interface.encode("ascii"):
        raise ValueError("managed listener does not match the approved device")


def stream_listener(listener, family, address, interface):
    if (listener.family != family or listener.type != socket.SOCK_STREAM
            or not listener.getsockopt(socket.SOL_SOCKET, socket.SO_ACCEPTCONN)
            or listener.getsockname() != address):
        raise ValueError("managed listener does not match the approved binding")
    require_device(listener, interface)


@dataclass(frozen=True)
class Binding:
    """The workload-facing VM socket; no VM-to-NAS or public peer is accepted."""
    local: ipaddress.IPv4Address | ipaddress.IPv6Address
    identity: ipaddress.IPv4Address | ipaddress.IPv6Address
    interface: str

    @classmethod
    def approved(cls, local, identity, interface):
        local, identity = private_literal(local), private_literal(identity)
        if local.version != identity.version or local == identity:
            raise ValueError("expected distinct private listener and Identity addresses of one family")
        interface_index(interface)
        return cls(local, identity, interface)

    @property
    def family(self):
        return socket.AF_INET if self.local.version == 4 else socket.AF_INET6

    def accepts(self, peer):
        try:
            return (len(peer) == (2 if self.family == socket.AF_INET else 4)
                    and ipaddress.ip_address(peer[0]) == self.identity and not any(peer[2:]))
        except (ValueError, TypeError, IndexError):
            return False

    def validate_listener(self, listener):
        address = (str(self.local), HTTPS_PORT)
        if self.family == socket.AF_INET6:
            address += (0, 0)
        stream_listener(listener, self.family, address, self.interface)


class GmailSubmissionBinding(Binding):
    """Staged fixed Identity binding; not selected by the existing relay entry point."""

    def validate_listener(self, listener):
        address = (str(self.local), GMAIL_SUBMISSION_PORT)
        if self.family == socket.AF_INET6:
            address += (0, 0)
        stream_listener(listener, self.family, address, self.interface)


@dataclass(frozen=True)
class ScopedLink:
    """One operator-approved, interface-scoped VM-to-egress link (not a route)."""
    local: ipaddress.IPv6Address
    peer: ipaddress.IPv6Address
    interface: str
    index: int
    port: int

    @classmethod
    def approved(cls, local, peer, interface, port):
        local, peer = link_literal(local), link_literal(peer)
        # Use a separate non-privileged managed listener, not the Stripe lane.
        if local == peer or type(port) is not int or not 1024 <= port <= 65535 or port == 8443:
            raise ValueError("expected distinct link peers and separate managed listener port")
        return cls(local, peer, interface, interface_index(interface), port)

    def endpoint(self, address, port):
        return (str(address), port, 0, self.index)

    def accepts(self, peer):
        try:
            return (len(peer) == 4 and ipaddress.IPv6Address(peer[0]) == self.peer
                    and not peer[2] and peer[3] == self.index
                    and interface_index(self.interface) == self.index)
        except (ValueError, TypeError, IndexError, OSError):
            return False

    def validate_listener(self, listener):
        stream_listener(listener, socket.AF_INET6, self.endpoint(self.local, self.port), self.interface)

    async def connect(self):
        # VM adapter only: no resolver, default route, public destination or
        # client-selected target. Both ends are pinned to this existing scope.
        if interface_index(self.interface) != self.index:
            raise OSError("approved link scope changed")
        sock = socket.socket(socket.AF_INET6, socket.SOCK_STREAM)
        try:
            sock.setblocking(False)
            sock.bind(self.endpoint(self.local, 0))
            async with asyncio.timeout(CONNECT_SECONDS):
                await asyncio.get_running_loop().sock_connect(sock, self.endpoint(self.peer, self.port))
                return await asyncio.open_connection(sock=sock)
        except BaseException:
            sock.close()
            raise


def inherited_listener(binding):
    # No self-binding or fallback listener. The managed service supplies exactly one socket.
    if os.environ.get("LISTEN_PID") != str(os.getpid()) or os.environ.get("LISTEN_FDS") != "1":
        raise RuntimeError("one approved managed listener is required")
    listener = socket.socket(fileno=3)
    try:
        binding.validate_listener(listener)
        listener.setblocking(False)
        return listener
    except BaseException:
        listener.close()
        raise


def _public_addresses(answers, service):
    if type(service) is not _GoogleService:
        raise ValueError("expected a fixed Google service")
    _, port = service.value
    candidates = []
    try:
        for family, kind, protocol, _, endpoint in answers:
            address = ipaddress.ip_address(endpoint[0])
            expected_family = socket.AF_INET if address.version == 4 else socket.AF_INET6
            if (family != expected_family or kind != socket.SOCK_STREAM or protocol != socket.IPPROTO_TCP
                    or endpoint[1] != port or any(endpoint[2:]) or not address.is_global
                    or address.is_multicast or address.is_reserved or address.is_loopback or address.is_link_local
                    or getattr(address, "ipv4_mapped", None) is not None
                    or getattr(address, "scope_id", None) is not None):
                raise OSError("provider resolution did not return a usable public address")
            candidate = (family, str(address))
            if candidate not in candidates:
                candidates.append(candidate)
    except (ValueError, TypeError, IndexError):
        raise OSError("provider resolution did not return a usable public address") from None
    if not candidates:
        raise OSError("provider resolution returned no usable addresses")
    return candidates


def public_addresses(answers):
    return _public_addresses(answers, _GoogleService.OAUTH)


async def _connect_google_service(service):
    # Egress role only: neither the client nor the configuration selects the destination.
    if type(service) is not _GoogleService:
        raise ValueError("expected a fixed Google service")
    host, port = service.value
    loop = asyncio.get_running_loop()
    answers = await loop.getaddrinfo(host, port, type=socket.SOCK_STREAM,
                                     proto=socket.IPPROTO_TCP)
    for family, address in _public_addresses(answers, service)[:4]:
        try:
            async with asyncio.timeout(CONNECT_SECONDS):
                return await asyncio.open_connection(address, port, family=family,
                                                     flags=socket.AI_NUMERICHOST)
        except (OSError, TimeoutError):
            continue
    raise OSError("provider connection unavailable")


async def connect_google():
    return await _connect_google_service(_GoogleService.OAUTH)


async def connect_gmail_submission():
    """Staged fixed connector only; no existing service or listener selects it.

    Identity requires STARTTLS and verifies the Gmail certificate hostname.
    The transport remains opaque and never authenticates or reads mail.
    """
    return await _connect_google_service(_GoogleService.GMAIL_SUBMISSION)


async def pump(reader, writer):
    while data := await reader.read(16384):
        writer.write(data)
        await writer.drain()
    if writer.can_write_eof():
        writer.write_eof()


class GoogleRelay:
    def __init__(self, binding, connector):
        self.binding = binding
        self.connector = connector
        self.active = 0

    async def handle(self, reader, writer):
        upstream = None
        admitted = False
        try:
            if not self.binding.accepts(writer.get_extra_info("peername")) or self.active >= MAX_CONNECTIONS:
                return
            self.active += 1
            admitted = True
            async with asyncio.timeout(SESSION_SECONDS):
                remote, upstream = await self.connector()
                async with asyncio.TaskGroup() as tasks:
                    tasks.create_task(pump(reader, upstream))
                    tasks.create_task(pump(remote, writer))
        except (OSError, TimeoutError, ExceptionGroup):
            pass  # No token, payload, address or provider details in logs.
        finally:
            if admitted:
                self.active -= 1
            writer.close()
            if upstream is not None:
                upstream.close()


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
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
    args = parser.parse_args()
    link = ScopedLink.approved(args.link_local, args.link_peer, args.link_interface, args.link_port)
    if args.role == "vm":
        binding = Binding.approved(args.identity_bind, args.identity_peer, args.identity_bridge)
        relay = GoogleRelay(binding, link.connect)
    else:
        binding = link
        relay = GoogleRelay(binding, connect_google)
    listener = inherited_listener(binding)
    try:
        server = await asyncio.start_server(relay.handle, sock=listener)
        async with server:
            await server.serve_forever()
    finally:
        listener.close()


if __name__ == "__main__":
    asyncio.run(main())
