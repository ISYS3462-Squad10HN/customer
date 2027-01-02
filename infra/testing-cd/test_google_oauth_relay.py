#!/usr/bin/env python3
"""Offline fixtures only: no listener, DNS, TLS or upstream connection is opened."""
import asyncio
import importlib.util
import os
from pathlib import Path
import socket
import stat
import sys
import unittest
from unittest.mock import AsyncMock, Mock, patch

spec = importlib.util.spec_from_file_location("google_relay", Path(__file__).with_name("google-oauth-relay.py"))
relay = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = relay
spec.loader.exec_module(relay)

BIND = "10.42.0.1"
PEER = "10.42.0.2"


class BindingTest(unittest.TestCase):
    def setUp(self):
        for target, value in (("interface_index", 7), ("require_device", None)):
            fixture = patch.object(relay, target, return_value=value)
            fixture.start()
            self.addCleanup(fixture.stop)

    def test_private_literal_binding_is_exact_and_distinct(self):
        binding = relay.Binding.approved(BIND, PEER, "fixture-bridge")
        self.assertEqual(binding.family, socket.AF_INET)
        self.assertTrue(binding.accepts((PEER, 12345)))
        self.assertFalse(binding.accepts((BIND, 12345)))
        binding6 = relay.Binding.approved("fd00::1", "fd00::2", "fixture-bridge")
        self.assertEqual(binding6.family, socket.AF_INET6)
        self.assertTrue(binding6.accepts(("fd00::2", 12345, 0, 0)))
        for local, peer in ((BIND, BIND), (BIND, "fd00::2"), ("0.0.0.0", PEER),
                            ("127.0.0.1", PEER), ("169.254.1.1", PEER), ("192.0.2.1", PEER),
                            (BIND, "8.8.8.8"), (BIND, "10.42.0.0/24"), ("::", "fd00::2"),
                            ("fe80::1", "fe80::2"), ("fd00::1%eth0", "fd00::2"),
                            ("FD00::1", "fd00::2"), (BIND, "example.invalid")):
            with self.subTest(local=local, peer=peer), self.assertRaises(ValueError):
                relay.Binding.approved(local, peer, "fixture-bridge")

    def test_listener_must_be_the_exact_managed_socket(self):
        binding = relay.Binding.approved(BIND, PEER, "fixture-bridge")
        listener = Mock(family=socket.AF_INET, type=socket.SOCK_STREAM)
        listener.getsockopt.return_value = 1
        listener.getsockname.return_value = (BIND, 443)
        binding.validate_listener(listener)
        for address, port in (("0.0.0.0", 443), (PEER, 443), (BIND, 8443)):
            with self.subTest(address=address, port=port), self.assertRaises(ValueError):
                listener.getsockname.return_value = (address, port)
                binding.validate_listener(listener)
        listener.getsockname.return_value = (BIND, 443)
        listener.getsockopt.return_value = 0
        with self.assertRaises(ValueError):
            binding.validate_listener(listener)
        listener.getsockopt.return_value = 1
        listener.type = socket.SOCK_DGRAM
        with self.assertRaises(ValueError):
            binding.validate_listener(listener)

    def test_no_listener_is_opened_without_explicit_socket_activation(self):
        binding = relay.Binding.approved(BIND, PEER, "fixture-bridge")
        with patch.dict(os.environ, {}, clear=True), patch.object(relay.socket, "socket") as create:
            with self.assertRaisesRegex(RuntimeError, "approved managed listener"):
                relay.inherited_listener(binding)
            create.assert_not_called()

    def test_mismatched_managed_socket_is_closed_not_served(self):
        binding = relay.Binding.approved(BIND, PEER, "fixture-bridge")
        listener = Mock(family=socket.AF_INET, type=socket.SOCK_STREAM)
        listener.getsockopt.return_value = 1
        listener.getsockname.return_value = (PEER, 443)
        env = {"LISTEN_PID": str(os.getpid()), "LISTEN_FDS": "1"}
        with patch.dict(os.environ, env, clear=True), patch.object(relay.socket, "socket", return_value=listener):
            with self.assertRaisesRegex(ValueError, "managed listener"):
                relay.inherited_listener(binding)
        listener.close.assert_called_once_with()
        listener.setblocking.assert_not_called()


class GmailSubmissionBindingTest(unittest.TestCase):
    def test_only_exact_gmail_submission_socket_and_identity_peer(self):
        with patch.object(relay, "interface_index", return_value=7), \
                patch.object(relay, "require_device") as device:
            binding = relay.GmailSubmissionBinding.approved(BIND, PEER, "fixture-bridge")
            self.assertTrue(binding.accepts((PEER, 12345)))
            self.assertFalse(binding.accepts((BIND, 12345)))
            listener = Mock(family=socket.AF_INET, type=socket.SOCK_STREAM)
            listener.getsockopt.return_value = 1
            listener.getsockname.return_value = (BIND, 587)
            binding.validate_listener(listener)
            device.assert_called_once_with(listener, "fixture-bridge")
            for address, port in ((BIND, 443), (BIND, 465), (BIND, 25), (PEER, 587), ("0.0.0.0", 587)):
                with self.subTest(endpoint=(address, port)), self.assertRaises(ValueError):
                    listener.getsockname.return_value = (address, port)
                    binding.validate_listener(listener)

    def test_existing_oauth_entry_point_cannot_select_gmail_submission(self):
        for argv in (("relay", "gmail-smtp"),
                     ("relay", "egress", "--link-interface", "fixture-link", "--link-local", "fe80::1",
                      "--link-peer", "fe80::2", "--link-port", "9443", "--provider", "gmail-smtp")):
            with self.subTest(argv=argv), patch.object(sys, "argv", argv), \
                    patch.object(relay, "inherited_listener") as listener, \
                    patch.object(relay, "connect_gmail_submission", new_callable=AsyncMock) as connect:
                with self.assertRaises(SystemExit):
                    asyncio.run(relay.main())
                listener.assert_not_called()
                connect.assert_not_awaited()


class DeviceTest(unittest.TestCase):
    def test_device_must_be_the_exact_managed_interface(self):
        listener = Mock()
        with patch.object(relay.socket, "SO_BINDTODEVICE", 25, create=True):
            listener.getsockopt.return_value = b"fixture-link\0"
            relay.require_device(listener, "fixture-link")
            for actual in (b"", b"other-link\0"):
                with self.subTest(actual=actual), self.assertRaisesRegex(ValueError, "approved device"):
                    listener.getsockopt.return_value = actual
                    relay.require_device(listener, "fixture-link")


class ScopedLinkTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        fixture = patch.object(relay, "interface_index", return_value=7)
        fixture.start()
        self.addCleanup(fixture.stop)
        self.link = relay.ScopedLink.approved("fe80::1", "fe80::2", "fixture-link", 9443)

    def test_only_exact_link_local_peer_and_scope(self):
        self.assertTrue(self.link.accepts(("fe80::2", 12345, 0, 7)))
        for peer in (None, ("fe80::2", 12345), ("fe80::2", 12345, 0, 0),
                     ("fe80::2", 12345, 0, 6), ("fe80::1", 12345, 0, 7),
                     ("fd00::2", 12345, 0, 7), ("fe80::2", 12345, 1, 7)):
            with self.subTest(peer=peer):
                self.assertFalse(self.link.accepts(peer))
        for local, peer, port in (("::", "fe80::2", 9443), ("fd00::1", "fe80::2", 9443),
                                  ("fe80::1%fixture", "fe80::2", 9443),
                                  ("fe80::1", "fe80::1", 9443), ("fe80::1", "fe80::2", 8443),
                                  ("fe80::1", "fe80::2", 443)):
            with self.subTest(local=local, peer=peer, port=port), self.assertRaises(ValueError):
                relay.ScopedLink.approved(local, peer, "fixture-link", port)

    def test_nas_listener_must_match_link_scope(self):
        listener = Mock(family=socket.AF_INET6, type=socket.SOCK_STREAM)
        listener.getsockopt.return_value = 1
        with patch.object(relay, "require_device") as device:
            listener.getsockname.return_value = ("fe80::1", 9443, 0, 7)
            self.link.validate_listener(listener)
            device.assert_called_once_with(listener, "fixture-link")
            for address in (("fe80::1", 9443, 0, 0), ("fe80::1", 9443, 0, 6),
                            ("fe80::1", 8443, 0, 7), ("::", 9443, 0, 7)):
                with self.subTest(address=address), self.assertRaisesRegex(ValueError, "approved binding"):
                    listener.getsockname.return_value = address
                    self.link.validate_listener(listener)

    async def test_vm_connector_uses_only_pinned_scoped_peer(self):
        sock = Mock()
        loop = asyncio.get_running_loop()
        with patch.object(relay.socket, "socket", return_value=sock) as create, \
                patch.object(loop, "sock_connect", new_callable=AsyncMock) as connect, \
                patch.object(relay.asyncio, "open_connection", new_callable=AsyncMock,
                             return_value=(object(), object())) as opened:
            await self.link.connect()
            create.assert_called_once_with(socket.AF_INET6, socket.SOCK_STREAM)
            sock.bind.assert_called_once_with(("fe80::1", 0, 0, 7))
            connect.assert_awaited_once_with(sock, ("fe80::2", 9443, 0, 7))
            opened.assert_awaited_once_with(sock=sock)
            sock.close.assert_not_called()

    async def test_vm_connector_failure_closes_without_fallback(self):
        sock = Mock()
        loop = asyncio.get_running_loop()
        with patch.object(relay.socket, "socket", return_value=sock), \
                patch.object(loop, "sock_connect", new_callable=AsyncMock, side_effect=OSError), \
                patch.object(relay.asyncio, "open_connection", new_callable=AsyncMock) as opened:
            with self.assertRaises(OSError):
                await self.link.connect()
            sock.close.assert_called_once_with()
            opened.assert_not_awaited()

    async def test_changed_managed_scope_refuses_before_connecting(self):
        with patch.object(relay, "interface_index", return_value=8), \
                patch.object(relay.socket, "socket") as create:
            self.assertFalse(self.link.accepts(("fe80::2", 12345, 0, 7)))
            with self.assertRaisesRegex(OSError, "scope changed"):
                await self.link.connect()
            create.assert_not_called()

    async def test_wrong_nas_scope_never_connects_to_provider(self):
        service = relay.GoogleRelay(self.link, lambda: relay.connect_google())
        with patch.object(relay, "connect_google", new_callable=AsyncMock) as connect:
            writer = Writer(("fe80::2", 12345, 0, 6))
            await service.handle(reader(), writer)
            self.assertTrue(writer.closed)
            connect.assert_not_awaited()


class Writer:
    def __init__(self, peer=None):
        self.peer = peer
        self.data = bytearray()
        self.eof = self.closed = False

    def get_extra_info(self, key):
        return self.peer if key == "peername" else None

    def write(self, data):
        self.data.extend(data)

    async def drain(self):
        pass

    def can_write_eof(self):
        return True

    def write_eof(self):
        self.eof = True

    def close(self):
        self.closed = True


def reader(data=b""):
    result = asyncio.StreamReader()
    result.feed_data(data)
    result.feed_eof()
    return result


class RelayTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        with patch.object(relay, "interface_index", return_value=7):
            self.service = relay.GoogleRelay(relay.Binding.approved(BIND, PEER, "fixture-bridge"),
                                             lambda: relay.connect_google())

    async def test_wrong_source_or_capacity_does_not_open_upstream(self):
        with patch.object(relay, "connect_google", new_callable=AsyncMock) as connect:
            for peer in (None, (BIND, 12345), ("10.42.0.3", 12345)):
                with self.subTest(peer=peer):
                    writer = Writer(peer)
                    await self.service.handle(reader(), writer)
                    self.assertTrue(writer.closed)
            self.service.active = relay.MAX_CONNECTIONS
            writer = Writer((PEER, 12345))
            await self.service.handle(reader(), writer)
            self.assertTrue(writer.closed)
            self.assertEqual(self.service.active, relay.MAX_CONNECTIONS)
            connect.assert_not_awaited()

    async def test_admitted_transport_copies_bytes_without_interpreting_them(self):
        client_payload = b"\x16\x03\x03synthetic encrypted bytes"
        provider_payload = b"\x17\x03\x03synthetic response bytes"
        downstream, upstream = Writer((PEER, 12345)), Writer()
        with patch.object(relay, "connect_google", new_callable=AsyncMock,
                          return_value=(reader(provider_payload), upstream)) as connect:
            await self.service.handle(reader(client_payload), downstream)
            connect.assert_awaited_once_with()
        self.assertEqual(upstream.data, client_payload)
        self.assertEqual(downstream.data, provider_payload)
        self.assertTrue(upstream.eof and downstream.eof and upstream.closed and downstream.closed)
        self.assertEqual(self.service.active, 0)

    async def test_unavailable_provider_closes_and_releases_the_slot(self):
        downstream = Writer((PEER, 12345))
        with patch.object(relay, "connect_google", new_callable=AsyncMock,
                          side_effect=OSError("synthetic unavailable provider")):
            await self.service.handle(reader(), downstream)
        self.assertTrue(downstream.closed)
        self.assertEqual(downstream.data, b"")
        self.assertEqual(self.service.active, 0)

    async def test_only_fixed_google_destination_and_validated_numeric_result_are_used(self):
        # Synthetic resolver results; the connector is mocked and cannot open a network socket.
        answers = [(socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("8.8.8.8", 443))]
        loop = asyncio.get_running_loop()
        with patch.object(loop, "getaddrinfo", new_callable=AsyncMock, return_value=answers) as resolve, \
                patch.object(relay.asyncio, "open_connection", new_callable=AsyncMock,
                             return_value=(object(), object())) as connect:
            await relay.connect_google()
            resolve.assert_awaited_once_with(relay.GOOGLE_HOST, 443, type=socket.SOCK_STREAM,
                                             proto=socket.IPPROTO_TCP)
            connect.assert_awaited_once_with("8.8.8.8", 443, family=socket.AF_INET,
                                             flags=socket.AI_NUMERICHOST)

    async def test_unusable_provider_resolution_never_connects(self):
        loop = asyncio.get_running_loop()
        good = (socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("8.8.8.8", 443))
        for address in ("127.0.0.1", "10.42.0.1", "169.254.1.1", "224.0.0.1", "192.0.2.1"):
            bad = (socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", (address, 443))
            with self.subTest(address=address), \
                    patch.object(loop, "getaddrinfo", new_callable=AsyncMock, return_value=[good, bad]), \
                    patch.object(relay.asyncio, "open_connection", new_callable=AsyncMock) as connect:
                with self.assertRaisesRegex(OSError, "usable public address"):
                    await relay.connect_google()
                connect.assert_not_awaited()
        with patch.object(loop, "getaddrinfo", new_callable=AsyncMock, side_effect=OSError("synthetic DNS failure")), \
                patch.object(relay.asyncio, "open_connection", new_callable=AsyncMock) as connect:
            with self.assertRaises(OSError):
                await relay.connect_google()
            connect.assert_not_awaited()


class GmailSubmissionRelayTest(unittest.IsolatedAsyncioTestCase):
    async def test_fixed_submission_destination_is_never_selected_by_input(self):
        loop = asyncio.get_running_loop()
        good = (socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("8.8.8.8", 587))
        with patch.object(loop, "getaddrinfo", new_callable=AsyncMock, return_value=[good]) as resolve, \
                patch.object(relay.asyncio, "open_connection", new_callable=AsyncMock,
                             return_value=(object(), object())) as opened:
            await relay.connect_gmail_submission()
            resolve.assert_awaited_once_with("smtp.gmail.com", 587, type=socket.SOCK_STREAM,
                                             proto=socket.IPPROTO_TCP)
            opened.assert_awaited_once_with("8.8.8.8", 587, family=socket.AF_INET,
                                             flags=socket.AI_NUMERICHOST)
            with self.assertRaises(ValueError):
                await relay._connect_google_service(("example.invalid", 25))
            self.assertEqual(resolve.await_count, 1)
            self.assertEqual(opened.await_count, 1)

    async def test_private_or_wrong_port_answers_fail_closed_before_connection(self):
        loop = asyncio.get_running_loop()
        good = (socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("8.8.8.8", 587))
        for address, port in ((BIND, 587), ("127.0.0.1", 587), ("192.0.2.1", 587), ("8.8.8.8", 443)):
            bad = (socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", (address, port))
            with self.subTest(answer=(address, port)), \
                    patch.object(loop, "getaddrinfo", new_callable=AsyncMock, return_value=[good, bad]), \
                    patch.object(relay.asyncio, "open_connection", new_callable=AsyncMock) as opened:
                with self.assertRaises(OSError):
                    await relay.connect_gmail_submission()
                opened.assert_not_awaited()

    async def test_unapproved_source_never_opens_submission_and_tls_negotiation_is_opaque(self):
        with patch.object(relay, "interface_index", return_value=7):
            binding = relay.GmailSubmissionBinding.approved(BIND, PEER, "fixture-bridge")
        # Synthetic pre-upgrade greeting and opaque TLS bytes; no SMTP credentials or real sockets.
        peer_payload = b"220 synthetic greeting\r\n220 Ready to start TLS\r\n\x16\x03\x03response"
        customer_payload = b"EHLO synthetic.invalid\r\nSTARTTLS\r\n\x16\x03\x03hello"
        downstream, upstream = Writer((PEER, 12345)), Writer()
        with patch.object(relay, "connect_gmail_submission", new_callable=AsyncMock,
                          return_value=(reader(peer_payload), upstream)) as connect:
            service = relay.GoogleRelay(binding, lambda: relay.connect_gmail_submission())
            rejected = Writer((BIND, 12345))
            await service.handle(reader(), rejected)
            self.assertTrue(rejected.closed)
            connect.assert_not_awaited()
            await service.handle(reader(customer_payload), downstream)
            connect.assert_awaited_once_with()
        self.assertEqual(upstream.data, customer_payload)
        self.assertEqual(downstream.data, peer_payload)
        self.assertTrue(upstream.closed and downstream.closed)


class ManagedGmailRoleTest(unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls):
        spec = importlib.util.spec_from_file_location("gmail_roles", Path(__file__).with_name("gmail-smtp-relay.py"))
        cls.roles = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.roles)

    def approved_args(self, role):
        args = [role, "--link-interface", "fixture-link", "--link-local", "fe80::1",
                "--link-peer", "fe80::2", "--link-port", "9443"]
        if role == "vm":
            args += ["--identity-bridge", "fixture-bridge", "--identity-bind", BIND, "--identity-peer", PEER]
        return args

    def approved_env(self):
        return {self.roles.ENABLE: "true", self.roles.MODE: "normal"}

    async def test_disabled_or_sandbox_cannot_load_source_or_start_listener(self):
        for enabled, mode in ((None, None), ("false", "normal"), ("true", None),
                              ("true", "sandbox"), ("TRUE", "normal")):
            env = {k: v for k, v in ((self.roles.ENABLE, enabled), (self.roles.MODE, mode)) if v is not None}
            with self.subTest(enabled=enabled, mode=mode), patch.dict(os.environ, env, clear=True), \
                    patch.object(self.roles, "_load_transport") as load, \
                    patch.object(self.roles.asyncio, "start_server", new_callable=AsyncMock) as serve:
                with self.assertRaisesRegex(RuntimeError, "disabled"):
                    await self.roles.main(self.approved_args("vm"))
                load.assert_not_called()
                serve.assert_not_awaited()

    async def test_managed_roles_use_separate_fixed_connector_and_exact_inherited_socket(self):
        for role in ("vm", "egress"):
            with self.subTest(role=role), patch.dict(os.environ, self.approved_env(), clear=True), \
                    patch.object(self.roles, "_load_transport", return_value=relay), \
                    patch.object(relay.ScopedLink, "approved") as scoped, \
                    patch.object(relay.GmailSubmissionBinding, "approved") as gmail, \
                    patch.object(relay.Binding, "approved", side_effect=AssertionError("OAuth binding selected")) as oauth, \
                    patch.object(relay, "GoogleRelay") as service, \
                    patch.object(relay, "inherited_listener") as inherited, \
                    patch.object(self.roles.asyncio, "start_server", new_callable=AsyncMock) as start:
                link, listener, server = scoped.return_value, inherited.return_value, start.return_value
                server.__aenter__ = AsyncMock(return_value=server)
                server.__aexit__ = AsyncMock(return_value=False)
                server.serve_forever = AsyncMock()
                await self.roles.main(self.approved_args(role))
                scoped.assert_called_once_with("fe80::1", "fe80::2", "fixture-link", 9443)
                if role == "vm":
                    gmail.assert_called_once_with(BIND, PEER, "fixture-bridge")
                    binding, connector = gmail.return_value, link.connect
                else:
                    gmail.assert_not_called()
                    binding, connector = link, relay.connect_gmail_submission
                oauth.assert_not_called()
                service.assert_called_once_with(binding, connector)
                inherited.assert_called_once_with(binding)
                start.assert_awaited_once_with(service.return_value.handle, sock=listener)
                server.serve_forever.assert_awaited_once_with()
                listener.close.assert_called_once_with()

    async def test_missing_inherited_socket_or_client_destination_never_starts(self):
        with patch.dict(os.environ, self.approved_env(), clear=True), \
                patch.object(self.roles, "_load_transport", return_value=relay) as load, \
                patch.object(relay, "interface_index", return_value=7), \
                patch.object(self.roles.asyncio, "start_server", new_callable=AsyncMock) as serve:
            with self.assertRaisesRegex(RuntimeError, "approved managed listener"):
                await self.roles.main(self.approved_args("egress"))
            serve.assert_not_awaited()
            load.reset_mock()
            with self.assertRaises(SystemExit):
                await self.roles.main(self.approved_args("egress") + ["--provider", "arbitrary"])
            load.assert_not_called()
            serve.assert_not_awaited()

    def test_fixed_helper_source_is_verified_before_load(self):
        with patch.object(self.roles, "_protected_source") as verify:
            transport = self.roles._load_transport()
        self.assertEqual([call.args[0].name for call in verify.call_args_list],
                         ["gmail-smtp-relay.py", "google-oauth-relay.py"])
        self.assertEqual(transport.GMAIL_SUBMISSION_HOST, "smtp.gmail.com")
        self.assertEqual(transport.GMAIL_SUBMISSION_PORT, 587)
        self.assertEqual(transport.GOOGLE_HOST, "oauth2.googleapis.com")
        with patch.object(self.roles, "_protected_source", side_effect=RuntimeError("untrusted")), \
                patch.object(self.roles, "ModuleType") as load:
            with self.assertRaisesRegex(RuntimeError, "untrusted"):
                self.roles._load_transport()
            load.assert_not_called()

    def test_service_and_socket_examples_cannot_install_or_enable_a_listener(self):
        directory = Path(__file__).parent
        def settings(name):
            return [line.strip() for line in (directory / name).read_text(encoding="utf-8").splitlines()
                    if line.strip() and not line.lstrip().startswith("#")]
        service = settings("gmail-smtp-managed.service.example")
        listener = settings("gmail-smtp.socket.example")
        self.assertIn("Environment=ROOMSCANNER_GMAIL_SUBMISSION_ENABLED=false", service)
        self.assertIn("Environment=ROOMSCANNER_GMAIL_SUBMISSION_MODE=disabled", service)
        self.assertNotIn("[Install]", service + listener)
        self.assertFalse(any(line.startswith(("ExecStart=", "EnvironmentFile=")) for line in service))
        self.assertFalse(any(line.startswith(("ListenStream=", "BindToDevice=")) for line in listener))

    def test_protected_source_refuses_untrusted_parent_or_source_metadata(self):
        path, parent = Mock(), Mock()
        path.is_absolute.return_value = True
        path.resolve.return_value = path
        path.parent = parent
        parent.parents = ()
        parent.lstat.return_value = Mock(st_mode=stat.S_IFDIR | 0o755, st_uid=0)
        path.lstat.return_value = Mock(st_mode=stat.S_IFREG | 0o644, st_uid=0, st_nlink=1)
        with patch.object(self.roles.os, "name", "posix"):
            self.roles._protected_source(path)
            for info in (Mock(st_mode=stat.S_IFREG | 0o666, st_uid=0, st_nlink=1),
                         Mock(st_mode=stat.S_IFREG | 0o644, st_uid=1001, st_nlink=1),
                         Mock(st_mode=stat.S_IFREG | 0o644, st_uid=0, st_nlink=2)):
                path.lstat.return_value = info
                with self.assertRaisesRegex(RuntimeError, "not protected"):
                    self.roles._protected_source(path)
            parent.lstat.return_value = Mock(st_mode=stat.S_IFDIR | 0o777, st_uid=0)
            with self.assertRaisesRegex(RuntimeError, "directory is not protected"):
                self.roles._protected_source(path)


if __name__ == "__main__":
    unittest.main()
