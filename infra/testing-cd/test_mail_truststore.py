#!/usr/bin/env python3
"""Check the actual PKCS12 trust entry used by the isolated Identity JVM."""
import hashlib
import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("ready", Path(__file__).with_name("mail-ready.py"))
ready = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ready)


class TruststoreTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temp.cleanup)
        cls.root = Path(cls.temp.name)
        def keytool(*args):
            subprocess.run(["keytool", *args], check=True, stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, timeout=30)
        for name in ("expected", "other"):
            pair, ca, store = (cls.root / (name + suffix)
                               for suffix in ("-key.p12", ".crt", ".p12"))
            keytool("-genkeypair", "-alias", name, "-dname", "CN=Fixture " + name,
                    "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
                    "-ext", "BC=ca:true", "-keystore", str(pair), "-storetype", "PKCS12",
                    "-storepass", "changeit", "-keypass", "changeit")
            keytool("-exportcert", "-rfc", "-alias", name, "-keystore", str(pair),
                    "-storepass", "changeit", "-file", str(ca))
            keytool("-importcert", "-noprompt", "-alias", name, "-file", str(ca),
                    "-keystore", str(store), "-storetype", "PKCS12", "-storepass", "changeit")
        (cls.root / "corrupt.p12").write_bytes(b"not a PKCS12 store")

    def test_actual_store_requires_exact_trusted_ca_and_matching_mount(self):
        for name in ("expected", "other", "expected-key", "corrupt", "mismatch"):
            with self.subTest(store=name):
                host = self.root / ((name if name != "mismatch" else "other") + ".p12")
                mount = self.root / ("expected.p12" if name == "mismatch" else name + ".p12")
                def command(identity, *args):
                    if args[0] == "sha256sum":
                        return (hashlib.sha256(mount.read_bytes()).hexdigest() + "  "
                                + ready.MOUNTED_STORE + "\n").encode()
                    args = [str(mount) if arg == ready.MOUNTED_STORE else arg for arg in args]
                    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                            timeout=20, check=False)
                    if result.returncode:
                        raise RuntimeError("mail truststore cannot be read by Identity")
                    return result.stdout
                with patch.object(ready, "STORE", str(host)), patch.object(ready, "CA", str(self.root / "expected.crt")), \
                     patch.object(ready, "truststore_command", side_effect=command):
                    if name == "expected":
                        self.assertEqual(ready.check_truststore({"Id": "identity"})["store"],
                                         hashlib.sha256(host.read_bytes()).hexdigest())
                    else:
                        with self.assertRaisesRegex(RuntimeError, "mail truststore"):
                            ready.check_truststore({"Id": "identity"})

    def test_jvm_cannot_override_expected_store(self):
        options = ("-Djavax.net.ssl.trustStore=/etc/roomscanner/mail/ca.p12 "
                   "-Djavax.net.ssl.trustStorePassword=changeit "
                   "-Djavax.net.ssl.trustStoreType=PKCS12")
        ready.check_jvm_truststore(["JAVA_TOOL_OPTIONS=" + options])
        for env in ([], ["JAVA_TOOL_OPTIONS=" + options.replace("PKCS12", "JKS")],
                    ["JAVA_TOOL_OPTIONS=" + options, "_JAVA_OPTIONS=-Djavax.net.ssl.trustStore=/tmp/x"],
                    ["JAVA_TOOL_OPTIONS=" + options + " -Djavax.net.ssl.trustStore=/tmp/x"]):
            with self.subTest(env=env), self.assertRaisesRegex(RuntimeError, "Identity JVM mail truststore"):
                ready.check_jvm_truststore(env)


if __name__ == "__main__":
    unittest.main()
