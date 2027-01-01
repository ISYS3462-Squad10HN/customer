#!/usr/bin/env python3
"""Deterministic SMTP transaction and isolated setup checks without a live service."""
import asyncio
from email import policy
from email.message import EmailMessage
import importlib.util
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(filename))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


sink = load("sink", "mail-sink.py")
ready = load("ready", "mail-ready.py")
TOKEN = "A." + "a" * 43
OTHER = "B." + "b" * 43
TLS = b"EHLO client\r\nSTARTTLS\r\nEHLO client\r\n"
ENVELOPE = (b"MAIL FROM:<roomscanner@example.invalid>\r\n"
            b"RCPT TO:<roomscanner-508-checkout@example.invalid>\r\nDATA\r\n")


def message(token=TOKEN, sender=sink.SENDER, recipient=sink.RECIPIENT,
            subject=sink.SUBJECT, origin="https://test-roomscanner.itsb1n.id.vn"):
    mail = EmailMessage()
    mail["From"], mail["To"], mail["Subject"] = sender, recipient, subject
    mail.set_content(f"Activate using this link:\n{origin}/activate#token={token}\n")
    return mail.as_bytes(policy=policy.SMTP)


class Writer:
    def __init__(self, fail=False):
        self.lines = []
        self.tls = False
        self.closed = False
        self.fail = fail

    def write(self, data):
        self.lines.append(data)

    async def drain(self):
        if self.fail and self.lines[-1] == b"250 Accepted\r\n":
            raise OSError("client disconnected")

    async def start_tls(self, context):
        self.tls = True

    def close(self):
        self.closed = True


class MailTransactionTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.output = Path(self.temp.name) / "activation"
        self.output.write_text("previous")

    async def transact(self, data, fail=False):
        reader = asyncio.StreamReader(limit=sink.MAX_MESSAGE)
        reader.feed_data(data)
        reader.feed_eof()
        writer = Writer(fail)
        await sink.session(reader, writer, object(), self.output)
        self.assertTrue(writer.closed)
        self.assertEqual(list(self.output.parent.glob(".activation-*")), [])
        return writer

    async def test_complete_valid_message_replaces_record_with_private_mode(self):
        writer = await self.transact(TLS + ENVELOPE + message() + b".\r\nQUIT\r\n")
        self.assertTrue(writer.tls)
        self.assertIn(b"250 Accepted\r\n", writer.lines)
        self.assertEqual(self.output.read_text(), TOKEN)
        if os.name == "posix":
            self.assertEqual(self.output.stat().st_mode & 0o777, 0o600)
        await self.transact(TLS + ENVELOPE + message(OTHER) + b".\r\n")
        self.assertEqual(self.output.read_text(), OTHER)

    async def test_incomplete_delivery_preserves_record(self):
        for data, fail in ((TLS + ENVELOPE + message(), False),
                           (TLS + ENVELOPE + b"x" * (sink.MAX_MESSAGE + 1), False)):
            with self.subTest(fail=fail, size=len(data)):
                await self.transact(data, fail)
                self.assertEqual(self.output.read_text(), "previous")

    async def test_failed_replace_is_not_acknowledged(self):
        with patch.object(Path, "replace", side_effect=OSError("storage unavailable")):
            writer = await self.transact(TLS + ENVELOPE + message() + b".\r\n")
        self.assertIn(b"451 Temporary storage failure\r\n", writer.lines)
        self.assertNotIn(b"250 Accepted\r\n", writer.lines)
        self.assertEqual(self.output.read_text(), "previous")

    async def test_lost_reply_after_commit_can_be_retried(self):
        await self.transact(TLS + ENVELOPE + message() + b".\r\n", fail=True)
        self.assertEqual(self.output.read_text(), TOKEN)
        writer = await self.transact(TLS + ENVELOPE + message() + b".\r\n")
        self.assertIn(b"250 Accepted\r\n", writer.lines)
        self.assertEqual(self.output.read_text(), TOKEN)

    async def test_rejects_untrusted_envelopes_headers_and_links(self):
        for mail in (message(sender="other@example.invalid"),
                     message(recipient="other@example.invalid"),
                     message(subject="Other"), message(origin="https://other.example"),
                     message(token="A.short")):
            with self.subTest(mail=mail):
                writer = await self.transact(TLS + ENVELOPE + mail + b".\r\n")
                self.assertIn(b"550 Message rejected\r\n", writer.lines)
                self.assertEqual(self.output.read_text(), "previous")
        for commands in (ENVELOPE, TLS + ENVELOPE.replace(b"roomscanner@example", b"other@example"),
                         TLS + ENVELOPE.replace(b"508-checkout", b"other")):
            await self.transact(commands + message() + b".\r\n")
            self.assertEqual(self.output.read_text(), "previous")

    def test_retention_removes_expired_records_and_stages_only(self):
        stale = self.output.parent / ".activation-old"
        stale.write_text("staged")
        current = self.output.parent / ".activation-new"
        current.write_text("staged")
        now = time.time()
        for path in (self.output, stale):
            os.utime(path, (now - sink.RETENTION, now - sink.RETENTION))
        sink.expire_records(self.output, now)
        self.assertFalse(self.output.exists())
        self.assertFalse(stale.exists())
        self.assertTrue(current.exists())


class SetupReadinessTest(unittest.TestCase):
    def layout(self):
        network = {"Internal": True, "Driver": "bridge", "Options": None,
                   "Labels": {"com.docker.compose.project": ready.PROJECT,
                              "com.docker.compose.network": "rs508-mail"},
                   "IPAM": {"Config": [{"Subnet": "172.31.250.0/29",
                                        "Gateway": "172.31.250.1"}]},
                   "Containers": {"identity": {"IPv4Address": "172.31.250.2/29"}}}
        identity = {"Id": "identity", "State": {"Running": True, "Pid": 42},
                    "Path": "java", "Args": ["-jar", "/app/app.jar"],
                    "Config": {"Labels": {"com.docker.compose.project": ready.PROJECT,
                                          "com.docker.compose.service": "identity-service"},
                               "Entrypoint": ["java", "-jar", "/app/app.jar"], "Cmd": None,
                               "User": "10001:10001",
                               "Env": ["roomscanner.identity.mail.enabled=false",
                                       "JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=/etc/roomscanner/mail/ca.p12 "
                                       "-Djavax.net.ssl.trustStorePassword=changeit "
                                       "-Djavax.net.ssl.trustStoreType=PKCS12"]},
                    "Mounts": [{"Type": "bind", "Source": ready.STORE, "RW": False,
                                "Destination": "/etc/roomscanner/mail/ca.p12"}]}
        return network, identity

    def test_default_network_options_from_supported_engine_shapes(self):
        defaults = {"com.docker.network.enable_ipv4": "true",
                    "com.docker.network.enable_ipv6": "false"}
        # Docker 29.10.1 reports both defaults; older engines may omit them.
        for options in (None, {}, defaults,
                        {"com.docker.network.enable_ipv4": "true"},
                        {"com.docker.network.enable_ipv6": "false"}):
            with self.subTest(options=options):
                network, identity = self.layout()
                network["Options"] = options
                self.assertEqual(ready.check_layout(network, identity), 42)

    def test_unexpected_network_options_are_refused(self):
        ipv4 = "com.docker.network.enable_ipv4"
        ipv6 = "com.docker.network.enable_ipv6"
        for options in ({ipv4: "false"}, {ipv6: "true"},
                        {ipv4: True}, {ipv6: None},
                        {ipv4: "true", ipv6: "false", "unexpected": "value"},
                        {"unexpected": None}, {ipv4: {"unexpected": "true"}},
                        [], "", False):
            with self.subTest(options=options):
                network, identity = self.layout()
                network["Options"] = options
                with self.assertRaisesRegex(RuntimeError, "unexpected mail network"):
                    ready.check_layout(network, identity)

    def test_expected_identity_launcher_without_additional_arguments(self):
        for cmd in (None, []):
            with self.subTest(cmd=cmd):
                network, identity = self.layout()
                identity["Config"]["Cmd"] = cmd
                self.assertEqual(ready.check_layout(network, identity), 42)

    def test_unexpected_or_unverifiable_identity_launcher_is_refused(self):
        for field, value in (
                ("Entrypoint", ["other-java", "-jar", "/app/app.jar"]),
                ("Cmd", ["unexpected"]), ("User", "0:0"), ("Path", "other-java"),
                ("Args", ["-jar", "/app/app.jar", "unexpected"]),
                ("Cmd", None), ("Entrypoint", None), ("User", None),
                ("Path", None), ("Args", None)):
            with self.subTest(field=field, value=value):
                network, identity = self.layout()
                target = identity if field in ("Path", "Args") else identity["Config"]
                if value is None:
                    target.pop(field)
                else:
                    target[field] = value
                with self.assertRaisesRegex(RuntimeError, "unexpected Identity JVM launcher"):
                    ready.check_layout(network, identity)

    def test_only_ready_isolated_identity_with_mail_disabled_can_be_probed(self):
        network, identity = self.layout()
        self.assertEqual(ready.check_layout(network, identity), 42)
        for change in ("public", "extra-member", "wrong-ip", "not-running",
                       "writable", "wrong-store", "mail-enabled"):
            with self.subTest(change=change):
                network, identity = self.layout()
                if change == "public":
                    network["Internal"] = False
                elif change == "extra-member":
                    network["Containers"]["other"] = {}
                elif change == "wrong-ip":
                    network["Containers"]["identity"]["IPv4Address"] = "172.31.250.3/29"
                elif change == "not-running":
                    identity["State"]["Running"] = False
                elif change == "writable":
                    identity["Mounts"][0]["RW"] = True
                elif change == "wrong-store":
                    identity["Mounts"][0]["Source"] = "/tmp/store"
                else:
                    identity["Config"]["Env"] = ["ROOMSCANNER_IDENTITY_MAIL_ENABLED=true"]
                with self.assertRaises(RuntimeError):
                    ready.check_layout(network, identity)


if __name__ == "__main__":
    unittest.main()
