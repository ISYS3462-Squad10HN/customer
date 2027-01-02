from contextlib import redirect_stderr, redirect_stdout
from http.server import BaseHTTPRequestHandler, HTTPServer
from importlib.machinery import SourceFileLoader
from importlib.util import module_from_spec, spec_from_loader
import io
import json
import os
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch

loader = SourceFileLoader("release_smoke", str(Path(__file__).with_name("release-smoke")))
smoke = module_from_spec(spec_from_loader("release_smoke", loader))
loader.exec_module(smoke)

DIGEST = "sha256:" + "a" * 64
UP = (200, b'{"groups":["liveness","readiness"],"status":"UP"}')
PAGE = (200, Path(__file__).parents[2].joinpath("apps/web/index.html").read_bytes())
# The answer of the running gateway v0.0.3 to an unknown path on 30 December 2026.
NOT_FOUND = {"timestamp": "2026-12-30T01:40:55.792Z", "path": "/api/release-smoke", "status": 404,
             "error": "Not Found", "requestId": "d6db83fa-136"}
FROM_GATEWAY = (404, json.dumps(NOT_FOUND).encode())
CUSTOMER = "0f1c9a52-6a58-4c0e-9d0b-0d5f3f4f7a11"
PASSWORD = "only-for-this-test"
SIGNED_IN = (200, json.dumps({"accessToken": "token-1", "customer": {"customerId": CUSTOMER}}).encode())
PROFILE = (200, json.dumps({"customerId": CUSTOMER, "passportNumber": "X1234567"}).encode())


class PrimarySmokeNetwork(unittest.TestCase):
    PROJECT = "roomscanner-customer-deploy"
    SIDECARS = [
        (f"{PROJECT}_gmail-smtp-production", {"IPAddress": "192.0.2.21"}),
        (f"{PROJECT}_google-oauth-production", {"IPAddress": "192.0.2.23"}),
        (f"{PROJECT}_rs508-prod-mail", {"IPAddress": "192.0.2.24"}),
        ("roomscanner-prod-stripe", {"IPAddress": "192.0.2.25"}),
    ]

    def state(self, component, networks):
        return {"Config": {"Labels": {"com.docker.compose.service": component}, "Image": f"ghcr.io/x@{DIGEST}"},
                "State": {"Running": True, "OOMKilled": False, "StartedAt": "1"}, "RestartCount": 0,
                "NetworkSettings": {"Networks": networks}}

    def test_smoke_uses_primary_application_path_independent_of_network_order(self):
        for component, port in smoke.PORTS.items():
            name = f"{self.PROJECT}_{'edge' if component == 'web' else 'vm-link'}"
            primary = (name, {"IPAddress": "192.0.2.22"})
            for entries in ([primary], [*self.SIDECARS, primary], [primary, *self.SIDECARS]):
                with self.subTest(component=component, entries=entries), \
                        patch.object(smoke, "container", return_value=self.state(component, dict(entries))), \
                        patch.object(smoke, "use") as health, patch.object(smoke, "sign_in") as sign_in, \
                        patch.object(smoke.time, "sleep"):
                    smoke.check(component, "synthetic", DIGEST)
                    expected = f"http://192.0.2.22:{port}"
                    self.assertEqual([((component, expected), {}), ((component, expected), {})],
                                     [tuple(item) for item in health.call_args_list])
                    sign_in.assert_called_once_with(component, expected)

    def test_missing_or_unusable_primary_refuses_before_any_health_or_sign_in(self):
        for component in smoke.PORTS:
            name = f"{self.PROJECT}_{'edge' if component == 'web' else 'vm-link'}"
            for address in (None, {}, {"IPAddress": ""}, {"IPAddress": "bad"}, {"IPAddress": "::1"},
                            {"IPAddress": "0.0.0.0"}, {"IPAddress": "127.0.0.1"}, {"IPAddress": "224.0.0.1"}):
                networks = dict(self.SIDECARS)
                if address is not None:
                    networks[name] = address
                with self.subTest(component=component, address=address), \
                        patch.object(smoke, "container", return_value=self.state(component, networks)), \
                        patch.object(smoke, "use") as health, patch.object(smoke, "sign_in") as sign_in, \
                        patch.object(smoke.time, "sleep"):
                    with self.assertRaisesRegex(RuntimeError, "primary"):
                        smoke.check(component, "synthetic", DIGEST)
                    health.assert_not_called()
                    sign_in.assert_not_called()

class ReleaseSmoke(unittest.TestCase):
    def setUp(self):
        self.answers, self.after = {"/actuator/health": UP, "/": PAGE, "/api/release-smoke": FROM_GATEWAY}, {}
        for prefix in ("", "/api"):
            self.answers |= {"POST " + prefix + "/auth/sessions": SIGNED_IN, prefix + "/customers/me": PROFILE,
                             "DELETE " + prefix + "/auth/sessions/current": (204, b"")}
        answers, self.account_requests = self.answers, []
        requests = self.account_requests

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                sent = self.rfile.read(int(self.headers.get("Content-Length", 0)))
                if "/auth/" in self.path or "/customers/" in self.path:
                    requests.append((self.command, self.path, self.headers.get("Authorization"), sent))
                status, body = answers[self.path if self.command == "GET" else f"{self.command} {self.path}"]
                self.send_response(status)
                if status == 302:
                    self.send_header("Location", "/")
                self.end_headers()
                self.wfile.write(body)

            do_POST = do_DELETE = do_GET

            def log_message(self, *_):
                pass

        self.server = HTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        threading.Thread(target=self.server.serve_forever, args=(0.01,), daemon=True).start()
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.account = Path(folder.name) / "release-smoke-account.json"
        self.write_account(url=f"http://127.0.0.1:{self.server.server_port}")

    def write_account(self, mode=0o600, **changes):
        account = {"email": "smoke@example.test", "password": PASSWORD, "customerId": CUSTOMER, **changes}
        self.account.unlink(missing_ok=True)
        self.account.write_text(json.dumps(account))
        self.account.chmod(mode)

    def state(self, component, **changes):
        state = {"Config": {"Labels": {"com.docker.compose.service": component}, "Image": f"ghcr.io/x@{DIGEST}"},
                 "State": {"Running": True, "OOMKilled": False, "StartedAt": "1"}, "RestartCount": 0,
                 "NetworkSettings": {"Networks": {f"{PrimarySmokeNetwork.PROJECT}_{'edge' if component == 'web' else 'vm-link'}":
                                                  {"IPAddress": "192.0.2.22"}}}}
        return {key: {**value, **changes.get(key, {})} if isinstance(value, dict) else changes.get(key, value)
                for key, value in state.items()}

    def run_check(self, component="review-service", first=None, second=None, phase="forward"):
        states = [self.state(component, **(first or {})), self.state(component, **(second or first or {}))]
        out, self.errors = io.StringIO(), io.StringIO()

        def wait(_seconds):
            self.answers.update(self.after)

        actual_address = smoke.application_address

        def fixture_address(unit, state):
            # The real selector must still accept the named primary network.
            # Only the local HTTP test transport maps that fixture to loopback.
            self.assertEqual("192.0.2.22", actual_address(unit, state))
            return "127.0.0.1"

        with patch.object(smoke, "container", side_effect=states), patch.object(smoke.time, "sleep", wait), \
             patch.object(smoke, "application_address", side_effect=fixture_address), \
             patch.dict(smoke.PORTS, {component: self.server.server_port}), \
             patch.object(smoke, "ACCOUNT", self.account), \
             redirect_stdout(out), redirect_stderr(self.errors):
            code = smoke.main([phase, component, "c1", DIGEST, "f" * 40, "v0.0.5", "health-1"])
        return code, out.getvalue()

    def assert_fails(self, reason, **options):
        code, out = self.run_check(**options)
        self.assertEqual((1, ""), (code, out))
        self.assertIn(reason, self.errors.getvalue())
        for secret in (PASSWORD, "token-1", "X1234567"):
            self.assertNotIn(secret, self.errors.getvalue())

    def test_healthy_services_get_the_exact_answer_the_server_expects(self):
        for component in ("review-service", "web"):
            code, out = self.run_check(component)
            self.assertEqual(0, code, self.errors.getvalue())
            self.assertEqual({"phase": "forward", "component": component, "container": "c1", "digest": DIGEST,
                              "scope": "health-1", "status": "passed"}, json.loads(out))

    def test_every_phase_signs_in_reads_the_profile_and_signs_out(self):
        for phase in ("baseline", "forward", "rollback", "bootstrap"):
            with self.subTest(phase=phase):
                self.account_requests.clear()
                self.assertEqual(0, self.run_check(phase=phase)[0], self.errors.getvalue())
                (post, _, _, sent), read, end = self.account_requests
                self.assertEqual(("POST", {"email": "smoke@example.test", "password": PASSWORD}),
                                 (post, json.loads(sent)))
                self.assertEqual(("GET", "/customers/me", "Bearer token-1", b""), read)
                self.assertEqual(("DELETE", "/auth/sessions/current", "Bearer token-1", b""), end)

    def test_identity_gateway_and_web_are_signed_in_to_directly(self):
        # An address that nothing answers shows that the check does not use the one from the account file.
        self.write_account(url="http://127.0.0.1:1")
        for component, prefix in (("identity-service", ""), ("api-gateway", "/api"), ("web", "/api")):
            with self.subTest(component=component):
                self.account_requests.clear()
                self.assertEqual(0, self.run_check(component)[0], self.errors.getvalue())
                self.assertEqual(prefix + "/customers/me", self.account_requests[1][1])
        self.assert_fails("review-service failed")

    def test_health_without_the_test_account_fails(self):
        self.account.unlink()
        self.assert_fails("release-smoke-account.json")

    def test_account_file_that_others_can_read_or_replace_fails(self):
        self.write_account(mode=0o640)
        self.assert_fails("the account file")
        target = self.account.with_name("elsewhere.json")
        self.write_account()
        self.account.rename(target)
        self.account.symlink_to(target)
        self.assert_fails("the account file")
        self.account.unlink()
        self.write_account()
        with patch.object(smoke.os, "geteuid", return_value=os.geteuid() + 1):
            self.assert_fails("the account file")
        self.assertEqual([], self.account_requests)

    def test_refused_sign_in_fails(self):
        # 404 is the answer of a version without sign-in, 429 that of the gateway's request limit.
        for answer in ((401, b"{}"), (404, b"{}"), (429, b"{}"), (503, b"{}"), (302, b""), (200, b"{}"),
                       (200, b"<html>")):
            with self.subTest(answer=answer), patch.dict(self.answers, {"POST /api/auth/sessions": answer}):
                self.assert_fails("web failed", component="web")

    def test_sign_in_without_a_usable_token_fails(self):
        # Without a token and a customer, an empty profile must not look like a match.
        self.answers["/customers/me"] = (200, b"{}")
        for token in (None, "", 1, "two words", "line\r\nX-Other: 1"):
            for customer in (None, CUSTOMER):
                answer = 200, json.dumps({"accessToken": token, "customer": {"customerId": customer}}).encode()
                with self.subTest(answer=answer), patch.dict(self.answers, {"POST /auth/sessions": answer}):
                    self.account_requests.clear()
                    self.assert_fails("no usable access token")
                    self.assertEqual(1, len(self.account_requests))

    def test_another_customer_fails_and_still_ends_the_session(self):
        for customer in ({}, {"customerId": None}, {"customerId": "another"}, None, []):
            answer = 200, json.dumps({"accessToken": "token-1", "customer": customer}).encode()
            profile = 200, json.dumps(customer).encode()
            with self.subTest(customer=customer), \
                 patch.dict(self.answers, {"POST /auth/sessions": answer, "/customers/me": profile}):
                self.account_requests.clear()
                self.assert_fails("another customer")
                self.assertEqual("DELETE", self.account_requests[-1][0])

    def test_account_file_without_the_expected_customer_fails_before_signing_in(self):
        for customer in (None, "", "another"):
            with self.subTest(customer=customer):
                self.write_account(url="http://127.0.0.1:1", customerId=customer)
                self.assert_fails("the account file has no valid customer ID")
        self.assertEqual([], self.account_requests)

    def test_wrong_profile_fails_and_still_ends_the_session(self):
        other = json.dumps({"customerId": "another", "passportNumber": "X1234567"}).encode()
        for answer in ((401, b"{}"), (404, b"{}"), (302, b""), (200, b"{}"), (200, b"[]"), (200, other)):
            with self.subTest(answer=answer), patch.dict(self.answers, {"/customers/me": answer}):
                self.account_requests.clear()
                self.assert_fails("the profile")
                self.assertEqual("DELETE", self.account_requests[-1][0])

    def test_session_that_does_not_end_fails(self):
        self.answers["DELETE /auth/sessions/current"] = (503, b"{}")
        self.assert_fails("sign-out answered 503")

    def test_lost_database_fails(self):
        self.answers["/actuator/health"] = (503, b'{"status":"DOWN"}')
        self.assert_fails("health answered 503")

    def test_service_that_fails_shortly_after_the_start_fails(self):
        self.after["/actuator/health"] = (503, b'{"status":"DOWN"}')
        self.assert_fails("health answered 503")

    def test_answer_that_is_not_json_fails(self):
        self.answers["/actuator/health"] = (200, b"UP")
        self.assert_fails("review-service failed")

    def test_wrong_image_service_or_stopped_container_fails(self):
        for change, reason in (({"Config": {"Image": "ghcr.io/x@sha256:" + "b" * 64}}, "another image"),
                               ({"Config": {"Labels": {"com.docker.compose.service": "web"}}}, "another service"),
                               ({"State": {"Running": False}}, "not running"),
                               ({"State": {"OOMKilled": True}}, "not running")):
            with self.subTest(reason=reason, change=change):
                self.assert_fails(reason, first=change)

    def test_restart_during_the_check_fails(self):
        for change in ({"RestartCount": 1}, {"State": {"StartedAt": "2"}}):
            with self.subTest(change=change):
                self.assert_fails("restarted", second=change)

    def test_page_that_is_not_the_portal_fails(self):
        maintenance = b"<!doctype html><html><title>Down for maintenance</title></html>"
        for answer in ((200, maintenance), (200, b""), (503, PAGE[1])):
            with self.subTest(answer=answer), patch.dict(self.answers, {"/": answer}):
                self.assert_fails("the start page", component="web")

    def test_proxy_that_does_not_reach_the_gateway_fails(self):
        # The other services answer an unknown path like the gateway, but without a request ID.
        other_service = {key: value for key, value in NOT_FOUND.items() if key != "requestId"}
        for status, body in ((404, {}), (404, other_service), (404, {**NOT_FOUND, "path": "/release-smoke"}),
                             (404, []), (200, NOT_FOUND), (502, NOT_FOUND)):
            answer = status, json.dumps(body).encode()
            with self.subTest(answer=answer), patch.dict(self.answers, {"/api/release-smoke": answer}):
                self.assert_fails("the gateway", component="web")
        with patch.dict(self.answers, {"/api/release-smoke": (404, b"<html>")}):
            self.assert_fails("web failed", component="web")


if __name__ == "__main__":
    unittest.main()
