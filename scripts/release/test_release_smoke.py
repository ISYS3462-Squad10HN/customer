from contextlib import redirect_stderr, redirect_stdout
from http.server import BaseHTTPRequestHandler, HTTPServer
from importlib.machinery import SourceFileLoader
from importlib.util import module_from_spec, spec_from_loader
import io
import json
from pathlib import Path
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


class ReleaseSmoke(unittest.TestCase):
    def setUp(self):
        self.answers, self.after = {"/actuator/health": UP, "/": PAGE, "/api/release-smoke": FROM_GATEWAY}, {}
        answers = self.answers

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                status, body = answers[self.path]
                self.send_response(status)
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *_):
                pass

        self.server = HTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        threading.Thread(target=self.server.serve_forever, args=(0.01,), daemon=True).start()

    def state(self, component, **changes):
        state = {"Config": {"Labels": {"com.docker.compose.service": component}, "Image": f"ghcr.io/x@{DIGEST}"},
                 "State": {"Running": True, "OOMKilled": False, "StartedAt": "1"}, "RestartCount": 0,
                 "NetworkSettings": {"Networks": {"a": {"IPAddress": ""}, "b": {"IPAddress": "127.0.0.1"}}}}
        return {key: {**value, **changes.get(key, {})} if isinstance(value, dict) else changes.get(key, value)
                for key, value in state.items()}

    def run_check(self, component="review-service", first=None, second=None):
        states = [self.state(component, **(first or {})), self.state(component, **(second or first or {}))]
        out, self.errors = io.StringIO(), io.StringIO()

        def wait(_seconds):
            self.answers.update(self.after)

        with patch.object(smoke, "container", side_effect=states), patch.object(smoke.time, "sleep", wait), \
             patch.dict(smoke.PORTS, {component: self.server.server_port}), \
             redirect_stdout(out), redirect_stderr(self.errors):
            code = smoke.main(["forward", component, "c1", DIGEST, "f" * 40, "v0.0.5", "health-1"])
        return code, out.getvalue()

    def assert_fails(self, reason, **options):
        code, out = self.run_check(**options)
        self.assertEqual((1, ""), (code, out))
        self.assertIn(reason, self.errors.getvalue())

    def test_healthy_services_get_the_exact_answer_the_server_expects(self):
        for component in ("review-service", "web"):
            code, out = self.run_check(component)
            self.assertEqual(0, code, self.errors.getvalue())
            self.assertEqual({"phase": "forward", "component": component, "container": "c1", "digest": DIGEST,
                              "scope": "health-1", "status": "passed"}, json.loads(out))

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
