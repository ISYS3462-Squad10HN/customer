"""Exercise the packaged Gateway against a fake loopback-only Eureka registry."""

import base64
import http.server
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
import time


def fixture_env(output):
    env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME", "SystemRoot") if key in os.environ}
    return {**env, "LANG": "C.UTF-8", "HOME": str(output), "TMPDIR": str(output)}


def reject_legacy(jar, output):
    marker = "synthetic-legacy-userinfo-%40fixture"
    result = subprocess.run(
        ["java", "-jar", str(jar), "--server.port=0", "--server.address=127.0.0.1"],
        env={
            **fixture_env(output),
            "DISCOVERY_ENABLED": "true",
            "EUREKA_AUTH_PASSWORD": "synthetic-separate-fixture",
            "EUREKA_DEFAULT_ZONE": f"http://registry:{marker}@127.0.0.1:9/eureka/",
        },
        capture_output=True,
        text=True,
        timeout=45,
    )
    captured = result.stdout + result.stderr
    assert result.returncode != 0, "Old userinfo URL did not fail closed"
    assert "Configure a credential-free Eureka URL ending in /eureka/" in captured
    assert marker not in captured and "synthetic-legacy-userinfo-@fixture" not in captured
    print("Encoded legacy userinfo refused at startup; no fake credential")



def run(jar, level, output):
    password = "synthetic-only-eureka-%40:@-" + level.lower()
    header = "Basic " + base64.b64encode(f"registry:{password}".encode()).decode()
    with socket.socket() as reservation:
        reservation.bind(("127.0.0.1", 0))
        port = reservation.getsockname()[1]

    rejected = threading.Event()
    redirected = threading.Event()
    recovered = threading.Event()
    registered = threading.Event()
    trap_called = threading.Event()

    class Quiet(http.server.BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def answer(self, status, body=b"", headers=None):
            self.send_response(status)
            self.send_header("Content-Length", str(len(body)))
            for name, value in (headers or {}).items():
                self.send_header(name, value)
            self.end_headers()
            if body:
                self.wfile.write(body)

    class Trap(Quiet):
        def do_GET(self):
            trap_called.set()
            self.answer(503)

    trap = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Trap)
    threading.Thread(target=trap.serve_forever, daemon=True).start()

    class Registry(Quiet):
        def do_POST(self):
            if self.headers.get("Authorization") != header:
                self.answer(401)
                return
            self.answer(204)
            registered.set()

        def do_PUT(self):
            if self.headers.get("Authorization") != header:
                self.answer(401)
            else:
                self.answer(200 if registered.is_set() else 404)

        def do_DELETE(self):
            self.answer(200 if self.headers.get("Authorization") == header else 401)

        def do_GET(self):
            if self.headers.get("Authorization") != header:
                self.answer(401)
                return
            if not rejected.is_set():
                self.answer(401)
                rejected.set()
                return
            if not redirected.is_set():
                self.answer(
                    307, headers={"Location": f"http://127.0.0.1:{trap.server_port}/eureka/apps"}
                )
                redirected.set()
                return
            self.answer(
                200,
                b'{"applications":{"versions__delta":"1","apps__hashcode":"","application":[]}}',
                {"Content-Type": "application/json"},
            )
            recovered.set()

    registry = None
    log = output / (level + ".log")
    env = {
        **fixture_env(output),
        "DISCOVERY_ENABLED": "true",
        "EUREKA_AUTH_PASSWORD": password,
        "EUREKA_DEFAULT_ZONE": f"http://127.0.0.1:{port}/eureka/",
        "LOGGING_LEVEL_COM_NETFLIX_DISCOVERY_SHARED_TRANSPORT_DECORATOR": level,
    }
    with log.open("wb") as stream:
        app = subprocess.Popen(
            [
                "java", "-jar", str(jar), "--server.port=0", "--server.address=127.0.0.1",
                "--eureka.client.registry-fetch-interval-seconds=1",
                "--eureka.instance.initial-instance-info-replication-interval-seconds=2",
                "--eureka.instance.instance-info-replication-interval-seconds=2",
                "--eureka.instance.lease-renewal-interval-in-seconds=2",
            ],
            env=env, stdout=stream, stderr=subprocess.STDOUT,
        )
        try:
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline and app.poll() is None:
                if "Connection refused" in log.read_text(errors="replace"):
                    break
                time.sleep(0.2)
            assert "Connection refused" in log.read_text(errors="replace"), "No outage diagnostic"
            registry = http.server.ThreadingHTTPServer(("127.0.0.1", port), Registry)
            threading.Thread(target=registry.serve_forever, daemon=True).start()
            assert rejected.wait(25), "No authenticated 401 control"
            assert redirected.wait(25), "No authenticated 307 control"
            assert recovered.wait(25), "No authenticated 200 recovery"
            assert registered.wait(45), "No authenticated registration"
        finally:
            app.terminate()
            try:
                app.wait(8)
            except subprocess.TimeoutExpired:
                app.kill()
                app.wait()
            for server in (registry, trap):
                if server is not None:
                    server.shutdown()
                    server.server_close()
    captured = log.read_text(errors="replace")
    assert not trap_called.is_set(), "A cross-origin redirect was followed"
    assert password not in captured and header.split(" ", 1)[1] not in captured, "Credential in logs"
    print(f"{level}: outage signal, authenticated 401/200 and registration; cross-origin redirect denied; no fake credential")


if __name__ == "__main__":
    jar_path = Path(sys.argv[1]).resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix="roomscanner-registry-auth-") as tmp:
        reject_legacy(jar_path, Path(tmp))
        for setting in ("INFO", "WARN"):
            run(jar_path, setting, Path(tmp))
