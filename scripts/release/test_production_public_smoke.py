import io
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from urllib.error import HTTPError, URLError
import production_public_smoke as smoke

CUSTOMER = "0f1c9a52-6a58-4c0e-9d0b-0d5f3f4f7a11"
ORIGIN = "https://roomscanner.example.test"
ACCOUNT = {"origin": ORIGIN, "customerId": CUSTOMER, "email": "synthetic@example.test",
           "password": "synthetic-password", "accessClientId": "fake-id", "accessClientSecret": "fake-secret"}
SESSION = {"customer": {"customerId": CUSTOMER}, "accessToken": "synthetic.session"}
PROFILE = {"customerId": CUSTOMER, "passportNumber": "synthetic-passport"}


class Answer(io.BytesIO):
    def __init__(self, status, data):
        super().__init__(json.dumps(data).encode())
        self.status = status


class PortalCheck(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.file = Path(folder.name) / "account.json"
        self.file.write_text(json.dumps(ACCOUNT))
        self.answers = [(200, SESSION), (200, PROFILE), (204, {})]
        self.requests = []

    def fake_open(self, request, timeout):
        self.assertEqual(timeout, 5)
        self.requests.append(request)
        answer = self.answers.pop(0)
        if isinstance(answer, Exception):
            raise answer
        return Answer(*answer)

    def check(self):
        with patch.object(smoke, "build_opener") as opener:
            opener.return_value.open.side_effect = self.fake_open
            smoke.check(self.file)
            handlers = opener.call_args.args
            self.assertEqual({}, handlers[0].proxies)
            self.assertIs(handlers[1], smoke.NoRedirect)

    def test_journey_uses_only_the_configured_https_origin(self):
        self.check()
        post, read, end = self.requests
        self.assertEqual([ORIGIN + path for path in
                          ("/api/auth/sessions", "/api/customers/me", "/api/auth/sessions/current")],
                         [r.full_url for r in self.requests])
        self.assertEqual(["POST", "GET", "DELETE"], [r.get_method() for r in self.requests])
        self.assertEqual({"email": ACCOUNT["email"], "password": ACCOUNT["password"]}, json.loads(post.data))
        self.assertNotIn("Authorization", post.headers)
        self.assertEqual("Bearer synthetic.session", read.get_header("Authorization"))
        self.assertEqual("Bearer synthetic.session", end.get_header("Authorization"))
        for request in self.requests:
            headers = {key.lower(): value for key, value in request.headers.items()}
            self.assertEqual("roomscanner-production-public-smoke/1", headers["user-agent"])
            self.assertEqual("fake-id", headers["cf-access-client-id"])
            self.assertEqual("fake-secret", headers["cf-access-client-secret"])

    def test_wrong_profile_or_sign_in_customer_still_ends_session(self):
        for changed in ([(200, SESSION), (200, {"customerId": "other"}), (204, {})],
                        [(200, {**SESSION, "customer": {"customerId": "other"}}), (204, {})]):
            with self.subTest():
                self.answers, self.requests = changed, []
                with self.assertRaises(smoke.PublicSmokeError):
                    self.check()
                self.assertEqual("DELETE", self.requests[-1].get_method())

    def test_sign_out_required_and_failure_omits_account(self):
        self.answers[-1] = (503, {"password": ACCOUNT["password"]})
        with self.assertRaises(smoke.PublicSmokeError) as result:
            self.check()
        self.assertEqual("public sign-out answered 503", str(result.exception))

    def test_refused_sign_in_or_invalid_token_never_reads_profile(self):
        for response in ((403, {}), (302, {}), (200, {}), (200, {"accessToken": "bad token"})):
            with self.subTest(response=response):
                self.answers, self.requests = [response], []
                with self.assertRaises(smoke.PublicSmokeError):
                    self.check()
                self.assertEqual(1, len(self.requests))

    def test_redirect_never_follows(self):
        self.assertIsNone(smoke.NoRedirect().redirect_request(None, None, None, None, None, "https://elsewhere.test"))
        self.answers = [HTTPError(ORIGIN, 302, "fake-secret", {"Location": "https://elsewhere.test"}, io.BytesIO())]
        with self.assertRaises(smoke.PublicSmokeError) as result:
            self.check()
        self.assertEqual("public sign-in answered 302", str(result.exception))
        self.assertEqual(1, len(self.requests))

    def test_transport_error_never_leaks_details(self):
        self.answers = [URLError("https://elsewhere.test/?access=fake-secret")]
        with self.assertRaisesRegex(smoke.PublicSmokeError, "^public authenticated check could not complete$"):
            self.check()

    def test_insecure_invalid_config_fails_before_contact(self):
        for changes in ({"origin": "http://roomscanner.example.test"},
                        {"origin": "https://user@roomscanner.example.test"},
                        {"origin": "https://roomscanner.example.test/path"},
                        {"origin": "https://roomscanner.example.test?extra"},
                        {"origin": "https://127.0.0.1"},
                        {"origin": "https://roomscanner.example.test#extra"},
                        {"accessClientId": None}, {"accessClientSecret": "bad\nheader"},
                        {"customerId": "invalid"}, {"password": ""}):
            with self.subTest(changes=changes):
                self.file.write_text(json.dumps(ACCOUNT | changes))
                with self.assertRaises(smoke.PublicSmokeError):
                    self.check()
                self.assertEqual([], self.requests)

    def test_standalone_command_reports_only_the_check_result(self):
        self.file.chmod(0o600)
        with patch.object(smoke.os, "geteuid", return_value=self.file.stat().st_uid, create=True), \
             patch.object(smoke, "check") as probe, patch("builtins.print") as printed:
            # Windows doesn't expose Unix permission bits; simulate the Linux private file mode only.
            with patch.object(Path, "lstat") as info:
                info.return_value.st_mode = 0o100600
                info.return_value.st_uid = smoke.os.geteuid.return_value
                self.assertEqual(0, smoke.main(["--account", str(self.file)]))
                probe.assert_called_once_with(self.file)
                self.assertEqual("public authenticated check passed", printed.call_args.args[0])
                info.return_value.st_mode = 0o100644
                self.assertEqual(1, smoke.main(["--account", str(self.file)]))
                self.assertEqual(1, probe.call_count)

    def test_access_pair_is_optional_not_partial(self):
        self.file.write_text(json.dumps({k: v for k, v in ACCOUNT.items() if not k.startswith("accessClient")}))
        self.check()
        self.assertTrue(all(not any(key.lower().startswith("cf-access-") for key in request.headers)
                            for request in self.requests))


if __name__ == "__main__":
    unittest.main()
