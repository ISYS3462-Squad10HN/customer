from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import threading
import unittest
from unittest.mock import patch
from urllib.error import URLError

import customer_check
from testing_poll import Refused

CUSTOMER = "0f1c9a52-6a58-4c0e-9d0b-0d5f3f4f7a11"
ACCOUNT = {"url": "https://portal.example", "email": "check@portal.example", "password": "only-for-this-test",
           "customerId": CUSTOMER}
SIGN_IN, PROFILE, SIGN_OUT = ("POST", "/api/auth/sessions"), ("GET", "/api/customers/me"), \
    ("DELETE", "/api/auth/sessions/current")


class CustomerCheck(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.file = Path(temp.name) / "portal-account"
        self.answers = {
            SIGN_IN: (200, {"accessToken": "token-1", "customer": {"customerId": CUSTOMER}}),
            PROFILE: (200, {"customerId": CUSTOMER}), SIGN_OUT: (204, None)}
        self.sent, self.pauses = [], []

    def run_check(self, account=ACCOUNT):
        self.file.write_text(json.dumps(account))

        def fetch(url, method="GET", body=None, headers=None):
            self.assertTrue(url.startswith("https://portal.example/"), url)
            path = url.removeprefix("https://portal.example")
            self.sent.append((method, path, body, headers))
            answer = self.answers[method, path]
            if isinstance(answer, list):
                answer = answer.pop(0)
            if isinstance(answer, Exception):
                raise answer
            status, content = answer
            return status, content if isinstance(content, bytes) else json.dumps(content).encode()

        with patch.object(customer_check, "fetch", fetch), \
                patch.object(customer_check.time, "sleep", self.pauses.append):
            customer_check.check(self.file)

    def paths(self):
        return [(method, path) for method, path, *_ in self.sent]

    def refusal(self, **options):
        with self.assertRaises(Refused) as raised:
            self.run_check(**options)
        for secret in ("only-for-this-test", "check@portal.example", "token-1", "access-secret"):
            self.assertNotIn(secret, str(raised.exception))
        return str(raised.exception)

    def test_signs_in_reads_the_profile_and_signs_out(self):
        self.run_check()
        self.assertEqual([SIGN_IN, PROFILE, SIGN_OUT], self.paths())
        self.assertEqual({"email": ACCOUNT["email"], "password": ACCOUNT["password"]}, self.sent[0][2])
        self.assertNotIn("Authorization", self.sent[0][3])
        self.assertEqual(["Bearer token-1"] * 2, [headers["Authorization"] for *_, headers in self.sent[1:]])

    def test_every_request_carries_the_access_token_of_the_portal_when_there_is_one(self):
        self.run_check(ACCOUNT | {"accessClientId": "id", "accessClientSecret": "access-secret"})
        for *_, headers in self.sent:
            self.assertEqual(("id", "access-secret"),
                             (headers["CF-Access-Client-Id"], headers["CF-Access-Client-Secret"]))

    def test_a_password_is_never_sent_without_https(self):
        self.assertIn("https", self.refusal(account=ACCOUNT | {"url": "http://portal.example"}))
        self.assertEqual([], self.sent)

    def test_unusable_account_file_is_a_failed_check(self):
        for account in ({}, [], ACCOUNT | {"customerId": None}, ACCOUNT | {"accessClientId": "id"}):
            with self.subTest(account):
                self.refusal(account=account)
                self.assertEqual([], self.sent)

    def test_failed_sign_in_names_only_the_status(self):
        for status in (302, 401, 423, 502):
            with self.subTest(status):
                self.answers[SIGN_IN] = (status, b"only-for-this-test")
                self.assertIn(f"sign-in answered {status}", self.refusal())

    def test_answer_without_a_usable_token_or_for_another_customer_fails(self):
        for answer in ({}, [], {"accessToken": None}, {"accessToken": "a\r\nb"}, b"<html>",
                       {"accessToken": "token-1"}, {"accessToken": "token-1", "customer": {"customerId": "other"}}):
            with self.subTest(answer):
                self.answers[SIGN_IN] = (200, answer)
                self.refusal()

    def test_session_is_ended_when_the_profile_is_wrong(self):
        for answer in ((200, {}), (200, []), (200, b"<html>"), (500, b""), (200, {"customerId": "other"})):
            with self.subTest(answer):
                self.sent.clear()
                self.answers[PROFILE] = answer
                self.refusal()
                self.assertEqual(self.paths().count(SIGN_IN), self.paths().count(SIGN_OUT))

    def test_session_that_does_not_end_fails(self):
        self.answers[SIGN_OUT] = (503, b"")
        self.assertIn("sign-out answered 503", self.refusal())

    def test_short_interruption_after_a_restart_is_tried_again(self):
        self.answers[SIGN_IN] = [(502, b""), URLError("reset"), self.answers[SIGN_IN]]
        self.run_check()
        self.assertEqual([customer_check.PAUSE_SECONDS] * 2, self.pauses)

    def test_tries_stay_below_the_limits_for_sign_in(self):
        self.answers[SIGN_IN] = (401, b"")
        self.refusal()
        self.assertEqual(customer_check.ATTEMPTS, len(self.sent))
        # Identity locks an account after five wrong passwords within a minute.
        self.assertLess(60 / customer_check.PAUSE_SECONDS + 1, 5)

    def test_real_answers_are_returned_and_a_redirect_is_not_followed(self):
        seen = []

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                sent = self.rfile.read(int(self.headers["Content-Length"]))
                seen.append((self.path, json.loads(sent), self.headers["X-Test"], self.headers["User-Agent"]))
                self.send_response(int(self.path[1:]))
                self.send_header("Location", "/200")
                self.end_headers()
                self.wfile.write(b"answer")

            def log_message(self, *_):
                pass

        server = HTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, args=(0.01,), daemon=True).start()
        for status in (200, 302, 502):
            url = f"http://127.0.0.1:{server.server_port}/{status}"
            self.assertEqual((status, b"answer"), customer_check.fetch(url, "POST", {"a": 1}, {"X-Test": "yes"}))
        self.assertEqual([(f"/{status}", {"a": 1}, "yes", "roomscanner-production-cd") for status in (200, 302, 502)],
                         seen)


if __name__ == "__main__":
    unittest.main()
