#!/usr/bin/env python3
"""Deterministic SMTP transaction and isolated setup checks without a live service."""
import asyncio
from contextlib import ExitStack, contextmanager
from email import policy
from email.message import EmailMessage
import importlib.util
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(filename))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


sink = load("sink", "sandbox-mail.py")
ready = load("ready", "sandbox-mail-ready.py")
RECIPIENT = "roomscanner-508-" + "0" * 32 + "@example.invalid"
ACCOUNTS = frozenset([RECIPIENT, *("roomscanner-508-" + str(i) * 32 + "@example.invalid" for i in range(1, 4))])
TOKEN = "A." + "a" * 43
OTHER = "B." + "b" * 43
TLS = b"EHLO client\r\nSTARTTLS\r\nEHLO client\r\n"
ENVELOPE = (b"MAIL FROM:<roomscanner@example.invalid>\r\n"
            b"RCPT TO:<" + RECIPIENT.encode() + b">\r\nDATA\r\n")


def message(token=TOKEN, sender=sink.SENDER, recipient=RECIPIENT,
            subject=sink.SUBJECT, origin="https://roomscanner.itsb1n.id.vn"):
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
        self.output = sink.output_for(RECIPIENT, Path(self.temp.name))
        self.output.write_text("previous")

    async def transact(self, data, fail=False):
        reader = asyncio.StreamReader(limit=sink.MAX_MESSAGE)
        reader.feed_data(data)
        reader.feed_eof()
        writer = Writer(fail)
        await sink.session(reader, writer, object(), self.output.parent, ACCOUNTS)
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

    async def test_accounts_have_independent_records(self):
        other = "roomscanner-508-" + "1" * 32 + "@example.invalid"
        await self.transact(TLS + ENVELOPE + message() + b".\r\n")
        await self.transact(TLS + ENVELOPE.replace(RECIPIENT.encode(), other.encode())
                            + message(OTHER, recipient=other) + b".\r\n")
        self.assertEqual(self.output.read_text(), TOKEN)
        self.assertEqual(sink.output_for(other, self.output.parent).read_text(), OTHER)

    def test_only_four_distinct_private_accounts_are_valid(self):
        self.assertEqual(sink.recipients(",".join(sorted(ACCOUNTS))), ACCOUNTS)
        for invalid in ("", RECIPIENT, ",".join([RECIPIENT] * 4), ",".join(sorted(ACCOUNTS)) + ",bad"):
            with self.assertRaises(ValueError):
                sink.recipients(invalid)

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
                         TLS + ENVELOPE.replace(RECIPIENT.encode(), b"other@example.invalid")):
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
    JVM_OPTIONS = ("JAVA_TOOL_OPTIONS=-Xmx256m -Djavax.net.ssl.trustStore=/etc/roomscanner/mail/ca.p12"
                   " -Djavax.net.ssl.trustStorePassword=changeit -Djavax.net.ssl.trustStoreType=PKCS12")
    def layout(self):
        network = {"Internal": True, "Driver": "bridge",
                   "Options": {"com.docker.network.bridge.name": "br-rs508-mail"},
                   "Labels": {"com.docker.compose.project": ready.PROJECT,
                              "com.docker.compose.network": "rs508-prod-mail"},
                   "IPAM": {"Config": [{"Subnet": "172.31.251.0/29",
                                        "Gateway": "172.31.251.1"}]},
                   "Containers": {"identity": {"IPv4Address": "172.31.251.2/29"}}}
        identity = {"Id": "identity", "Path": "java", "Args": ["-jar", "/app/app.jar"], "State": {"Running": True, "Pid": 42},
                    "Config": {"Entrypoint": ["java", "-jar", "/app/app.jar"], "Cmd": None,
                               "User": "10001:10001",
                               "Labels": {"com.docker.compose.project": ready.PROJECT,
                                          "com.docker.compose.service": "identity-service"},
                               "Env": ["roomscanner.identity.mail.enabled=false",
                                       "roomscanner.identity.sandbox-only=true", self.JVM_OPTIONS]},
                    "Mounts": [{"Type": "bind", "Source": ready.STORE, "RW": False,
                                "Destination": "/etc/roomscanner/mail/ca.p12"}]}
        return network, identity

    def test_only_ready_isolated_identity_with_mail_disabled_can_be_probed(self):
        network, identity = self.layout()
        self.assertEqual(ready.check_layout(network, identity), 42)
        for change in ("public", "extra-member", "wrong-ip", "not-running",
                       "writable", "wrong-store", "mail-enabled", "unrestricted"):
            with self.subTest(change=change):
                network, identity = self.layout()
                if change == "public":
                    network["Internal"] = False
                elif change == "extra-member":
                    network["Containers"]["other"] = {}
                elif change == "wrong-ip":
                    network["Containers"]["identity"]["IPv4Address"] = "172.31.251.3/29"
                elif change == "not-running":
                    identity["State"]["Running"] = False
                elif change == "writable":
                    identity["Mounts"][0]["RW"] = True
                elif change == "wrong-store":
                    identity["Mounts"][0]["Source"] = "/tmp/store"
                elif change == "mail-enabled":
                    identity["Config"]["Env"] = ["ROOMSCANNER_IDENTITY_MAIL_ENABLED=true"]
                else:
                    identity["Config"]["Env"] = []
                with self.assertRaises(RuntimeError):
                    ready.check_layout(network, identity)

    def test_rejects_jvm_command_and_argument_overrides(self):
        for path, args in (("sh", ["-c", "java"]), ("java", ["-Djavax.net.ssl.trustStore=/tmp/other", "-jar", "/app/app.jar"]),
                           ("java", ["-jar", "/other.jar"])):
            for allow_enabled in (False, True):
                with self.subTest(path=path, args=args, enabled=allow_enabled):
                    network, identity = self.layout()
                    identity["Path"], identity["Args"] = path, args
                    with self.assertRaisesRegex(RuntimeError, "Identity JVM command"):
                        ready.check_layout(network, identity, allow_enabled=allow_enabled)

    def test_rejects_nonstandard_configured_launcher_and_user(self):
        for key, value in (("Entrypoint", ["sh", "-c", "java"]), ("Cmd", ["extra"]),
                           ("User", "root")):
            with self.subTest(key=key):
                network, identity = self.layout()
                identity["Config"][key] = value
                with self.assertRaisesRegex(RuntimeError, "Identity JVM command"):
                    ready.check_layout(network, identity)

    def test_sandbox_refuses_ordinary_smtp_authentication_even_when_disabled(self):
        for name in ("ROOMSCANNER_IDENTITY_MAIL_USERNAME", "ROOMSCANNER_IDENTITY_MAIL_PASSWORD",
                     "roomscanner.identity.mail.username", "roomscanner.identity.mail.password",
                     "ROOMSCANNER.IDENTITY.MAIL.USERNAME", "roomscanner_identity_mail_password"):
            for value in ("fixture-not-a-secret", ""):
                for allow_enabled in (False, True):
                    with self.subTest(name=name, preflight=allow_enabled):
                        network, identity = self.layout()
                        identity["Config"]["Env"].append(name + "=" + value)
                        if allow_enabled:
                            identity["Config"]["Env"][0] = "roomscanner.identity.mail.enabled=true"
                        with self.assertRaisesRegex(RuntimeError, "sandbox SMTP authentication must be absent") as seen:
                            ready.check_layout(network, identity, allow_enabled=allow_enabled)
                        self.assertNotIn("fixture-not-a-secret", str(seen.exception))

    def test_running_identity_must_use_the_expected_jvm_truststore(self):
        options = self.JVM_OPTIONS
        invalid = ([],
                   [options.replace("/etc/roomscanner/mail/ca.p12", "/tmp/other.p12")],
                   [options.replace("trustStorePassword=changeit", "trustStorePassword=wrong")],
                   [options.replace("trustStoreType=PKCS12", "trustStoreType=JKS")],
                   [options.replace(" -Djavax.net.ssl.trustStoreType=PKCS12", "")],
                   [options, options],
                   [options + " -Djavax.net.ssl.trustStore=/tmp/other.p12"],
                   [options + " -Djavax.net.ssl.trustStoreProvider=unexpected"],
                   [options, "JDK_JAVA_OPTIONS=-Djavax.net.ssl.trustStore=/tmp/other.p12"],
                   [options, "_JAVA_OPTIONS=-Djavax.net.ssl.trustStoreType=JKS"])
        for index, settings in enumerate(invalid):
            for allowing_mail in (False, True):
                with self.subTest(case=index, preflight=allowing_mail):
                    network, identity = self.layout()
                    identity["Config"]["Env"] = identity["Config"]["Env"][:2] + settings
                    with self.assertRaisesRegex(RuntimeError, "Identity JVM mail truststore"):
                        ready.check_layout(network, identity, allow_enabled=allowing_mail)

    def test_truststore_must_be_root_owned_regular_and_not_writable_by_others(self):
        path = Path(ready.STORE)
        with patch.object(ready, "check_directory"), patch.object(Path, "resolve", return_value=path):
            info = SimpleNamespace(st_mode=0o100644, st_uid=0, st_nlink=1, st_size=100)
            with patch.object(Path, "lstat", return_value=info):
                ready.check_store(path)
                for field, value in (("st_uid", 1000), ("st_mode", 0o100664),
                                     ("st_mode", 0o120777), ("st_nlink", 2), ("st_size", 0)):
                    old = getattr(info, field)
                    setattr(info, field, value)
                    with self.assertRaises(RuntimeError):
                        ready.check_store(path)
                    setattr(info, field, old)

    def test_docker_default_options_are_allowed_but_other_values_are_not(self):
        network, identity = self.layout()
        network["Options"].update({"com.docker.network.enable_ipv4": "true",
                                   "com.docker.network.enable_ipv6": "false"})
        self.assertEqual(ready.check_layout(network, identity), 42)
        for key, value in (("com.docker.network.enable_ipv4", "false"),
                           ("com.docker.network.enable_ipv6", "true"), ("other", "true")):
            changed, identity = self.layout()
            changed["Options"][key] = value
            with self.assertRaises(RuntimeError):
                ready.check_layout(changed, identity)

    def test_probe_requires_each_configured_recipient_and_rejects_others(self):
        accounts = ",".join(sorted(ACCOUNTS))
        with patch.object(ready.ssl, "create_default_context"), patch.object(ready.smtplib, "SMTP") as factory:
            smtp = factory.return_value.__enter__.return_value
            smtp.ehlo.return_value = (250, b"")
            smtp.starttls.return_value = (220, b"")
            smtp.mail.return_value = (250, b"")
            smtp.rset.return_value = (250, b"")
            smtp.rcpt.side_effect = lambda address: (550 if address == "not-allowed@example.invalid" else 250, b"")
            ready.probe("ca", accounts)
            self.assertEqual([call.args[0] for call in smtp.rcpt.call_args_list], [*sorted(ACCOUNTS), "not-allowed@example.invalid"])
            smtp.rcpt.side_effect = lambda address: (550, b"")
            with self.assertRaisesRegex(RuntimeError, "configured recipient rejected"):
                ready.probe("ca", accounts)

    def test_preflight_rejects_changed_desired_accounts(self):
        network, identity = self.layout()
        accounts = ",".join(sorted(ACCOUNTS))
        identity["Config"]["Env"].append("roomscanner.identity.sandbox-emails=" + accounts)
        changed = accounts.replace("0" * 32, "f" * 32)
        with patch.object(ready, "check_store"), patch.object(ready, "active_units"), \
                patch.object(ready, "inspect", side_effect=[network, identity]):
            with self.assertRaisesRegex(RuntimeError, "desired mail accounts differ"):
                ready.preflight(changed)

    def test_preflight_rejects_a_stale_readiness_proof(self):
        network, identity = self.layout()
        accounts = ",".join(sorted(ACCOUNTS))
        identity["Config"]["Env"].append("roomscanner.identity.sandbox-emails=" + accounts)
        with patch.object(ready, "check_store"), patch.object(ready, "active_units"), \
                patch.object(ready, "inspect", side_effect=[network, identity]), \
                patch.object(ready, "proof", return_value={"network": "new"}), \
                patch.object(Path, "read_text", return_value='{"network":"old"}'):
            with self.assertRaisesRegex(RuntimeError, "stale"):
                ready.preflight(accounts)


class TruststoreReadinessTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temp.cleanup)
        cls.directory = Path(cls.temp.name)
        for name in ("expected", "other"):
            keypair, ca, store = (cls.directory / (name + suffix)
                                  for suffix in ("-key.p12", ".crt", ".p12"))
            cls.keytool("-genkeypair", "-alias", name, "-dname", "CN=Fixture " + name,
                        "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
                        "-ext", "BC=ca:true", "-keystore", str(keypair),
                        "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit")
            cls.keytool("-exportcert", "-rfc", "-alias", name, "-keystore", str(keypair),
                        "-storetype", "PKCS12", "-storepass", "changeit", "-file", str(ca))
            cls.keytool("-importcert", "-noprompt", "-alias", name, "-file", str(ca),
                        "-keystore", str(store), "-storetype", "PKCS12", "-storepass", "changeit")
        # The real store retains the JVM's ordinary trusted roots alongside the sandbox CA.
        cls.keytool("-importcert", "-noprompt", "-alias", "additional-root",
                    "-file", str(cls.directory / "other.crt"),
                    "-keystore", str(cls.directory / "expected.p12"),
                    "-storetype", "PKCS12", "-storepass", "changeit")
        (cls.directory / "corrupt.p12").write_bytes(b"not a PKCS12 truststore")

    @staticmethod
    def keytool(*args):
        subprocess.run(["keytool", *args], check=True, stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, timeout=30)

    @contextmanager
    def deployment(self, name, mounted_name=None):
        store = self.directory / (name + ".p12")
        mounted = self.directory / ((mounted_name or name) + ".p12")
        ca = self.directory / "expected.crt"
        accounts = ",".join(sorted(ACCOUNTS))
        real_run = subprocess.run
        probes = []
        with tempfile.TemporaryDirectory(dir=self.directory) as scratch, ExitStack() as stack:
            recipients = Path(scratch) / "recipients"
            recipients.write_text(accounts, encoding="ascii")
            receipt = Path(scratch) / "ready.json"
            for attribute, value in (("STORE", str(store)), ("CA", str(ca)), ("CERT", str(ca)),
                                     ("RECIPIENTS", recipients), ("RECEIPT", receipt)):
                stack.enter_context(patch.object(ready, attribute, value))
            network, identity = SetupReadinessTest().layout()
            network["Id"] = "synthetic-network"
            identity["Config"]["Env"].append("roomscanner.identity.sandbox-emails=" + accounts)
            stack.enter_context(patch.object(ready, "check_store"))
            stack.enter_context(patch.object(ready, "check_recipients", return_value=(1, 2, 3)))
            stack.enter_context(patch.object(ready, "active_units"))
            stack.enter_context(patch.object(ready, "inspect", side_effect=lambda kind, _: (
                network if kind == "network" else identity)))
            stack.enter_context(patch.object(ready.sys, "argv", ["ready"]))
            stack.enter_context(patch.object(ready.os, "geteuid", return_value=0, create=True))

            def command(args, **kwargs):
                if args[0] == "nsenter":
                    probes.append(args)
                    return subprocess.CompletedProcess(args, 0)
                self.assertEqual(args[:5], ["docker", "exec", "--user", "10001:10001", "identity"])
                self.assertEqual(kwargs["stdout"], subprocess.PIPE)
                self.assertEqual(kwargs["stderr"], subprocess.DEVNULL)
                if args[5] == "sha256sum":
                    self.assertEqual(args[6:], [ready.MOUNTED_STORE])
                    output = hashlib.sha256(mounted.read_bytes()).hexdigest() + "  " + ready.MOUNTED_STORE + "\n"
                    return subprocess.CompletedProcess(args, 0, output.encode("ascii"))
                self.assertEqual(args[5], "keytool")
                local = args[5:]
                self.assertEqual(local[local.index("-keystore") + 1], ready.MOUNTED_STORE)
                local[local.index("-keystore") + 1] = str(mounted)
                return real_run(local, **kwargs)

            stack.enter_context(patch.object(ready.subprocess, "run", side_effect=command))
            yield accounts, receipt, network, identity, probes

    def test_matching_trusted_ca_is_required_before_readiness_and_preflight(self):
        with self.deployment("expected") as (accounts, receipt, _, _, probes):
            ready.main()
            self.assertTrue(receipt.is_file())
            ready.preflight(accounts)
            self.assertEqual(len(probes), 1)

    def test_corrupt_wrong_ca_and_non_trusted_entry_cannot_pass_either_gate(self):
        for name in ("corrupt", "other", "expected-key"):
            with self.subTest(store=name), self.deployment(name) as (accounts, receipt, network, identity, probes):
                with self.assertRaisesRegex(RuntimeError, "mail truststore"):
                    ready.main()
                self.assertFalse(receipt.exists())
                self.assertFalse(probes)
                # Old readiness could issue this otherwise current proof without parsing the store.
                receipt.write_text(json.dumps(ready.proof(network, identity)))
                with self.assertRaisesRegex(RuntimeError, "mail truststore"):
                    ready.preflight(accounts)
                self.assertFalse(probes)


    def test_a_changed_host_store_cannot_reuse_an_old_read_only_bind_mount(self):
        with self.deployment("other", mounted_name="expected") as (accounts, receipt, network, identity, probes):
            # The mounted certificate is correct, but a later recreation would use the other file.
            with self.assertRaisesRegex(RuntimeError, "mail truststore mount differs"):
                ready.main()
            self.assertFalse(receipt.exists())
            receipt.write_text(json.dumps(ready.proof(network, identity)))
            with self.assertRaisesRegex(RuntimeError, "mail truststore mount differs"):
                ready.preflight(accounts)
            self.assertFalse(probes)


if __name__ == "__main__":
    unittest.main()
