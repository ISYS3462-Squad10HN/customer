#!/usr/bin/env python3
import importlib.util
import io
from contextlib import redirect_stdout
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("engagement_acl", Path(__file__).with_name("engagement-redis-acl.py"))
acl = importlib.util.module_from_spec(spec)
spec.loader.exec_module(acl)


class EngagementAclTest(unittest.TestCase):
    def test_resp_encodes_bytes_and_never_changes_the_command(self):
        self.assertEqual(acl.resp(["ACL", "SETUSER", "reader"]),
                         b"*3\r\n$3\r\nACL\r\n$7\r\nSETUSER\r\n$6\r\nreader\r\n")

    def test_check_requires_exact_permissions_and_a_working_password(self):
        import hashlib, json
        secret = "a" * 64
        user = {"flags": ["on", "sanitize-payload"],
                "commands": "-@all +exists +ping +hello +auth +client|setname +client|setinfo",
                "keys": "~identity:revoked:*", "channels": "", "selectors": [],
                "passwords": [hashlib.sha256(secret.encode()).hexdigest()]}
        with patch.object(acl, "command", side_effect=[json.dumps(user).encode(), b"0"]), \
             patch.object(acl, "redis", side_effect=["OK"] + ["ERR denied"] * 6):
            acl.check(secret)
        user["commands"] += " +del"
        with patch.object(acl, "command", return_value=json.dumps(user).encode()):
            with self.assertRaisesRegex(RuntimeError, "configuration"):
                acl.check(secret)
        user["commands"] = user["commands"].removesuffix(" +del")
        with patch.object(acl, "command", side_effect=[json.dumps(user).encode(), b"0"]), \
             patch.object(acl, "redis", return_value="OK"):
            with self.assertRaisesRegex(RuntimeError, "permissions"):
                acl.check(secret)

    def test_apply_never_replaces_an_existing_user(self):
        with patch.object(acl.os, "geteuid", return_value=0, create=True), \
             patch.object(acl.socket, "gethostname", return_value="roomscanner-testing"), \
             patch.object(acl, "password", return_value="a" * 64), \
             patch.object(acl, "redis", return_value="notification-reader"), \
             patch.object(acl, "command", return_value=b"roomscanner-feature-testing/redis-identity") as command, \
             patch("sys.argv", ["acl", "--apply"]):
            with self.assertRaisesRegex(RuntimeError, "already exists"):
                acl.main()
            self.assertEqual(command.call_count, 1)

    def test_apply_installs_only_the_scoped_reader(self):
        calls = []
        def command(*args, data=None):
            calls.append((args, data))
            return b"errors: 0, replies: 1" if data else b"roomscanner-feature-testing/redis-identity"
        with patch.object(acl.os, "geteuid", return_value=0, create=True), \
             patch.object(acl.socket, "gethostname", return_value="roomscanner-testing"), \
             patch.object(acl, "password", return_value="a" * 64), \
             patch.object(acl, "redis", return_value=""), \
             patch.object(acl, "check") as check, \
             patch.object(acl, "command", side_effect=command), \
             patch("sys.argv", ["acl", "--apply"]), redirect_stdout(io.StringIO()) as output:
            acl.main()
        check.assert_called_once_with("a" * 64)
        payload = calls[-1][1]
        self.assertIn(b"~identity:revoked:*", payload)
        self.assertIn(b"-@all", payload)
        self.assertNotIn("a" * 64, output.getvalue())
        self.assertNotIn("a" * 64, repr(calls[-1][0]))

    def test_wrong_host_is_refused_before_docker(self):
        with patch.object(acl.os, "geteuid", return_value=0, create=True), \
             patch.object(acl.socket, "gethostname", return_value="other"), \
             patch.object(acl, "command") as command, patch("sys.argv", ["acl"]):
            with self.assertRaises(RuntimeError):
                acl.main()
            command.assert_not_called()


if __name__ == "__main__":
    unittest.main()
