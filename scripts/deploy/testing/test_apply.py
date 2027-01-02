#!/usr/bin/env python3
"""Local deterministic test fixtures; no Docker daemon, network, or live VM."""
import fcntl
import importlib.util
import io
import hashlib
import json
import os
import signal
import tarfile
import subprocess
import tempfile
import threading
import time
import unittest
import unittest.mock
import urllib.error
import urllib.request
from contextlib import redirect_stdout
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import Mock, patch

if "deploy" not in globals():
    spec = importlib.util.spec_from_file_location("deploy", Path(__file__).with_name("apply.py"))
    deploy = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(deploy)

A, B, C, D = "a" * 40, "b" * 40, "c" * 40, "d" * 40
OLD, NEW = "sha256:" + "a" * 64, "sha256:" + "b" * 64


class RegistryReadinessTest(unittest.TestCase):
    def setUp(self):
        self.stack = deploy.Stack(Path("unused"), Path("unused"), engagement=False)
        self.stack.assert_data_services = Mock()
        self.stack.verify_ingress = Mock()
        self.clients = [unit for unit in deploy.PORTS if unit not in ("web", "service-registry")]
        self.containers = {
            unit: {"Id": f"{index + 1:064x}", "Image": OLD,
                   "State": {"Running": True, "OOMKilled": False}, "RestartCount": 0,
                   "Config": {"Hostname": f"{index:012x}"}, "NetworkSettings": {"Networks": {
                       f"{deploy.PROJECT}_app": {"IPAddress": f"172.22.0.{index + 2}"}}}}
            for index, unit in enumerate(deploy.PORTS)
        }
        self.stack.inspect = Mock(side_effect=self.containers.__getitem__)
        self.expected = dict.fromkeys(deploy.PORTS, OLD)
        self.config = {"services": {"service-registry": {"environment": {
            "REGISTRY_PASSWORD": "synthetic-only"}}}}
        self.registrations = {unit: [self.entry(unit)] for unit in self.clients}
        self.registry_reads = []
        self.readiness_reads = []

    def entry(self, unit, **overrides):
        container = self.containers[unit]
        hostname = container["Config"]["Hostname"]
        address = container["NetworkSettings"]["Networks"][f"{deploy.PROJECT}_app"]["IPAddress"]
        port = str(deploy.PORTS[unit])
        return {"instanceId": f"{unit}:{hostname}:{port}", "status": "UP",
                "ipAddr": address, "port": port, "portEnabled": "true"} | overrides

    def http(self, request, timeout=4):
        if isinstance(request, urllib.request.Request):
            unit = request.full_url.rsplit("/", 1)[1].lower()
            self.registry_reads.append(unit)
            document = deploy.ET.Element("application")
            for entry in self.registrations[unit]:
                instance = deploy.ET.SubElement(document, "instance")
                for field, value in entry.items():
                    if field in ("portEnabled", "duplicatePort"):
                        continue
                    node = deploy.ET.SubElement(instance, field)
                    node.text = value
                    if field == "port" and entry.get("portEnabled") is not None:
                        node.set("enabled", entry["portEnabled"])
                if entry.get("duplicatePort"):
                    deploy.ET.SubElement(instance, "port", {"enabled": "true"}).text = entry["port"]
            return io.BytesIO(deploy.ET.tostring(document))
        if request.endswith("/actuator/health/readiness"):
            self.readiness_reads.append(request)
            return io.BytesIO(b'{"status":"UP"}')
        if request.endswith("/healthz"):
            return io.BytesIO(b"ok\n")
        if request == "http://127.0.0.1:3000/":
            return io.BytesIO(b"RoomScanner")
        raise AssertionError("unexpected synthetic HTTP request")

    def verify(self):
        with patch.object(deploy.OPEN, "open", side_effect=self.http), \
                patch.object(deploy.time, "monotonic", side_effect=[0, 151]):
            self.stack.verify(self.expected, self.config)

    def test_registry_readiness_requires_current_registration_for_all_seven_clients(self):
        self.assertEqual(len(self.clients), 7)
        self.verify()
        self.assertEqual(self.registry_reads, self.clients)

    def test_stale_up_with_reused_app_ip_cannot_pass_for_any_client(self):
        for unit in self.clients:
            with self.subTest(unit=unit):
                current = self.registrations[unit]
                self.registrations[unit] = [self.entry(
                    unit, instanceId=f"{unit}:old-container:{deploy.PORTS[unit]}")]
                with self.assertRaisesRegex(RuntimeError, f"registry has no current ready instance: {unit}"):
                    self.verify()
                self.registrations[unit] = current

    def test_matching_instance_id_also_needs_current_ip_port_and_up_status(self):
        unit = "commerce-service"
        stale = self.entry(unit, instanceId=f"{unit}:old-container:{deploy.PORTS[unit]}")
        for changes in ({"ipAddr": "172.22.0.99"}, {"port": "8999"}, {"status": "DOWN"},
                        {"port": None}, {"portEnabled": "false"}, {"portEnabled": None},
                        {"portEnabled": "TRUE"}, {"duplicatePort": True},
                        {"instanceId": self.entry(unit)["instanceId"] + "-stale"}):
            with self.subTest(changes=changes):
                self.registrations[unit] = [self.entry(unit, **changes), stale]
                with self.assertRaisesRegex(RuntimeError, f"registry has no current ready instance: {unit}"):
                    self.verify()
        self.registrations[unit] = [self.entry(unit), self.entry(unit)]
        with self.assertRaisesRegex(RuntimeError, f"registry has no current ready instance: {unit}"):
            self.verify()
        self.registrations[unit] = [stale, self.entry(unit)]
        self.verify()  # A separate stale entry cannot replace or invalidate the current one.

    def test_registry_check_rejects_instance_drift_even_with_a_matching_new_registration(self):
        unit = "api-gateway"
        different_network = {"Networks": {f"{deploy.PROJECT}_app": {"IPAddress": "172.22.0.99"}}}
        for change in ({"Id": "f" * 64}, {"Config": {"Hostname": "replacement"}},
                       {"Id": "f" * 64, "Config": {"Hostname": "replacement"}},
                       {"NetworkSettings": different_network}, {"Image": NEW}):
            with self.subTest(change=change):
                current = self.containers[unit].copy()
                initial_registration = self.registrations[unit]
                def http(request, timeout=4):
                    if isinstance(request, urllib.request.Request) and request.full_url.endswith(unit.upper()):
                        self.containers[unit].update(change)
                        self.registrations[unit] = [self.entry(unit)]
                    return self.http(request, timeout)
                with patch.object(deploy.OPEN, "open", side_effect=http), \
                        patch.object(deploy.time, "monotonic", side_effect=[0, 151]), \
                        self.assertRaisesRegex(RuntimeError, f"(registry client changed during verification|unexpected runtime state): {unit}"):
                    self.stack.verify(self.expected, self.config)
                self.containers[unit] = current
                self.registrations[unit] = initial_registration

    def test_same_image_replacement_requires_repeating_direct_readiness(self):
        unit = self.clients[0]
        changed = False
        def http(request, timeout=4):
            nonlocal changed
            if isinstance(request, urllib.request.Request) and request.full_url.endswith(unit.upper()) and not changed:
                self.containers[unit].update({"Id": "f" * 64, "Config": {"Hostname": "replacement"}})
                self.registrations[unit] = [self.entry(unit)]
                changed = True
            return self.http(request, timeout)
        with patch.object(deploy.OPEN, "open", side_effect=http), \
                patch.object(deploy.time, "monotonic", side_effect=[0, 1]), \
                patch.object(deploy.time, "sleep") as sleep:
            self.stack.verify(self.expected, self.config)
        sleep.assert_called_once_with(2)
        self.assertEqual(self.registry_reads, [unit, *self.clients])
        self.assertEqual(len(self.readiness_reads), 2 * len(self.clients))

    def test_registry_readiness_retries_until_the_current_instance_is_present(self):
        unit = self.clients[0]
        correct = self.registrations[unit]
        self.registrations[unit] = [self.entry(unit, instanceId=f"{unit}:old-container:{deploy.PORTS[unit]}")]
        def http(request, timeout=4):
            response = self.http(request, timeout)
            if isinstance(request, urllib.request.Request) and request.full_url.endswith(unit.upper()):
                self.registrations[unit] = correct
            return response
        with patch.object(deploy.OPEN, "open", side_effect=http), \
                patch.object(deploy.time, "monotonic", side_effect=[0, 1]), \
                patch.object(deploy.time, "sleep") as sleep:
            self.stack.verify(self.expected, self.config)
        sleep.assert_called_once_with(2)
        self.assertEqual(self.registry_reads, [unit, *self.clients])


class DeploymentTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.addCleanup(self.temp.cleanup)
        self.state, self.journal = self.root / "active.json", self.root / "pending.json"
        self.previous = dict.fromkeys(deploy.PORTS, OLD)
        fixture_patch = patch.object(deploy, "verify_testing_fixture")
        self.fixture_probe = fixture_patch.start()
        self.addCleanup(fixture_patch.stop)
        self.stack = Mock()
        self.stack.inspect.return_value = {"Image": OLD}
        self.config = {"services": {}}
        self.candidate = {"web": (self.root / "disk.tar.gz", "roomscanner/web:ci-" + B, NEW, B)}
        deploy.atomic_json(self.state, {"revision": A, "images": self.previous})

    def go(self, rev=B, base=A):
        deploy.transact(self.stack, self.state, self.journal, rev, base, self.candidate,
                        self.config)

    def image_ok(self):
        return json.dumps([{"Id": NEW, "Config": {"Labels": {
            "org.opencontainers.image.revision": B,
            "org.opencontainers.image.source": deploy.REPOSITORY}}}])

    def test_provider_enables_room_reads_without_replacing_gateway_routes(self):
        stack = deploy.Stack(self.root, self.root)
        stack.inspect = Mock(return_value={"Image": OLD, "State": {"Running": True, "OOMKilled": False}})
        with patch.object(deploy, "run"):
            stack.use_images(self.previous, [], True)
        env = json.loads(stack.overlay.read_text())["services"]["api-gateway"]["environment"]
        self.assertEqual(env, {"DISCOVERY_CATALOGUE_ENABLED": "true", "ROOMSCANNER_TESTING_ROOMS": "true"})

    def test_provider_bootstraps_with_signed_image_and_survives_partial_and_empty_updates(self):
        self.candidate = {deploy.DISCOVERY: self.candidate["web"]}
        image = json.loads(self.image_ok())
        image[0]["Config"]["Labels"][deploy.PROVIDER_LABEL] = "1"
        with patch.object(deploy, "run", side_effect=["loaded", json.dumps(image)]):
            self.go()
        active = json.loads(self.state.read_text())
        self.assertTrue(active["provider"])
        self.stack.use_images.assert_called_with(active["images"], [deploy.DISCOVERY, "api-gateway"], True)
        self.stack.inspect.side_effect = lambda name: {"Image": active["images"][name]}
        self.candidate = {}
        self.go(C, B)
        self.stack.use_images.assert_called_with(active["images"], [], True)
        self.fixture_probe.assert_called_with(True)
        self.candidate = {"web": (self.root / "web", "web", NEW, D)}
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok().replace(json.dumps(B), json.dumps(D))]):
            self.go(D, C)
        self.assertTrue(json.loads(self.state.read_text())["provider"])
        self.stack.use_images.assert_called_with(active["images"] | {"web": NEW}, ["web"], True)

    def test_failed_first_activation_rolls_back_both_routes_and_provider(self):
        self.candidate = {deploy.DISCOVERY: self.candidate["web"]}
        image = json.loads(self.image_ok())
        image[0]["Config"]["Labels"][deploy.PROVIDER_LABEL] = "1"
        self.fixture_probe.side_effect = [RuntimeError("rooms unavailable"), None]
        with patch.object(deploy, "run", side_effect=["loaded", json.dumps(image)]):
            with self.assertRaisesRegex(RuntimeError, "rooms unavailable"):
                self.go()
        self.stack.use_images.assert_called_with(self.previous, [deploy.DISCOVERY, "api-gateway"], False)
        self.assertEqual(self.fixture_probe.call_args_list, [unittest.mock.call(True), unittest.mock.call(False)])
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.assertFalse(self.journal.exists())

    def test_failed_provider_rollback_keeps_journal_until_recovery_probe_passes(self):
        deploy.atomic_json(self.state, {"revision": A, "images": self.previous, "provider": True})
        self.fixture_probe.side_effect = RuntimeError("provider cannot answer")
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            with self.assertRaisesRegex(RuntimeError, "rollback not verified"):
                self.go()
        self.assertTrue(self.journal.exists())
        with self.assertRaisesRegex(RuntimeError, "provider cannot answer"):
            self.go()
        self.assertTrue(self.journal.exists())
        self.fixture_probe.assert_called_with(True)
        self.fixture_probe.side_effect = None
        self.candidate = {}
        self.go()
        self.assertFalse(self.journal.exists())

    def test_recovery_rejects_oom_provider_and_legacy_leftovers(self):
        stack = deploy.Stack(self.root, self.root)
        stack.inspect = Mock(return_value={"Image": OLD, "State": {"Running": True, "OOMKilled": True}})
        with self.assertRaisesRegex(RuntimeError, "Testing provider"):
            stack.verify_restored_mode(self.previous, True)
        with patch.object(deploy, "run", return_value="leftover"):
            with self.assertRaisesRegex(RuntimeError, "legacy mode"):
                stack.verify_restored_mode(self.previous, False)

    def test_active_provider_cannot_be_silently_dropped(self):
        deploy.atomic_json(self.state, {"revision": A, "images": self.previous, "provider": True})
        self.candidate = {deploy.DISCOVERY: self.candidate["web"]}
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            with self.assertRaisesRegex(RuntimeError, "lost the provider"):
                self.go()
        self.stack.use_images.assert_not_called()

    def test_provider_overlay_reuses_the_verified_image_and_is_removed_on_rollback(self):
        stack = deploy.Stack(self.root, self.root)
        stack.compose = Mock()
        stack.inspect = Mock(return_value={"Image": OLD, "State": {"Running": True, "OOMKilled": False}})
        # Neither a partner window nor a writer request may leak into ordinary signed delivery.
        (self.root / ".env").write_text(
            "FIXTURE_PROVIDER_MODE=paired\nFIXTURE_PP_USD_QUOTE_CUTOVER=true\n")
        with patch.dict(os.environ, FIXTURE_PROVIDER_MODE="paired",
                        FIXTURE_PP_USD_QUOTE_CUTOVER="true"), patch.object(deploy, "run"):
            stack.use_images(self.previous, [], True)
            services = json.loads(stack.overlay.read_text())["services"]
            fixture = services[deploy.PROVIDER]
            self.assertEqual(fixture["environment"].get("FIXTURE_PROVIDER_MODE", "offline"), "offline")
            self.assertFalse(fixture.get("env_file"))
            self.assertEqual(fixture["environment"]["FIXTURE_BOOKINGS"], "${FIXTURE_BOOKINGS:-false}")
            self.assertEqual(fixture["environment"]["FIXTURE_PP_USD_QUOTE_CUTOVER"], "false")
            self.assertNotIn("FIXTURE_PP_USD_QUOTE_CUTOVER", services[deploy.DISCOVERY]["environment"])
            self.assertEqual(fixture["environment"]["FIXTURE_EVENTS"], "${FIXTURE_EVENTS:-false}")
            self.assertEqual(fixture["environment"]["FIXTURE_PMS_BOOKINGS"], "${FIXTURE_PMS_BOOKINGS:-false}")
            self.assertEqual(fixture["environment"]["FIXTURE_PMS_RATINGS"], "${FIXTURE_PMS_RATINGS:-false}")
            for unit in (deploy.PROVIDER, deploy.DISCOVERY):
                self.assertEqual(services[unit]["environment"]["DISCOVERY_CATALOGUE_PMS"],
                                 "${DISCOVERY_CATALOGUE_PMS:-false}")
            self.assertNotIn("FIXTURE_PMS_KAFKA_PASSWORD", services[deploy.DISCOVERY]["environment"])
            self.assertEqual(fixture["image"], services[deploy.DISCOVERY]["image"])
            self.assertEqual(fixture["networks"], ["data"])
            self.assertNotIn("fixtures", services[deploy.DISCOVERY]["entrypoint"][2])
            self.assertNotIn("ports", fixture)
            self.assertIn("provider-fixture", stack.compose.call_args.args)
            stack.use_images(self.previous, [], False)
            stack.compose.assert_called_with("rm", "--stop", "--force", deploy.PROVIDER, overlay=True)
            self.assertNotIn(deploy.PROVIDER, json.loads(stack.overlay.read_text())["services"])

    def test_the_payout_page_is_reachable_only_when_switched_on(self):
        stack = deploy.Stack(self.root, self.root)
        stack.compose = Mock()
        stack.inspect = Mock(return_value={"Image": OLD, "State": {"Running": True, "OOMKilled": False}})
        for env, networks in (("", ["data"]), ("FIXTURE_PAYOUTS=false\n", ["data"]),
                              ("# FIXTURE_PAYOUTS=true\n", ["data"]),
                              ("A=b\nFIXTURE_PAYOUTS=true\n", ["data", "edge"])):
            with self.subTest(env=env), patch.object(deploy, "run"):
                (self.root / ".env").write_text(env)
                stack.use_images(self.previous, [], True)
                fixture = json.loads(stack.overlay.read_text())["services"][deploy.PROVIDER]
                self.assertEqual(fixture["networks"], networks)
                self.assertEqual(fixture["environment"]["FIXTURE_PAYOUTS"], str("edge" in networks).lower())
                self.assertNotIn("ports", fixture)

    def test_search_success_does_not_hide_missing_room_route(self):
        search = io.BytesIO(json.dumps({"items": [{"providerName": "Tokyo Bay Hotel",
            "providerId": "01a1f640-bc00-7cf6-bcad-121d5cd73070"}]}).encode())
        search.status = 200
        missing = urllib.error.HTTPError("http://localhost", 404, "missing", {}, io.BytesIO())
        with patch.object(deploy.OPEN, "open", side_effect=[search, missing]) as request:
            with self.assertRaises(urllib.error.HTTPError):
                deploy.verify_testing_fixture_once(True)
            self.assertIn("/rooms?cityCode=JP-TYO", request.call_args.args[0])

    def test_wrong_machine_does_not_run_commands(self):
        target, key, mid = (self.root / p for p in ("target", "key", "mid"))
        target.write_text(json.dumps({"machine_id": "not-this-guest", "project": deploy.PROJECT}))
        key.write_text("unused")
        mid.write_text("other-host")
        with patch.multiple(deploy, TARGET=target, KEY=key, MACHINE=mid), \
             patch.object(deploy, "secure"), patch.object(deploy, "root_chain"), \
             patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "wrong VM"):
                deploy.check_target()
            cli.assert_not_called()

    def test_stale_reference_rejected_before_docker_mutations(self):
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "stale"):
                self.go(base=C)
        cli.assert_not_called()
        self.stack.use_images.assert_not_called()

    def test_conflicting_replay(self):
        with self.assertRaisesRegex(RuntimeError, "conflicting"):
            self.go(rev=A)
        self.stack.use_images.assert_not_called()

    def test_get_current_detects_out_of_band_drift(self):
        self.stack.inspect.return_value = {"Image": NEW, "State": {
            "Running": True, "OOMKilled": False}}
        with self.assertRaisesRegex(RuntimeError, "runtime drift"):
            deploy.current_revision(self.stack, self.state, self.journal)
        self.stack.use_images.assert_not_called()

    def test_get_current_reports_known_good_or_bootstrap(self):
        self.stack.inspect.return_value = {"Image": OLD, "State": {
            "Running": True, "OOMKilled": False}}
        self.assertEqual(deploy.current_revision(self.stack, self.state, self.journal), A)
        self.assertEqual(self.stack.inspect.call_count, len(deploy.PORTS))
        self.state.unlink()
        self.assertEqual(deploy.current_revision(self.stack, self.state, self.journal), "bootstrap")
        self.stack.use_images.assert_not_called()

    def test_current_requires_the_accepted_provider_on_a_fresh_stack(self):
        deploy.atomic_json(self.state, {"revision": A, "images": self.previous, "provider": True})
        stack = deploy.Stack(self.root, self.root)
        healthy = {"Image": OLD, "State": {"Running": True, "OOMKilled": False}}
        for image, running, oom in [(OLD, True, False), (OLD, False, False),
                                    (OLD, True, True), (NEW, True, False), (None, False, False)]:
            with self.subTest(image=image, running=running, oom=oom):
                def inspect(unit):
                    if unit != deploy.PROVIDER:
                        return healthy
                    return deploy.Stack.inspect(stack, unit)

                info = {"Image": image, "State": {"Running": running, "OOMKilled": oom},
                        "Config": {"Labels": {"com.docker.compose.project": deploy.PROJECT,
                                              "com.docker.compose.service": deploy.PROVIDER}}}
                with patch.object(stack, "verify_ingress"), patch.object(stack, "inspect", inspect), \
                     patch.object(deploy, "run", side_effect=["a" * 64 if image else "",
                                                             json.dumps([info])]) as run:
                    if image == OLD and running and not oom:
                        self.assertEqual(deploy.current_revision(stack, self.state, self.journal), A)
                    else:
                        with self.assertRaisesRegex(RuntimeError, "provider-fixture"):
                            deploy.current_revision(stack, self.state, self.journal)
                    self.assertIn(str(stack.overlay), run.call_args_list[0].args)

    def test_partial_bootstrap_cannot_mutate(self):
        self.state.unlink()
        with self.assertRaisesRegex(RuntimeError, "incomplete"):
            self.go(base="bootstrap")
        self.stack.use_images.assert_not_called()

    def test_exact_running_ids_checked_before_commit(self):
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            self.go()
        new_set = self.previous | {"web": NEW}
        self.stack.use_images.assert_called_once_with(new_set, ["web"], False)
        self.stack.verify.assert_called_with(new_set, self.config)
        self.assertEqual(json.loads(self.state.read_text()), {"revision": B, "images": new_set,
                                                                "source_revisions": {"web": B},
                                                                "previous": {"revision": A, "images": self.previous}})
        self.assertFalse(self.journal.exists())

    def test_docs_only_noop_does_not_tag_load_or_restart(self):
        self.candidate.clear()
        with patch.object(deploy, "run") as cli:
            self.go()
        cli.assert_not_called()
        self.stack.use_images.assert_not_called()
        self.assertEqual(json.loads(self.state.read_text())["revision"], B)

    def test_failed_load_never_changes_containers_or_state(self):
        with patch.object(deploy, "run", side_effect=RuntimeError("disk read")):
            with self.assertRaisesRegex(RuntimeError, "disk read"):
                self.go()
        self.stack.use_images.assert_not_called()
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.assertFalse(self.journal.exists())

    def test_unhealthy_baseline_refuses_replacement_before_import(self):
        self.stack.verify.side_effect = RuntimeError("baseline unhealthy")
        before = self.state.read_bytes()
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "baseline unhealthy"):
                self.go()
        cli.assert_not_called()
        self.stack.use_images.assert_not_called()
        self.assertEqual(self.state.read_bytes(), before)
        self.assertFalse(self.journal.exists())
        self.assertEqual(deploy.FAILURE_STAGE, "baseline-verification")

    def test_failed_journal_persistence_refuses_container_replacement(self):
        before = self.state.read_bytes()
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]), \
             patch.object(deploy, "atomic_json", side_effect=OSError("journal write refused")):
            with self.assertRaisesRegex(OSError, "journal write refused"):
                self.go()
        self.stack.use_images.assert_not_called()
        self.assertEqual(self.state.read_bytes(), before)
        self.assertFalse(self.journal.exists())
        self.assertEqual(deploy.FAILURE_STAGE, "workload-apply")

    def test_verified_candidate_with_uncommitted_checkpoint_recovers_baseline(self):
        before = self.state.read_bytes()
        persist = deploy.atomic_json

        def fail_checkpoint(path, value):
            if path == self.state:
                raise OSError("checkpoint write refused")
            persist(path, value)

        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]), \
             patch.object(deploy, "atomic_json", side_effect=fail_checkpoint), \
             patch.object(deploy.signal, "signal"):
            with self.assertRaisesRegex(OSError, "checkpoint write refused"):
                self.go()
        candidate = self.previous | {"web": NEW}
        self.assertEqual(self.stack.use_images.call_args_list,
                         [unittest.mock.call(candidate, ["web"], False),
                          unittest.mock.call(self.previous, ["web"], False)])
        self.assertEqual(self.stack.verify.call_args_list,
                         [unittest.mock.call(self.previous, self.config),
                          unittest.mock.call(candidate, self.config),
                          unittest.mock.call(self.previous, self.config)])
        self.stack.verify_restored_mode.assert_called_once_with(self.previous, False)
        self.assertEqual(self.fixture_probe.call_count, 2)
        self.assertEqual(self.state.read_bytes(), before)
        self.assertFalse(self.journal.exists())

    def test_unverified_recovery_after_checkpoint_failure_holds_current(self):
        before = self.state.read_bytes()
        persist = deploy.atomic_json

        def fail_checkpoint(path, value):
            if path == self.state:
                raise OSError("checkpoint write refused")
            persist(path, value)

        self.stack.verify_restored_mode.side_effect = RuntimeError("recovery uncertain")
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]), \
             patch.object(deploy, "atomic_json", side_effect=fail_checkpoint), \
             patch.object(deploy.signal, "signal"):
            with self.assertRaisesRegex(RuntimeError, "rollback not verified"):
                self.go()
        self.assertEqual(self.state.read_bytes(), before)
        self.assertTrue(self.journal.exists())
        with self.assertRaisesRegex(RuntimeError, "pending deployment"):
            deploy.current_revision(self.stack, self.state, self.journal)

    def test_unhealthy_candidate_rolls_back_and_does_not_commit(self):
        self.stack.verify.side_effect = (None, RuntimeError("new unhealthy"), None)
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            with self.assertRaisesRegex(RuntimeError, "new unhealthy"):
                self.go()
        self.stack.use_images.assert_called_with(self.previous, ["web"], False)
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.assertFalse(self.journal.exists())
        self.assertEqual(deploy.FAILURE_STAGE, "workload-verification")

    def test_failed_rollback_keeps_recovery_journal(self):
        self.stack.verify.side_effect = (None, RuntimeError("new unhealthy"),
                                        RuntimeError("rollback unhealthy"))
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            with self.assertRaisesRegex(RuntimeError, "rollback not verified"):
                self.go()
        self.assertTrue(self.journal.exists())
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.assertEqual(deploy.FAILURE_STAGE, "rollback-verification")

    def test_stop_during_a_rollback_lets_it_finish(self):
        self.addCleanup(signal.signal, signal.SIGTERM, signal.getsignal(signal.SIGTERM))
        signal.signal(signal.SIGTERM, deploy.interrupted)

        def use_images(images, _changed, _provider):
            if images != self.previous:
                raise RuntimeError("update unhealthy")
            signal.raise_signal(signal.SIGTERM)

        self.stack.use_images.side_effect = use_images
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            with self.assertRaisesRegex(RuntimeError, "update unhealthy"):
                self.go()
        self.assertFalse(self.journal.exists())

    def test_recovers_uncommitted_prior_attempt_before_next_deploy(self):
        deploy.atomic_json(self.journal, {"previous": self.previous, "changed": ["web"],
                                         "next_revision": B})
        with patch.object(deploy, "run", side_effect=["loaded", self.image_ok()]):
            self.go()
        self.assertEqual(self.stack.use_images.call_args_list[0].args,
                         (self.previous, ["web"], False))

    def bundle(self, data, native_tag=True, source=deploy.REPOSITORY, bad_id=False,
               source_revision=B):
        folder = self.root / B
        folder.mkdir(mode=0o700)
        path = folder / "web.tar.gz"
        config = json.dumps({"config": {"Labels": {
            "org.opencontainers.image.source": source,
            "org.opencontainers.image.revision": source_revision}}}).encode()
        image = NEW if bad_id else "sha256:" + hashlib.sha256(config).hexdigest()
        file = "blobs/sha256/" + image[7:]
        encoded = json.dumps([{"Config": file, "RepoTags": [
            "roomscanner/web:ci-" + source_revision if native_tag else "roomscanner/web:local"]}]).encode()
        with tarfile.open(path, "w:gz") as tar:
            for name, value in (("manifest.json", encoded), (file, config)):
                meta = tarfile.TarInfo(name)
                meta.size = len(value)
                tar.addfile(meta, io.BytesIO(value))
        data.setdefault("sha256", deploy.sha(path))
        (folder / "testing-manifest.json").write_text(json.dumps(
            {"schema": 1, "target": deploy.TARGET_INTENT, "repository": deploy.REPOSITORY,
             "ref": "refs/heads/main", "revision": B, "base_revision": A,
             "images": {"web": {"id": image, "source_revision": source_revision} | data}}))
        (folder / "testing-manifest.sig").touch()
        return folder

    def test_distinguishes_signed_component_source_from_release_sha(self):
        folder = self.bundle({}, source_revision=A)
        with patch.object(deploy, "run"):
            rev, base, entries = deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual((rev, base, entries["web"][3]), (B, A, A))

    def test_archive_image_id_mismatch_rejected_pre_load(self):
        folder = self.bundle({}, bad_id=True)
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "archive config ID mismatch"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual(cli.call_count, 1)
        self.assertEqual(deploy.FAILURE_STAGE, "archive-provenance")

    def test_foreign_oci_provenance_rejected_pre_load(self):
        folder = self.bundle({}, source="https://github.com/outside/unrelated")
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "archive provenance"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual(cli.call_count, 1)

    def test_only_identity_can_mount_the_testing_mail_truststore(self):
        store = self.root / "data" / "rs508-mail-ca.p12"
        store.parent.mkdir(exist_ok=True)
        store.write_bytes(b"public truststore")
        mount = {"type": "bind", "source": str(store),
                 "target": "/etc/roomscanner/mail/ca.p12", "read_only": True}
        with patch.object(deploy, "trusted_mail_store") as trusted:
            deploy.guard_compose({"services": {"identity-service": {"volumes": [mount]}}}, self.root)
            trusted.assert_called_once_with(store)
        for name, changed in (("commerce-service", mount),
                              ("identity-service", {**mount, "read_only": False}),
                              ("identity-service", {**mount, "target": "/etc/other"})):
            with self.assertRaisesRegex(RuntimeError, "unexpected host mount"):
                deploy.guard_compose({"services": {name: {"volumes": [changed]}}}, self.root)

    def test_mail_truststore_rejects_untrusted_files(self):
        store = self.root / "mail.p12"
        store.write_bytes(b"public truststore")
        store.chmod(0o644)
        with patch.object(deploy, "root_chain") as chain:
            deploy.trusted_mail_store(store, os.geteuid())
            chain.assert_called_once_with(self.root)
            for mode in (0o666, 0o664, 0o600, 0o755):
                with self.subTest(mode=oct(mode)):
                    store.chmod(mode)
                    with self.assertRaises(RuntimeError):
                        deploy.trusted_mail_store(store, os.geteuid())
            store.chmod(0o444)
            with self.assertRaisesRegex(RuntimeError, "ownership"):
                deploy.trusted_mail_store(store, os.geteuid() + 1)
            os.link(store, self.root / "hardlink")
            with self.assertRaisesRegex(RuntimeError, "untrusted mail truststore"):
                deploy.trusted_mail_store(store, os.geteuid())
            link = self.root / "symlink"
            link.symlink_to(store)
            with self.assertRaisesRegex(RuntimeError, "not canonical"):
                deploy.trusted_mail_store(link, os.geteuid())
            chain.side_effect = RuntimeError("path not root-controlled")
            with self.assertRaisesRegex(RuntimeError, "root-controlled"):
                deploy.trusted_mail_store(store, os.geteuid())

    def test_no_docker_socket_mount(self):
        config = {"services": {"web": {"volumes": [
            {"type": "bind", "source": "/var/run/docker.sock",
             "target": "/var/run/docker.sock", "read_only": True}]}}}
        with self.assertRaisesRegex(RuntimeError, "unexpected host mount"):
            deploy.guard_compose(config, self.root)

    def test_host_public_port_and_hook_rejected(self):
        config = {"services": {"web": {"ports": [
            {"host_ip": "0.0.0.0", "target": 8080, "published": "3000"}]}}}
        with self.assertRaisesRegex(RuntimeError, "unexpected exposure"):
            deploy.guard_compose(config, self.root)
        with self.assertRaisesRegex(RuntimeError, "unsafe Compose option"):
            deploy.guard_compose({"services": {"web": {"post_start": [{"command": "id"}]}}},
                                 self.root)

    def ingress_config(self, **web):
        config_file = self.root.resolve() / "nginx" / "testing.conf"
        config_file.parent.mkdir(exist_ok=True)
        config_file.write_text("server {}")
        return {"services": {"api-gateway": {"networks": {"app": None, "edge": None}},
                             "web": {"networks": {"edge": None}} | web, "nginx": {
            "networks": {"edge": None},
            "ports": [{"host_ip": "127.0.0.1", "target": 8080, "published": "3000"}],
            "volumes": [{"type": "bind", "source": str(config_file),
                         "target": "/etc/nginx/conf.d/default.conf", "read_only": True}]}}}

    def test_nginx_ingress_owns_the_public_loopback_port(self):
        deploy.guard_compose(self.ingress_config(), self.root.resolve())

    def test_gateway_may_not_publish_its_readiness_port(self):
        config = self.ingress_config()
        config["services"]["api-gateway"]["ports"] = [
            {"host_ip": "127.0.0.1", "target": 8080, "published": "8080"}]
        with self.assertRaisesRegex(RuntimeError, "unexpected exposure in test service: api-gateway"):
            deploy.guard_compose(config, self.root.resolve())

    def test_gateway_readiness_uses_the_private_app_address(self):
        stack = deploy.Stack(self.root, self.root)
        stack.assert_data_services = Mock()
        stack.verify_ingress = Mock()
        stack.inspect = Mock(return_value={"Id": "a" * 64, "Image": OLD, "RestartCount": 0,
            "State": {"Running": True, "OOMKilled": False}, "Config": {"Hostname": "gateway"},
            "NetworkSettings": {"Networks": {f"{deploy.PROJECT}_app": {"IPAddress": "172.22.0.6"}}}})
        response = io.BytesIO(b'{"status":"UP"}')
        with patch.dict(deploy.PORTS, {"api-gateway": 8080}, clear=True), \
                patch.object(deploy.OPEN, "open", side_effect=[response, RuntimeError("stop")]) as request, \
                patch.object(deploy.time, "monotonic", side_effect=[0, 151]), \
                self.assertRaisesRegex(RuntimeError, "stop"):
            stack.verify({"api-gateway": OLD}, {"services": {}})
        self.assertEqual(request.call_args_list[0].args[0],
                         "http://172.22.0.6:8080/actuator/health/readiness")
        stack.inspect.assert_called_once_with("api-gateway")

    def test_web_may_not_bypass_the_ingress(self):
        config = self.ingress_config(ports=[
            {"host_ip": "127.0.0.1", "target": 8080, "published": "3000"}])
        with self.assertRaisesRegex(RuntimeError, "unexpected exposure in test service: web"):
            deploy.guard_compose(config, self.root.resolve())

    def test_ingress_mount_must_be_the_reviewed_read_only_config(self):
        for change in ({"read_only": False}, {"target": "/etc/nginx/nginx.conf"}, {"source": "/etc"}):
            with self.subTest(change=change):
                config = self.ingress_config()
                config["services"]["nginx"]["volumes"][0].update(change)
                with self.assertRaisesRegex(RuntimeError, "unexpected host mount: nginx"):
                    deploy.guard_compose(config, self.root.resolve())

    def test_stack_without_the_ingress_is_refused(self):
        services = {name: {} for name in (
            *deploy.PORTS, "postgres", "kafka", "kafka-init", "kafka-tls", "redis-identity",
            "redis-discovery", "redis-commerce", "redis-event", "redis-notification", "redis-review")}
        stack = deploy.Stack(self.root.resolve(), self.root)
        self.assertIn(str(self.root.resolve() / "compose.testing-ingress.yml"), stack.cmd)
        ingress = self.ingress_config()["services"]
        for extra, accepted in (({}, False), (ingress, True)):
            rendered = json.dumps({"name": deploy.PROJECT, "services": services | extra})
            with self.subTest(accepted=accepted), patch.object(deploy, "run", return_value=rendered):
                if accepted:
                    stack.config()
                else:
                    with self.assertRaisesRegex(RuntimeError, "unexpected Compose configuration"):
                        stack.config()

    def test_ordinary_stack_rejects_each_unselected_gmail_declaration(self):
        services = {name: {} for name in (
            *deploy.PORTS, "postgres", "kafka", "kafka-init", "kafka-tls", "redis-identity",
            "redis-discovery", "redis-commerce", "redis-event", "redis-notification", "redis-review")}
        base = {"name": deploy.PROJECT, "services": services | self.ingress_config()["services"]}
        stack = deploy.Stack(self.root.resolve(), self.root)
        variants = [
            base | {"networks": {"gmail-smtp": {"name": f"{deploy.PROJECT}_gmail-smtp"}}},
            base | {"services": base["services"] | {"commerce-service": {"networks": {"gmail-smtp": None}}}},
            base | {"services": base["services"] | {"event-service": {"extra_hosts": ["SMTP.GMAIL.COM.=192.0.2.1"]}}},
        ]
        for rendered in variants:
            with self.subTest(rendered=rendered), patch.object(deploy, "run", return_value=json.dumps(rendered)):
                with self.assertRaisesRegex(RuntimeError, "unexpected unselected Gmail path"):
                    stack.config()

    def test_declared_ingress_must_be_complete(self):
        port = {"host_ip": "127.0.0.1", "target": 8080, "published": "3000"}
        deploy.guard_ingress(self.ingress_config(), self.root.resolve())
        for service, change in (("nginx", {"ports": []}), ("nginx", {"volumes": []}),
                                ("nginx", {"networks": {}}), ("nginx", {"networks": {"edge": None, "app": None}}),
                                ("nginx", {"ports": [port | {"host_ip": "0.0.0.0"}]}),
                                ("nginx", {"ports": [port | {"protocol": "udp"}]}),
                                ("web", {"ports": [port]}), ("web", {"networks": {"app": None}}),
                                ("api-gateway", {"networks": {"edge": None}}),
                                ("api-gateway", {"ports": [port]})):
            with self.subTest(service=service, change=change):
                config = self.ingress_config()
                config["services"][service].update(change)
                with self.assertRaisesRegex(RuntimeError, "ingress|gateway"):
                    deploy.guard_ingress(config, self.root.resolve())

    def running_ingress(self):
        """Container details as Docker reports them after the switch."""
        def container(ports, mounts):
            return {"State": {"Running": True, "OOMKilled": False}, "Mounts": mounts,
                    "HostConfig": {"PortBindings": {name: rows for name, rows in ports.items() if rows}},
                    "NetworkSettings": {"Ports": ports, "Networks": {f"{deploy.PROJECT}_edge": {}}}}
        gateway = container({"8080/tcp": None}, [])
        gateway["NetworkSettings"]["Networks"][f"{deploy.PROJECT}_app"] = {}
        return {"api-gateway": gateway, "web": container({"8080/tcp": None}, []), "nginx": container(
            {"80/tcp": None, "8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "3000"}]},
            [{"Type": "bind", "Source": str(self.root / "nginx/testing.conf"), "RW": False,
              "Destination": "/etc/nginx/conf.d/default.conf"}])}

    def assert_runtime(self, containers, message=None):
        stack = deploy.Stack(self.root, self.root)
        with patch.object(stack, "inspect", side_effect=containers.__getitem__):
            if not message:
                return stack.verify_ingress()
            with self.assertRaisesRegex(RuntimeError, message):
                stack.verify_ingress()

    def test_running_ingress_must_match_the_reviewed_setup(self):
        self.assert_runtime(self.running_ingress())
        published = {"8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "3000"}]}
        for service, part, change in (
                ("nginx", "State", {"Running": False}), ("nginx", "State", {"OOMKilled": True}),
                ("nginx", "NetworkSettings", {"Ports": {}}),
                ("nginx", "NetworkSettings", {"Ports": {"8080/tcp": [{"HostIp": "0.0.0.0", "HostPort": "3000"}]}}),
                ("nginx", "NetworkSettings", {"Networks": {f"{deploy.PROJECT}_app": {}}}),
                ("web", "NetworkSettings", {"Ports": published}), ("web", "HostConfig", {"PortBindings": published}),
                ("web", "NetworkSettings", {"Networks": {}}), ("web", "State", {"Running": False})):
            with self.subTest(service=service, change=change):
                containers = self.running_ingress()
                containers[service][part].update(change)
                self.assert_runtime(containers, "ingress")

    def test_gateway_may_also_reach_the_session_cache_and_nothing_else(self):
        """The commerce routes check signed-out sessions in redis-identity."""
        for extra, allowed in (("cache-identity", True), ("data", False), ("cache-commerce", False)):
            with self.subTest(extra=extra):
                config = self.ingress_config()
                config["services"]["api-gateway"]["networks"][extra] = None
                containers = self.running_ingress()
                containers["api-gateway"]["NetworkSettings"]["Networks"][f"{deploy.PROJECT}_{extra}"] = {}
                if allowed:
                    deploy.guard_ingress(config, self.root.resolve())
                    self.assert_runtime(containers)
                    continue
                with self.assertRaisesRegex(RuntimeError, "gateway"):
                    deploy.guard_ingress(config, self.root.resolve())
                self.assert_runtime(containers, "gateway")

    def test_running_gateway_must_be_private_even_with_updated_files(self):
        binding = {"8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "8080"}]}
        for field, update in (("HostConfig", {"PortBindings": binding}),
                              ("NetworkSettings", {"Ports": binding}),
                              ("NetworkSettings", {"Networks": {f"{deploy.PROJECT}_edge": {}}})):
            with self.subTest(field=field, update=update):
                containers = self.running_ingress()
                containers["api-gateway"][field].update(update)
                self.assert_runtime(containers, "gateway")

    def test_running_ingress_must_use_the_reviewed_read_only_file(self):
        for change in ({"RW": True}, {"Source": "/tmp/other.conf"}, {"Destination": "/etc/nginx/nginx.conf"}):
            with self.subTest(change=change):
                containers = self.running_ingress()
                containers["nginx"]["Mounts"][0].update(change)
                self.assert_runtime(containers, "ingress")
        containers = self.running_ingress()
        containers["nginx"]["Mounts"].clear()
        self.assert_runtime(containers, "ingress")

    def test_current_refuses_a_guest_that_has_only_the_new_files(self):
        self.stack.verify_ingress.side_effect = RuntimeError("ingress is not running as reviewed")
        for state_exists in (True, False):
            with self.subTest(state_exists=state_exists):
                if not state_exists:
                    self.state.unlink()
                with self.assertRaisesRegex(RuntimeError, "ingress"):
                    deploy.current_revision(self.stack, self.state, self.journal)

    def test_deployment_health_includes_the_running_ingress(self):
        stack = deploy.Stack(self.root, self.root)
        with patch.object(stack, "assert_data_services"), \
                patch.object(stack, "verify_ingress", side_effect=RuntimeError("ingress is wrong")) as check, \
                patch.object(deploy.time, "monotonic", side_effect=[0, 151]), \
                self.assertRaisesRegex(RuntimeError, "ingress is wrong"):
            stack.verify({}, {"services": {}})
        check.assert_called_once_with()

    def test_target_check_covers_the_ingress_config(self):
        stack = self.root / "roomscanner-feature-test"
        target, key, mid = (self.root / p for p in ("target", "key", "mid"))
        target.write_text(json.dumps({"machine_id": "vm6", "project": deploy.PROJECT,
                                      "stack_directory": str(stack),
                                      "state_directory": str(self.root / "state")}))
        mid.write_text("vm6")
        with patch.multiple(deploy, TARGET=target, KEY=key, MACHINE=mid), \
             patch.object(deploy, "secure") as secure, patch.object(deploy, "root_chain") as chain, \
             patch.object(deploy, "run", return_value=""):
            deploy.check_target()
        self.assertIn(unittest.mock.call(stack / "nginx" / "testing.conf", 0), secure.mock_calls)
        self.assertIn(unittest.mock.call(stack / "nginx"), chain.mock_calls)

    def test_testing_ingress_keeps_the_https_edge_headers(self):
        nginx = Path(__file__).resolve().parents[3] / "infra" / "nginx"
        headers = [[line.strip() for line in (nginx / name).read_text().splitlines()
                    if line.strip().startswith("add_header ")] for name in ("testing.conf", "https.conf.template")]
        self.assertTrue(headers[0])
        self.assertEqual(*headers)

    def test_untrusted_stack_parent_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "path not root-controlled"):
            deploy.root_chain(self.root)

    def test_partial_artifact_rejected_on_checksum(self):
        folder = self.bundle({"sha256": "0" * 64})
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "checksum"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        self.assertEqual(cli.call_args.args[:3], ("openssl", "dgst", "-sha256"))
        self.assertEqual(cli.call_count, 1)
        self.assertEqual(deploy.FAILURE_STAGE, "archive-checksum")

    def test_canonical_tag_prevents_existing_tag_clobber(self):
        folder = self.bundle({}, native_tag=False)
        with patch.object(deploy, "run"):
            with self.assertRaisesRegex(RuntimeError, "non-canonical archive tag"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)

    def test_browser_fixture_gate_requires_id_and_name(self):
        good = {"providerName": "Tokyo Bay Hotel", "providerId": "01a1f640-bc00-7cf6-bcad-121d5cd73070"}
        for items, accepted in [([good], True), ([], False), ([good | {"providerId": "other"}], False),
                                ([good | {"providerName": "Another Hotel"}], False)]:
            with self.subTest(items=items):
                response = io.BytesIO(json.dumps({"items": items}).encode())
                response.status = 200
                with patch.object(deploy.OPEN, "open", return_value=response) as request:
                    if accepted:
                        deploy.verify_testing_fixture_once()
                    else:
                        with self.assertRaisesRegex(RuntimeError, "expected Tokyo Bay"):
                            deploy.verify_testing_fixture_once()
                    self.assertIn("127.0.0.1:3000/api/providers/search?", request.call_args.args[0])

    def test_signed_zero_image_candidate_verifies_fixture_before_advancing(self):
        self.candidate = {}
        self.go()
        self.fixture_probe.assert_called_once()
        self.stack.use_images.assert_not_called()
        self.assertEqual(json.loads(self.state.read_text())["revision"], B)

    def test_fixture_failure_rolls_back_candidate_not_previous(self):
        self.candidate = {"discovery-service": (self.root / "disk.tar.gz",
                          "roomscanner/discovery-service:ci-" + B, NEW, B)}
        with patch.object(deploy, "run", return_value=self.image_ok()), \
             patch.object(deploy, "verify_testing_fixture", side_effect=[RuntimeError("missing fixture"), None]) as probe:
            with self.assertRaisesRegex(RuntimeError, "missing fixture"):
                self.go()
        self.assertEqual(probe.call_count, 2)
        self.assertEqual(json.loads(self.state.read_text())["revision"], A)
        self.stack.use_images.assert_called_with(self.previous, ["discovery-service"], False)

    def test_search_gateway_404_explicitly_blocks_feature_acceptance(self):
        fake = urllib.error.HTTPError("http://localhost", 404, "not found", {}, io.BytesIO(b"{}"))
        with patch.object(deploy.OPEN, "open", side_effect=fake) as request:
            status = deploy.browser_search_status()
        self.assertIn("BLOCKED #229", status)
        self.assertIn("/api/providers/search?", request.call_args.args[0])

    def test_typed_search_unavailable_not_fixture_claim(self):
        fake = urllib.error.HTTPError("http://localhost", 503, "not available", {},
                                      io.BytesIO(b'{"code":"SEARCH_UNAVAILABLE"}'))
        with patch.object(deploy.OPEN, "open", side_effect=fake):
            status = deploy.browser_search_status()
        self.assertIn("expected typed unavailable", status)
        self.assertIn("no Catalogue verified", status)

    def test_verified_signature_then_tampered_manifest_rejected(self):
        folder = self.bundle({})
        private, public = self.root / "handoff.key", self.root / "handoff.pub"
        manifest, signature = folder / "testing-manifest.json", folder / "testing-manifest.sig"
        def openssl(*args):
            subprocess.run(("openssl", *map(str, args)), check=True, capture_output=True)
        openssl("genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256",
                "-out", private)
        openssl("pkey", "-in", private, "-pubout", "-out", public)
        openssl("dgst", "-sha256", "-sign", private, "-out", signature, manifest)
        with patch.object(deploy, "KEY", public):
            deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
            with manifest.open("a") as file:
                file.write("\n")
            with self.assertRaises(subprocess.CalledProcessError):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, B)

    def test_cli_source_mismatch_rejected_before_signature(self):
        folder = self.bundle({})
        with patch.object(deploy, "run") as cli:
            with self.assertRaisesRegex(RuntimeError, "bad requested source SHA"):
                deploy.load_bundle(folder, {"inbox": str(self.root)}, A)
        cli.assert_not_called()
        self.assertEqual(deploy.FAILURE_STAGE, "bundle-validation")

    def test_complete_archive_yields_expected_image(self):
        folder = self.bundle({})
        with patch.object(deploy, "run"):
            rev, base, entries = deploy.load_bundle(folder, {"inbox": str(self.root)}, B)
        image = json.loads((folder / "testing-manifest.json").read_text())["images"]["web"]["id"]
        self.assertEqual((rev, base, entries["web"][2]), (B, A, image))

    def oci_archive(self, config_digest=None, layer="sha256:" + "d" * 64):
        """A docker save archive as written by the containerd image store."""
        config = json.dumps({"config": {"Labels": {
            "org.opencontainers.image.source": deploy.REPOSITORY,
            "org.opencontainers.image.revision": B}}}).encode()
        config_id = "sha256:" + hashlib.sha256(config).hexdigest()
        media = "application/vnd.oci.image.manifest.v1+json"
        manifest = json.dumps({"schemaVersion": 2, "mediaType": media,
            "config": {"digest": config_digest or config_id, "size": len(config)},
            "layers": [{"digest": layer}]}).encode()
        manifest_id = "sha256:" + hashlib.sha256(manifest).hexdigest()
        tag = "roomscanner/web:ci-" + B
        members = {
            "manifest.json": json.dumps([{"Config": "blobs/sha256/" + config_id[7:],
                "RepoTags": [tag], "Layers": ["blobs/sha256/" + "d" * 64]}]).encode(),
            "index.json": json.dumps({"schemaVersion": 2, "manifests": [
                {"mediaType": media, "digest": manifest_id, "size": len(manifest)}]}).encode(),
            "blobs/sha256/" + config_id[7:]: config,
            "blobs/sha256/" + manifest_id[7:]: manifest}
        path = self.root / "oci.tar.gz"
        with tarfile.open(path, "w:gz") as tar:
            for name, value in members.items():
                meta = tarfile.TarInfo(name)
                meta.size = len(value)
                tar.addfile(meta, io.BytesIO(value))
        return path, tag, config_id, manifest_id

    def test_oci_archive_binds_signed_config_to_containerd_image_id(self):
        path, tag, config_id, manifest_id = self.oci_archive()
        self.assertEqual(deploy.check_archive(path, "web", tag, B, config_id),
                         (config_id, manifest_id))

    def test_oci_manifest_for_other_config_or_layers_rejected(self):
        for changed in ({"config_digest": OLD}, {"layer": NEW}):
            with self.subTest(changed):
                path, tag, config_id, _ = self.oci_archive(**changed)
                with self.assertRaisesRegex(RuntimeError, "does not bind"):
                    deploy.check_archive(path, "web", tag, B, config_id)

    def test_loaded_image_must_match_the_signed_or_bound_id(self):
        bound = "sha256:" + "c" * 64
        for loaded, accepted in ((bound, True), (OLD, False)):
            with self.subTest(accepted=accepted):
                deploy.atomic_json(self.state, {"revision": A, "images": self.previous})
                self.candidate["web"] = (self.root / "disk.tar.gz", "roomscanner/web:ci-" + B,
                                         (NEW, bound), B)
                self.stack.inspect.return_value = {"Image": OLD}
                with patch.object(deploy, "run", return_value=self.image_ok().replace(NEW, loaded)):
                    if accepted:
                        self.go()
                    else:
                        with self.assertRaisesRegex(RuntimeError, "image-id mismatch: web"):
                            self.go()
                active = json.loads(self.state.read_text())
                self.assertEqual(active["images"]["web"], bound if accepted else OLD)

    def test_checkpoint_keeps_only_the_preceding_release(self):
        deploy.atomic_json(self.state, {"revision": A, "images": self.previous,
                                        "previous": {"revision": C, "images": self.previous}})
        with patch.object(deploy, "run", return_value=self.image_ok()):
            self.go()
        self.assertEqual(json.loads(self.state.read_text())["previous"],
                         {"revision": A, "images": self.previous})

    def test_update_without_image_changes_keeps_the_last_different_release(self):
        with patch.object(deploy, "run", return_value=self.image_ok()):
            self.go()
        images = json.loads(self.state.read_text())["images"]
        self.stack.inspect.side_effect = lambda unit: {"Image": images[unit]}
        self.candidate.clear()
        for revision, base in ((C, B), (D, C)):
            self.go(revision, base)
        active = json.loads(self.state.read_text())
        self.assertEqual(active["previous"], {"revision": A, "images": self.previous})
        self.assertEqual((active["images"], active["unchanged"]), (images, [C, B]))

        # A later failed update restores the running images and leaves the checkpoint alone.
        self.candidate["api-gateway"] = (self.root / "gw", "roomscanner/api-gateway:ci-" + B, NEW, B)
        self.stack.verify.side_effect = (None, RuntimeError("new unhealthy"), None)
        with patch.object(deploy, "run", return_value=self.image_ok()):
            with self.assertRaisesRegex(RuntimeError, "new unhealthy"):
                self.go("e" * 40, D)
        self.stack.use_images.assert_called_with(images, ["api-gateway"], False)
        self.assertEqual(json.loads(self.state.read_text()), active)

        # The next image change makes the running release the checkpoint and restarts the list.
        self.stack.verify.side_effect = None
        with patch.object(deploy, "run", return_value=self.image_ok()):
            self.go("e" * 40, D)
        active = json.loads(self.state.read_text())
        self.assertEqual((active["previous"]["revision"], active["previous"]["images"]), (D, images))
        self.assertNotIn("unchanged", active)
        self.assertNotIn("unchanged", active["previous"])


class FixtureGateTest(unittest.TestCase):
    def test_provider_room_failure_resets_both_probes(self):
        elapsed = 0
        checks = []

        def sleep(seconds):
            nonlocal elapsed
            elapsed += seconds

        def respond(url, timeout):
            self.assertGreater(timeout, 0)
            self.assertLessEqual(timeout, 8)
            if "/rooms?" in url:
                checks.append(("rooms", elapsed))
                if elapsed == 15:
                    raise OSError("rooms unavailable")
                body = {"providerName": "Tokyo Bay Hotel", "rooms": [{"roomId": "a"}]}
            else:
                checks.append(("search", elapsed))
                body = {"items": [{"providerName": "Tokyo Bay Hotel",
                                   "providerId": "01a1f640-bc00-7cf6-bcad-121d5cd73070"}]}
            response = io.BytesIO(json.dumps(body).encode())
            response.status = 200
            return response

        with (patch.object(deploy.OPEN, "open", side_effect=respond),
              patch.object(deploy.time, "monotonic", side_effect=lambda: elapsed),
              patch.object(deploy.time, "sleep", side_effect=sleep)):
            deploy.verify_testing_fixture(provider=True)
        self.assertEqual(checks, [(route, at) for at in (0, 15, 17, 32)
                                  for route in ("search", "rooms")])

    def test_slow_http_body_cannot_exceed_total_deadline(self):
        started = threading.Event()
        body = json.dumps({"items": [{"providerName": "Tokyo Bay Hotel",
                                     "providerId": "01a1f640-bc00-7cf6-bcad-121d5cd73070"}]}).encode()

        class SlowFixture(BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                try:
                    for byte in body:
                        self.wfile.write(bytes([byte]))
                        self.wfile.flush()
                        started.set()
                        time.sleep(0.04)
                except OSError:
                    pass

            def log_message(self, *args):
                pass

        with ThreadingHTTPServer(("127.0.0.1", 0), SlowFixture) as server:
            thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
            thread.start()
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            url = f"http://127.0.0.1:{server.server_port}/fixture"
            try:
                with (patch.object(deploy, "FIXTURE_CHECK_SECONDS", 0.35),
                      patch.object(deploy.OPEN, "open", side_effect=lambda _, timeout: opener.open(url, timeout=timeout)),
                      self.assertRaisesRegex(RuntimeError, "did not stabilize")):
                    before = time.monotonic()
                    try:
                        deploy.verify_testing_fixture()
                    finally:
                        elapsed = time.monotonic() - before
                self.assertTrue(started.is_set(), "the local HTTP response must have started")
                self.assertLess(elapsed, 2, "the entire response must respect the deadline")
            finally:
                server.shutdown()
                thread.join()

    def test_slow_response_is_interrupted_at_deadline(self):
        elapsed = 0

        def probe(*, provider, timeout):
            nonlocal elapsed
            elapsed = 86
            import signal
            handler = signal.getsignal(signal.SIGALRM)
            elapsed = 90
            handler(signal.SIGALRM, None)

        with (patch.object(deploy, "verify_testing_fixture_once", side_effect=probe),
              patch.object(deploy.time, "monotonic", side_effect=lambda: elapsed),
              patch.object(deploy.time, "sleep", return_value=None),
              self.assertRaisesRegex(RuntimeError, "did not stabilize")):
            deploy.verify_testing_fixture()
        self.assertEqual(elapsed, 90)

    def test_fixture_gate_waits_for_recovery_after_a_transient_success(self):
        elapsed = 0
        attempts = []

        def probe(*, provider, timeout):
            attempts.append(elapsed)
            if elapsed < 4 or 17 <= elapsed < 45:
                raise OSError("HTTP 503")

        def sleep(seconds):
            nonlocal elapsed
            elapsed += seconds

        with (patch.object(deploy, "verify_testing_fixture_once", side_effect=probe),
              patch.object(deploy.time, "monotonic", side_effect=lambda: elapsed),
              patch.object(deploy.time, "sleep", side_effect=sleep)):
            deploy.verify_testing_fixture()
        self.assertEqual(attempts[:4], [0, 2, 4, 19])
        self.assertEqual(attempts[-2:], [45, 60])

    def test_fixture_gate_rejects_permanent_failure_or_a_late_single_success(self):
        for first_success in (None, 86):
            with self.subTest(first_success=first_success):
                elapsed = 0

                def probe(*, provider, timeout):
                    self.assertLessEqual(timeout, 90 - elapsed)
                    if first_success is None or elapsed < first_success:
                        raise OSError("HTTP 503")

                def sleep(seconds):
                    nonlocal elapsed
                    elapsed += seconds

                with (patch.object(deploy, "verify_testing_fixture_once", side_effect=probe),
                      patch.object(deploy.time, "monotonic", side_effect=lambda: elapsed),
                      patch.object(deploy.time, "sleep", side_effect=sleep),
                      self.assertRaisesRegex(RuntimeError, "did not stabilize")):
                    deploy.verify_testing_fixture()
                self.assertEqual(elapsed, 90)


class RetentionTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.inbox = Path(temp.name) / "inbox"
        self.inbox.mkdir(mode=0o700)
        self.state, self.journal = (Path(temp.name) / name for name in ("active.json", "pending.json"))
        release = lambda revision, image: {"revision": revision,
                                           "images": dict.fromkeys(deploy.PORTS, image)}
        self.active = release(B, NEW) | {"previous": release(A, OLD)}
        deploy.atomic_json(self.state, self.active)
        for revision, base in ((A, C), (B, A), (C, "bootstrap")):
            self.folder(revision, base)
        self.expired = "roomscanner/web:ci-" + C
        rows = [f"roomscanner/{unit} testing-{image[7:]} {image}"
                for unit in deploy.PORTS for image in (OLD, NEW)]
        rows += [f"roomscanner/web ci-{C} sha256:{'c' * 64}", f"postgres 17 sha256:{'e' * 64}"]
        self.rows = rows
        self.removed = []
        self.container_image = ""
        for name, value in (("root_chain", None), ("current_revision", B)):
            patcher = patch.object(deploy, name, return_value=value)
            patcher.start()
            self.addCleanup(patcher.stop)
        patcher = patch.object(deploy, "run", side_effect=self.cli)
        patcher.start()
        self.addCleanup(patcher.stop)

    def folder(self, revision, base):
        path = self.inbox / revision
        path.mkdir()
        manifest = path / "testing-manifest.json"
        manifest.write_text(json.dumps({"revision": revision, "base_revision": base,
            "target": deploy.TARGET_INTENT, "repository": deploy.REPOSITORY,
            "ref": "refs/heads/main", "images": {}}))
        manifest.chmod(0o600)
        signature = path / "testing-manifest.sig"
        signature.touch(mode=0o600)

    def cli(self, *args, **_kwargs):
        command = args[len(deploy.DOCKER):] if args[0] != "openssl" else ("openssl",)
        if command[:2] == ("image", "rm"):
            self.removed += [arg for arg in command[2:] if not arg.startswith("-")]
        if command[0] == "ps":
            return "container" if self.container_image else ""
        if command[:2] == ("container", "inspect"):
            return self.container_image
        return "\n".join(self.rows) if command[:2] == ("image", "ls") else ""

    def retain(self, preview=False):
        with redirect_stdout(io.StringIO()) as output:
            deploy.retain(Mock(), self.state, self.journal, self.inbox, preview=preview)
        return output.getvalue()

    def kept(self):
        return {path.name for path in self.inbox.iterdir()}

    def test_keeps_active_and_previous_and_expires_older_release(self):
        self.retain()
        self.assertEqual((self.kept(), self.removed), ({A, B}, [self.expired]))

    def test_rollback_set_survives_updates_without_image_changes(self):
        self.folder(D, B)
        deploy.atomic_json(self.state, self.active | {"revision": D, "unchanged": [B]})
        self.retain()
        self.assertEqual((self.kept(), self.removed), ({A, B, D}, [self.expired]))

    def test_rollback_images_survive_a_real_no_image_update_then_a_failed_one(self):
        images = self.active["images"]
        stack = Mock()
        stack.inspect.side_effect = lambda unit: {"Image": images[unit]}
        with patch.object(deploy, "verify_testing_fixture"):
            deploy.transact(stack, self.state, self.journal, D, B, {}, {})
            self.folder(D, B)
            self.retain()
            settled = json.loads(self.state.read_text())
            self.assertEqual((self.kept(), self.removed), ({A, B, D}, [self.expired]))

            # The next image fails its readiness check, and the running images are restored.
            broken = "sha256:" + "f" * 64
            loaded = json.dumps([{"Id": broken, "Config": {"Labels": {
                "org.opencontainers.image.revision": "f" * 40,
                "org.opencontainers.image.source": deploy.REPOSITORY}}}])
            stack.verify.side_effect = (None, RuntimeError("new unhealthy"), None)
            candidate = {"web": (self.inbox / "web", "roomscanner/web:ci-" + "f" * 40, broken, "f" * 40)}
            with patch.object(deploy, "run", return_value=loaded):
                with self.assertRaisesRegex(RuntimeError, "new unhealthy"):
                    deploy.transact(stack, self.state, self.journal, "f" * 40, D, candidate, {})
        stack.use_images.assert_called_with(images, ["web"], False)
        self.assertEqual(json.loads(self.state.read_text()), settled)
        self.retain()
        self.assertEqual(self.kept(), {A, B, D})
        self.assertFalse(any(OLD[7:] in tag for tag in self.removed))

    def test_broken_chain_to_the_rollback_set_stops_before_deleting(self):
        self.folder(D, C)
        deploy.atomic_json(self.state, self.active | {"revision": D, "unchanged": [B]})
        with self.assertRaisesRegex(RuntimeError, "rollback base mismatch: " + D):
            self.retain()
        self.assertEqual((self.kept(), self.removed), ({A, B, C, D}, []))

    def test_checkpoint_with_the_running_images_defers_cleanup(self):
        same = self.active["previous"] | {"images": self.active["images"]}
        deploy.atomic_json(self.state, self.active | {"previous": same})
        self.assertIn("no different release to roll back to", self.retain())
        self.assertEqual((self.kept(), self.removed), ({A, B, C}, []))

    def test_image_used_by_any_container_is_kept(self):
        self.container_image = "sha256:" + "c" * 64
        self.retain()
        self.assertEqual(self.removed, [])

    def test_upload_in_progress_defers_cleanup(self):
        fd = os.open(self.inbox, os.O_DIRECTORY)
        self.addCleanup(os.close, fd)
        fcntl.flock(fd, fcntl.LOCK_EX)
        self.assertIn("upload in progress", self.retain())
        self.assertEqual((self.kept(), self.removed), ({A, B, C}, []))

    def test_preview_changes_nothing(self):
        self.assertIn("expire bundle " + C, self.retain(preview=True))
        self.assertEqual((self.kept(), self.removed), ({A, B, C}, []))

    def test_pending_deployment_defers_cleanup(self):
        self.journal.touch()
        self.assertIn("deferred", self.retain())
        self.assertEqual((self.kept(), self.removed), ({A, B, C}, []))

    def test_missing_rollback_image_stops_before_deleting(self):
        self.rows.remove(f"roomscanner/web testing-{OLD[7:]} {OLD}")
        with self.assertRaisesRegex(RuntimeError, "missing rollback image: web"):
            self.retain()
        self.assertEqual((self.kept(), self.removed), ({A, B, C}, []))

    def test_unexpected_file_in_old_bundle_is_left_alone(self):
        (self.inbox / C / "notes.txt").touch()
        self.retain()
        self.assertEqual(self.kept(), {A, B, C})


class RetiredTrustTest(unittest.TestCase):
    """Fresh disposable signing pairs only; no deployment or real credentials."""
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.inbox = self.root / "inbox"
        self.inbox.mkdir(mode=0o700)
        self.state = self.root / "active.json"
        self.commissioned = self.root / "commissioned.json"
        self.old_private, self.old_public = self.root / "old.key", self.root / "old.pub"
        self.new_private, self.new_public = self.root / "new.key", self.root / "new.pub"
        for private, public in ((self.old_private, self.old_public), (self.new_private, self.new_public)):
            self.openssl("genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", private)
            self.openssl("pkey", "-in", private, "-pubout", "-out", public)
        self.calls = []
        for name, value in (("KEY", self.new_public), ("RETIRED_KEY", self.old_public),
                            ("TRUST_COMMISSIONED", self.commissioned), ("root_chain", Mock())):
            patcher = patch.object(deploy, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        real_secure = deploy.secure
        def fixture_secure(path, owner):
            # CI is intentionally unprivileged. Model only root ownership of its
            # two synthetic public files and commissioning record; keep type/mode checks.
            if path in (self.old_public, self.new_public, self.commissioned):
                self.assertEqual(owner, 0)
                owner = os.geteuid()
            return real_secure(path, owner)
        patcher = patch.object(deploy, "secure", side_effect=fixture_secure)
        patcher.start()
        self.addCleanup(patcher.stop)
        patcher = patch.object(deploy, "run", side_effect=self.verify)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.pair(A, "bootstrap", self.old_private)
        self.pair(B, A, self.old_private)
        self.records = {revision: self.record(revision) for revision in (A, B)}
        self.target = {"inbox": str(self.inbox), "retired_trust": {"schema": 1,
            "active_key_sha256": deploy.sha(self.new_public), "retired_key_sha256": deploy.sha(self.old_public),
            "records": self.records}}
        self.accept(B, A)
        self.target["retired_trust"].update({"anchor_revision": B,
                                            "accepted_state_sha256": deploy.sha(self.state)})
        self.commission()

    def commission(self):
        # Synthetic fixture only; production code never writes this protected record.
        trust = self.target["retired_trust"]
        self.commissioned.write_text(json.dumps({"schema": 1, "anchor_revision": trust["anchor_revision"],
            "accepted_state_sha256": trust["accepted_state_sha256"],
            "trust_policy_sha256": deploy.trust_policy_digest(trust)}))
        self.commissioned.chmod(0o644)

    @staticmethod
    def openssl(*args):
        return subprocess.run(("openssl", *map(str, args)), check=True, capture_output=True,
                              text=True).stdout.strip()

    def verify(self, *args, **_kwargs):
        self.assertEqual(args[0], "openssl", "offline trust test must never call Docker or network")
        if args[1] == "dgst":
            self.calls.append(Path(args[args.index("-verify") + 1]))
        return self.openssl(*args[1:])

    def pair(self, revision, base, private):
        folder = self.inbox / revision
        folder.mkdir(mode=0o700)
        manifest, signature = folder / "testing-manifest.json", folder / "testing-manifest.sig"
        manifest.write_text(json.dumps({"schema": 1, "revision": revision, "base_revision": base,
            "target": deploy.TARGET_INTENT, "repository": deploy.REPOSITORY,
            "ref": "refs/heads/main", "images": {}}))
        self.openssl("dgst", "-sha256", "-sign", private, "-out", signature, manifest)
        return folder

    def record(self, revision):
        return {"manifest_sha256": deploy.sha(self.inbox / revision / "testing-manifest.json"),
                "signature_sha256": deploy.sha(self.inbox / revision / "testing-manifest.sig")}

    def accept(self, revision, previous, unchanged=()):
        release = lambda rev, image: {"revision": rev, "images": dict.fromkeys(deploy.PORTS, image)}
        active = release(revision, NEW) | {"previous": release(previous, OLD), "unchanged": list(unchanged)}
        self.state.write_text(json.dumps(active))
        self.state.chmod(0o600)

    def test_exact_accepted_old_pairs_only_and_new_active_release(self):
        deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [self.old_public, self.old_public])
        self.calls.clear()
        fresh = self.pair(C, B, self.new_private)
        self.assertEqual(deploy.load_bundle(fresh, self.target, C), (C, B, {}))
        self.assertEqual(self.calls, [self.new_public])
        self.accept(C, B)
        self.calls.clear()
        deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [self.new_public, self.old_public])
        self.pair(D, C, self.new_private)
        self.accept(D, C)
        self.calls.clear()
        deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [self.new_public, self.new_public])

    def test_new_zero_image_checkpoint_preserves_anchored_retired_suffix(self):
        self.pair(C, B, self.new_private)
        self.accept(C, A, unchanged=[B])
        deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [self.new_public, self.old_public, self.old_public])

    def test_retired_pairs_never_admit_ordinary_candidates(self):
        with self.assertRaises(subprocess.CalledProcessError):
            deploy.load_bundle(self.inbox / B, self.target, B)
        self.assertEqual(self.calls, [self.new_public])
        self.calls.clear()
        fresh = self.pair(C, B, self.old_private)
        with self.assertRaises(subprocess.CalledProcessError):
            deploy.load_bundle(fresh, self.target, C)
        self.assertEqual(self.calls, [self.new_public])

    def test_exact_manifest_and_signature_pins_both_required(self):
        for file in ("testing-manifest.json", "testing-manifest.sig"):
            with self.subTest(file=file):
                path = self.inbox / B / file
                original = path.read_bytes()
                path.write_bytes(original + b"\n")
                try:
                    with self.assertRaisesRegex(RuntimeError, "differs from independently reviewed pin"):
                        deploy.verify_migrated_lineage(self.state, self.target)
                    self.assertEqual(self.calls, [])
                finally:
                    path.write_bytes(original)

    def test_unlisted_new_accepted_record_uses_active_without_fallback(self):
        self.pair(C, B, self.old_private)
        self.accept(C, B)
        with self.assertRaises(subprocess.CalledProcessError):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [self.new_public])

    def test_initial_anchor_requires_complete_original_state_and_every_record(self):
        original = self.state.read_bytes()
        self.state.write_bytes(original + b"\n")
        with self.assertRaisesRegex(RuntimeError, "anchor or lineage differs"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.state.write_bytes(original)
        self.records[C] = self.records[A]
        self.commission()
        with self.assertRaisesRegex(RuntimeError, "anchor or lineage differs"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.records.pop(C)
        self.records.pop(A)
        self.commission()
        # A newly generated signature must not replace an omitted original pair.
        folder = self.inbox / A
        self.openssl("dgst", "-sha256", "-sign", self.new_private,
                     "-out", folder / "testing-manifest.sig", folder / "testing-manifest.json")
        with self.assertRaisesRegex(RuntimeError, "anchor or lineage differs"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [])

    def test_missing_bundle_and_wrong_accepted_lineage_hold(self):
        self.pair(C, D, self.new_private)
        self.accept(C, B)
        with self.assertRaisesRegex(RuntimeError, "rollback base mismatch"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.accept(B, A)
        (self.inbox / A / "testing-manifest.sig").unlink()
        with self.assertRaises(FileNotFoundError):
            deploy.verify_migrated_lineage(self.state, self.target)

    def test_historical_continuation_must_remain_anchored_suffix(self):
        self.pair(C, A, self.new_private)
        self.accept(C, A)
        with self.assertRaisesRegex(RuntimeError, "invalid historical continuation"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.accept(A, B)
        with self.assertRaisesRegex(RuntimeError, "invalid historical continuation"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [])

    def test_commissioning_marker_is_required_and_bound_to_exact_policy(self):
        self.records[C] = self.records[A]
        with self.assertRaisesRegex(RuntimeError, "marker differs"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.records.pop(C)
        self.commissioned.unlink()
        with self.assertRaisesRegex(RuntimeError, "not been commissioned"):
            deploy.verify_migrated_lineage(self.state, self.target)
        fresh = self.pair(C, B, self.new_private)
        self.accept(C, B)
        with self.assertRaisesRegex(RuntimeError, "not been commissioned"):
            deploy.verify_migrated_lineage(self.state, self.target)
        with self.assertRaisesRegex(RuntimeError, "not been commissioned"):
            deploy.load_bundle(fresh, self.target, C)
        with self.assertRaisesRegex(RuntimeError, "must start at original accepted anchor"):
            deploy.verify_migrated_lineage(self.state, self.target, preflight=True,
                                           journal_file=self.root / "pending.json")
        self.assertFalse(self.commissioned.exists())
        self.assertEqual(self.calls, [])

    def test_preflight_requires_original_settled_state_and_no_existing_marker(self):
        journal = self.root / "pending.json"
        with self.assertRaisesRegex(RuntimeError, "already commissioned"):
            deploy.verify_migrated_lineage(self.state, self.target, preflight=True, journal_file=journal)
        self.commissioned.unlink()
        journal.touch(mode=0o600)
        with self.assertRaisesRegex(RuntimeError, "pending deployment blocks"):
            deploy.verify_migrated_lineage(self.state, self.target, preflight=True, journal_file=journal)
        journal.unlink()
        deploy.verify_migrated_lineage(self.state, self.target, preflight=True, journal_file=journal)
        self.assertEqual(self.calls, [self.old_public, self.old_public])
        self.assertFalse(self.commissioned.exists())
        self.accept(B, C)
        with self.assertRaisesRegex(RuntimeError, "anchor or lineage differs"):
            deploy.verify_migrated_lineage(self.state, self.target, preflight=True, journal_file=journal)

    def test_local_preflight_reconciles_original_anchor_without_writing_or_loading(self):
        self.commissioned.unlink()
        lock = self.root / "lock"
        lock.touch(mode=0o600)
        lock.chmod(0o600)
        target = self.target | {"state_directory": str(self.root)}
        stack = Mock()
        with patch.object(deploy, "check_target", return_value=(self.root, target)) as check, \
             patch.object(deploy, "Stack", return_value=stack), \
             patch.object(deploy, "current_revision", return_value=B) as current, \
             patch.object(deploy, "load_bundle") as load, patch.object(deploy, "transact") as transact, \
             patch.object(deploy.sys, "argv", ["apply.py", "--retired-trust-preflight"]), \
             redirect_stdout(io.StringIO()) as output:
            deploy.main()
        check.assert_called_once_with(trust_preflight=True)
        current.assert_called_once_with(stack, self.state, self.root / "pending.json", stack.config.return_value)
        load.assert_not_called()
        transact.assert_not_called()
        self.assertIn("operator commissioning still required", output.getvalue())
        self.assertFalse(self.commissioned.exists())

    def test_malformed_accepted_state_fails_closed(self):
        self.state.write_text("[]")
        with self.assertRaisesRegex(RuntimeError, "invalid accepted deployment state"):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [])

    def test_cli_holds_current_and_fresh_apply_before_workload_on_retained_drift(self):
        target = self.target | {"state_directory": str(self.root)}
        lock = self.root / "lock"
        lock.touch(mode=0o600)
        lock.chmod(0o600)
        fresh = self.pair(C, B, self.new_private)
        manifest = self.inbox / B / "testing-manifest.json"
        manifest.write_bytes(manifest.read_bytes() + b"\n")
        stack = Mock()
        with patch.object(deploy, "check_target", return_value=(self.root, target)), \
             patch.object(deploy, "Stack", return_value=stack), \
             patch.object(deploy, "load_bundle") as load, \
             patch.object(deploy, "transact") as transact:
            for args in (["--current"], ["--source-sha", C, "--bundle", str(fresh)]):
                with self.subTest(args=args), patch.object(deploy.sys, "argv", ["apply.py", *args]):
                    with self.assertRaisesRegex(RuntimeError, "differs from independently reviewed pin"):
                        deploy.main()
                    self.assertEqual(deploy.FAILURE_STAGE, "bundle-signature")
            load.assert_not_called()
            transact.assert_not_called()
            stack.config.assert_not_called()

    def test_no_migration_without_existing_checkpoint(self):
        self.state.unlink()
        with self.assertRaises(FileNotFoundError):
            deploy.verify_migrated_lineage(self.state, self.target)
        self.assertEqual(self.calls, [])

    def test_no_implicit_retired_authority_and_key_pin_drift(self):
        with self.assertRaisesRegex(RuntimeError, "configuration missing"):
            deploy.trust_records({})
        original = self.old_public.read_bytes()
        self.old_public.write_bytes(original + b"\n")
        with self.assertRaisesRegex(RuntimeError, "differs from reviewed pin"):
            deploy.trust_records(self.target)
        self.old_public.unlink()
        with self.assertRaises(FileNotFoundError):
            deploy.trust_records(self.target)
        with self.assertRaisesRegex(RuntimeError, "configuration missing"):
            deploy.trust_records({})
        self.commissioned.unlink()
        self.assertIsNone(deploy.trust_records({}))

    def test_distinct_actual_public_keys_and_strict_schema(self):
        self.old_public.write_bytes(self.new_public.read_bytes() + b"\n")
        self.target["retired_trust"]["retired_key_sha256"] = deploy.sha(self.old_public)
        with self.assertRaisesRegex(RuntimeError, "pins must differ"):
            deploy.trust_records(self.target)
        with self.assertRaisesRegex(RuntimeError, "duplicate protected JSON field"):
            json.loads('{"schema":1,"schema":1}', object_pairs_hook=deploy.unique_fields)
        self.target["retired_trust"]["unexpected"] = True
        with self.assertRaisesRegex(RuntimeError, "invalid retired trust configuration"):
            deploy.trust_records(self.target)


class GoogleOAuthBoundaryTest(unittest.TestCase):
    def config(self):
        return {
            "services": {
                "identity-service": {
                    "networks": {"app": {}, "google-oauth": {"interface_name": "eth4", "ipv4_address": "10.42.0.2"}},
                    "extra_hosts": ["oauth2.googleapis.com=10.42.0.1"],
                    "environment": {"roomscanner.identity.sso.enabled": "false"},
                },
                "commerce-service": {"networks": {"app": {}},
                                     "extra_hosts": ["api.stripe.com=127.0.0.1"]},
            },
            "networks": {
                "app": {"name": deploy.PROJECT + "_app", "internal": True},
                "google-oauth": {"name": deploy.PROJECT + "_google-oauth", "internal": True,
                                 "ipam": {"config": [{"subnet": "10.42.0.0/29", "gateway": "10.42.0.1"}]}},
            },
        }

    def test_default_stack_has_no_google_path_or_sso(self):
        config = self.config()
        google = config["services"]["identity-service"]
        del google["networks"]["google-oauth"], google["extra_hosts"], config["networks"]["google-oauth"]
        deploy.guard_google_oauth(config, False)
        google["environment"]["roomscanner.identity.sso.enabled"] = "true"
        with self.assertRaisesRegex(RuntimeError, "requires the approved Testing overlay"):
            deploy.guard_google_oauth(config, False)
        with self.assertRaisesRegex(RuntimeError, "unexpected Google OAuth path"):
            deploy.guard_google_oauth(self.config(), False)

    def test_installed_overlay_keeps_identity_only_private_mapping(self):
        config = self.config()
        deploy.guard_google_oauth(config, True)
        config["services"]["identity-service"]["environment"]["roomscanner.identity.sso.enabled"] = "true"
        deploy.guard_google_oauth(config, True)

    def test_rejects_incomplete_or_nonisolated_rendered_overlay(self):
        for change in (
            lambda c: c["networks"].pop("google-oauth"),
            lambda c: c["services"]["commerce-service"]["networks"].update({"google-oauth": {}}),
            lambda c: c["networks"]["google-oauth"].update({"internal": False}),
            lambda c: c["networks"]["google-oauth"].update({"external": True}),
            lambda c: c["networks"]["google-oauth"].update({"enable_ipv6": True}),
            lambda c: c["networks"]["google-oauth"].update({"attachable": True}),
            lambda c: c["networks"]["google-oauth"]["ipam"]["config"][0].update({"subnet": "8.8.8.0/29"}),
            lambda c: c["networks"]["google-oauth"]["ipam"]["config"][0].update({"subnet": "10.42.0.0/28"}),
            lambda c: c["networks"]["google-oauth"]["ipam"]["config"][0].update({"gateway": "10.42.0.2"}),
            lambda c: c["networks"]["app"].update({"ipam": {"config": [{"subnet": "10.42.0.0/24"}]}}),
            lambda c: c["services"]["identity-service"]["networks"]["google-oauth"].update({"ipv4_address": "10.42.0.7"}),
            lambda c: c["services"]["identity-service"]["networks"]["google-oauth"].update({"interface_name": "eth0"}),
            lambda c: c["services"]["identity-service"]["networks"]["google-oauth"].pop("interface_name"),
            lambda c: c["services"]["identity-service"].update({"extra_hosts": []}),
            lambda c: c["services"]["identity-service"]["extra_hosts"].append("oauth2.googleapis.com=10.42.0.1"),
            lambda c: c["services"]["identity-service"].update({"extra_hosts": ["oauth2.googleapis.com=10.42.0.3"]}),
            lambda c: c["services"]["commerce-service"]["extra_hosts"].append("oauth2.googleapis.com=10.42.0.1"),
        ):
            config = self.config()
            change(config)
            with self.subTest(config=config), self.assertRaisesRegex(RuntimeError, "Google OAuth"):
                deploy.guard_google_oauth(config, True)

    def live_config(self):
        name = deploy.PROJECT + "_google-oauth"
        workload_id, network_id = "e" * 64, "f" * 64
        identity = {
            "Id": workload_id, "Name": "/identity-fixture",
            "Config": {"Env": ["roomscanner.identity.sso.enabled=false"]},
            "HostConfig": {"ExtraHosts": ["oauth2.googleapis.com:10.42.0.1"], "PortBindings": {}},
            "NetworkSettings": {"Networks": {deploy.PROJECT + "_app": {},
                name: {"NetworkID": network_id, "IPAddress": "10.42.0.2", "IPPrefixLen": 29}}, "Ports": {}},
        }
        network = {"Id": network_id, "Name": name, "Driver": "bridge", "Scope": "local", "Internal": True,
                   "IPAM": {"Config": [{"Subnet": "10.42.0.0/29", "Gateway": "10.42.0.1"}]},
                   "Containers": {workload_id: {"Name": "identity-fixture", "IPv4Address": "10.42.0.2/29",
                                                "IPv6Address": ""}}}
        return identity, network

    def test_live_google_layout_requires_exact_identity_peer_and_binding(self):
        stack = deploy.Stack(Path("/fixture"), Path("/fixture"))
        stack.google_oauth = True
        identity, network = self.live_config()
        with patch.object(deploy, "run", return_value=json.dumps([network])) as run:
            stack.verify_google_oauth(self.config(), identity)
            run.assert_called_once_with(*deploy.DOCKER, "network", "inspect", deploy.PROJECT + "_google-oauth")

        for options in ({}, None, {"com.docker.network.enable_ipv4": "true"},
                        {"com.docker.network.enable_ipv4": "true",
                         "com.docker.network.enable_ipv6": "false"}):
            network["Options"] = options
            with self.subTest(options=options), patch.object(deploy, "run", return_value=json.dumps([network])):
                stack.verify_google_oauth(self.config(), identity)

        name = deploy.PROJECT + "_google-oauth"
        changes = (
            lambda c, d, n: d["NetworkSettings"]["Networks"].pop(name),
            lambda c, d, n: d["NetworkSettings"]["Networks"].update({"other": {}}),
            lambda c, d, n: d["NetworkSettings"]["Networks"][name].update({"IPAddress": "10.42.0.3"}),
            lambda c, d, n: d["NetworkSettings"]["Networks"][name].update({"NetworkID": "other"}),
            lambda c, d, n: d["HostConfig"].update({"ExtraHosts": []}),
            lambda c, d, n: d["HostConfig"]["ExtraHosts"].append("oauth2.googleapis.com:10.42.0.1"),
            lambda c, d, n: d["Config"].update({"Env": ["roomscanner.identity.sso.enabled=true"]}),
            lambda c, d, n: n["Containers"].update({"other": {"Name": "other"}}),
            lambda c, d, n: n.update({"Internal": False}),
            lambda c, d, n: n.update({"EnableIPv6": True}),
            lambda c, d, n: n.update({"Options": {"com.docker.network.enable_ipv6": "true"}}),
            lambda c, d, n: n.update({"Options": {"com.docker.network.enable_ipv4": "false"}}),
            lambda c, d, n: n.update({"Options": {"com.docker.network.enable_ipv4": "true",
                                                 "com.docker.network.bridge.name": "other"}}),
            lambda c, d, n: n.update({"Options": []}),
            lambda c, d, n: n["IPAM"]["Config"][0].update({"Gateway": "10.42.0.3"}),
        )
        for change in changes:
            config = self.config()
            identity, network = self.live_config()
            change(config, identity, network)
            with self.subTest(identity=identity, network=network), \
                    patch.object(deploy, "run", return_value=json.dumps([network])), \
                    self.assertRaisesRegex(RuntimeError, "Google OAuth"):
                stack.verify_google_oauth(config, identity)

    def test_disabled_runtime_rejects_residual_google_route_or_sso(self):
        stack = deploy.Stack(Path("/fixture"), Path("/fixture"))
        stack.google_oauth = False
        actual = {"Config": {"Env": ["roomscanner.identity.sso.enabled=false"]},
                  "NetworkSettings": {"Networks": {deploy.PROJECT + "_app": {}}}, "HostConfig": {}}
        with patch.object(deploy, "run") as run:
            stack.verify_google_oauth({}, actual)
            actual["HostConfig"]["ExtraHosts"] = ["oauth2.googleapis.com:10.42.0.1"]
            with self.assertRaisesRegex(RuntimeError, "unexpected live Google OAuth"):
                stack.verify_google_oauth({}, actual)
            del actual["HostConfig"]["ExtraHosts"]
            actual["NetworkSettings"]["Networks"][deploy.PROJECT + "_google-oauth"] = {}
            with self.assertRaisesRegex(RuntimeError, "unexpected live Google OAuth"):
                stack.verify_google_oauth({}, actual)
            del actual["NetworkSettings"]["Networks"][deploy.PROJECT + "_google-oauth"]
            actual["Config"]["Env"] = ["roomscanner.identity.sso.enabled=true"]
            with self.assertRaisesRegex(RuntimeError, "unexpected live Google OAuth"):
                stack.verify_google_oauth({}, actual)
            run.assert_not_called()

    def config_transition(self, directory):
        images = dict.fromkeys(deploy.PORTS, OLD)
        (directory / "active.json").write_text(json.dumps({"revision": A, "images": images}))
        overlay = {unit: {"image": f"roomscanner/{unit}:testing-{OLD[7:]}", "pull_policy": "never"}
                   for unit in images}
        (directory / "images.json").write_text(json.dumps({"services": overlay}))
        stack = Mock(google_oauth=True)
        stack.inspect.return_value = {"Image": OLD, "State": {"Running": True, "OOMKilled": False}}
        return stack, images

    def test_config_only_apply_recreates_identity_and_does_not_change_image_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            stack, images = self.config_transition(root)
            before = (root / "active.json").read_bytes()
            with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=OLD), \
                    patch.object(deploy, "verify_testing_fixture") as fixture:
                deploy.google_oauth_config(stack, root, "apply")
            stack.compose.assert_called_once_with(
                "up", "-d", "--no-deps", "--no-build", "--pull", "never", "--force-recreate",
                "identity-service", overlay=True, timeout=180)
            stack.verify.assert_called_once_with(images, stack.config.return_value)
            fixture.assert_called_once_with(False)
            self.assertFalse((root / "google-oauth-config.pending").exists())
            self.assertEqual((root / "active.json").read_bytes(), before)

    def test_config_failure_leaves_hold_until_explicit_reconcile_or_revert(self):
        for recovery in ("reconcile", "revert"):
            with self.subTest(recovery=recovery), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                stack, images = self.config_transition(root)
                marker = root / "google-oauth-config.pending"
                stack.verify.side_effect = RuntimeError("synthetic readiness failure")
                with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=OLD), \
                        patch.object(deploy, "verify_testing_fixture") as fixture:
                    with self.assertRaisesRegex(RuntimeError, "synthetic readiness"):
                        deploy.google_oauth_config(stack, root, "apply")
                    self.assertEqual(json.loads(marker.read_text()), {"action": "apply", "revision": A})
                    fixture.assert_not_called()
                    with self.assertRaisesRegex(RuntimeError, "configuration recovery"):
                        deploy.google_oauth_config(stack, root, "apply")
                    if recovery == "revert":
                        stack.google_oauth = False
                    stack.verify.side_effect = None
                    deploy.google_oauth_config(stack, root, recovery)
                    self.assertFalse(marker.exists())
                    self.assertEqual(stack.compose.call_count, 2)
                    fixture.assert_called_once_with(False)

    def test_inspection_absence_is_narrow_to_zero_identity_containers(self):
        stack = deploy.Stack(Path("/fixture"), Path("/fixture"))
        stack.compose = Mock(return_value="")
        with patch.object(deploy, "run") as docker:
            self.assertIsNone(stack.inspect("identity-service", allow_absent=True))
            with self.assertRaisesRegex(RuntimeError, "expected one test container"):
                stack.inspect("identity-service")
            with self.assertRaisesRegex(RuntimeError, "expected one test container"):
                stack.inspect("api-gateway", allow_absent=True)
            for result in ("malformed-id", "a" * 64 + "\n" + "b" * 64):
                stack.compose.return_value = result
                with self.assertRaisesRegex(RuntimeError, "expected one test container"):
                    stack.inspect("identity-service", allow_absent=True)
            docker.assert_not_called()

    def test_pending_recovery_recreates_missing_identity_from_accepted_tag(self):
        for recovery in ("reconcile", "revert"):
            with self.subTest(recovery=recovery), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                stack, images = self.config_transition(root)
                before = (root / "active.json").read_bytes()
                marker = root / "google-oauth-config.pending"
                marker.write_text(json.dumps({"action": "apply", "revision": A}))
                stack.google_oauth = recovery != "revert"
                stack.inspect.side_effect = lambda unit, **kwargs: None if unit == "identity-service" else {"Image": OLD}
                with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=OLD) as docker, \
                        patch.object(deploy, "verify_testing_fixture") as fixture:
                    deploy.google_oauth_config(stack, root, recovery)
                stack.inspect.assert_any_call("identity-service", allow_absent=True)
                docker.assert_any_call(*deploy.DOCKER, "image", "inspect", "--format", "{{.Id}}",
                                       f"roomscanner/identity-service:testing-{OLD[7:]}")
                self.assertEqual(docker.call_count, len(deploy.PORTS))
                stack.compose.assert_called_once_with("up", "-d", "--no-deps", "--no-build", "--pull", "never",
                                                      "--force-recreate", "identity-service", overlay=True, timeout=180)
                stack.verify.assert_called_once_with(images, stack.config.return_value)
                fixture.assert_called_once_with(False)
                self.assertFalse(marker.exists())
                self.assertEqual((root / "active.json").read_bytes(), before)

    def test_recovery_refuses_unheld_absence_other_missing_units_and_wrong_tag(self):
        for pending, missing, tag, expected in (
                (False, "identity-service", OLD, "runtime image drift: identity-service"),
                (True, "api-gateway", OLD, "runtime image drift: api-gateway"),
                (True, "identity-service", NEW, "unexpected accepted image overlay")):
            with self.subTest(pending=pending, missing=missing, tag=tag), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                stack, _ = self.config_transition(root)
                marker = root / "google-oauth-config.pending"
                if pending:
                    marker.write_text(json.dumps({"action": "apply", "revision": A}))
                stack.inspect.side_effect = lambda unit, **kwargs: None if unit == missing else {"Image": OLD}
                with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=tag), \
                        patch.object(deploy, "verify_testing_fixture"):
                    with self.assertRaisesRegex(RuntimeError, expected):
                        deploy.google_oauth_config(stack, root, "reconcile" if pending else "apply")
                stack.compose.assert_not_called()
                self.assertEqual(marker.exists(), pending)

    def test_fixture_failure_after_recreation_retains_hold_and_old_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            stack, _ = self.config_transition(root)
            before = (root / "active.json").read_bytes()
            with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=OLD), \
                    patch.object(deploy, "verify_testing_fixture", side_effect=RuntimeError("fixture unavailable")):
                with self.assertRaisesRegex(RuntimeError, "fixture unavailable"):
                    deploy.google_oauth_config(stack, root, "apply")
            self.assertTrue((root / "google-oauth-config.pending").exists())
            self.assertEqual((root / "active.json").read_bytes(), before)
            stack.verify.assert_called_once()

    def test_config_transition_refuses_wrong_images_and_unarmed_reconcile(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            stack, _ = self.config_transition(root)
            marker = root / "google-oauth-config.pending"
            with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=NEW):
                with self.assertRaisesRegex(RuntimeError, "configuration recovery"):
                    deploy.google_oauth_config(stack, root, "reconcile")
                with self.assertRaisesRegex(RuntimeError, "unexpected accepted image"):
                    deploy.google_oauth_config(stack, root, "apply")
            stack.compose.assert_not_called()
            self.assertFalse(marker.exists())

    def test_current_read_checks_live_google_scope_before_returning_revision(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            stack, _ = self.config_transition(root)
            stack.verify_google_oauth.side_effect = RuntimeError("unexpected live Google OAuth path")
            with self.assertRaisesRegex(RuntimeError, "unexpected live Google OAuth"):
                deploy.current_revision(stack, root / "active.json", root / "pending.json", self.config())
            stack.verify_google_oauth.assert_called_once()

    def test_optional_overlay_is_not_loaded_by_default(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            self.assertNotIn(str(root / deploy.GOOGLE_COMPOSE), deploy.Stack(root, root).cmd)
            (root / deploy.GOOGLE_COMPOSE).touch()
            self.assertIn(str(root / deploy.GOOGLE_COMPOSE), deploy.Stack(root, root).cmd)
            (root / deploy.ENGAGEMENT_COMPOSE).touch()
            cmd = deploy.Stack(root, root).cmd
            self.assertIn(str(root / deploy.ENGAGEMENT_COMPOSE), cmd)
            self.assertIn(str(root / deploy.GOOGLE_COMPOSE), cmd)


class EngagementBoundaryTest(unittest.TestCase):
    def test_private_mounts_and_network_are_scoped(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            for name in ("event.p12", "notification.p12", "ca.crt"):
                (root / name).touch()
            config = {
                "services": {
                    "event-service": {"networks": {"engagement-private": {}}, "volumes": [
                        {"type": "bind", "source": str(root / "event.p12"),
                         "target": "/run/roomscanner/engagement/workload.p12", "read_only": True}]},
                    "notification-service": {"networks": {"engagement-private": {}}, "volumes": [
                        {"type": "bind", "source": str(root / "notification.p12"),
                         "target": "/run/roomscanner/engagement/workload.p12", "read_only": True}]},
                },
                "networks": {"engagement-private": {"internal": True,
                             "name": deploy.PROJECT + "_engagement-private"}},
            }
            with patch.object(deploy, "ENGAGEMENT_ROOT", root):
                deploy.guard_compose(config, root)
                config["services"]["web"] = {"networks": {"engagement-private": {}}}
                with self.assertRaisesRegex(RuntimeError, "network peers"):
                    deploy.guard_compose(config, root)
                del config["services"]["web"]
                config["networks"]["engagement-private"]["internal"] = False
                with self.assertRaisesRegex(RuntimeError, "must be internal"):
                    deploy.guard_compose(config, root)
                config["networks"]["engagement-private"]["internal"] = True
                config["services"]["event-service"]["volumes"][0]["read_only"] = False
                with self.assertRaisesRegex(RuntimeError, "unexpected host mount"):
                    deploy.guard_compose(config, root)

    def test_optional_overlay_is_loaded_only_when_installed(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            self.assertNotIn(str(root / deploy.ENGAGEMENT_COMPOSE), deploy.Stack(root, root).cmd)
            (root / deploy.ENGAGEMENT_COMPOSE).touch()
            self.assertIn(str(root / deploy.ENGAGEMENT_COMPOSE), deploy.Stack(root, root).cmd)


    def test_config_activation_recreates_only_the_approved_images(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            images = dict.fromkeys(deploy.PORTS, OLD)
            (root / "active.json").write_text(json.dumps({"revision": A, "images": images}))
            overlay = {unit: {"image": f"roomscanner/{unit}:testing-{OLD[7:]}", "pull_policy": "never"}
                       for unit in images}
            (root / "images.json").write_text(json.dumps({"services": overlay}))
            stack = Mock()
            stack.engagement = True
            stack.inspect.return_value = {"Image": OLD}
            with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=OLD):
                deploy.engagement_config(stack, root, "apply")
            self.assertFalse((root / "engagement-config.pending").exists())
            stack.compose.assert_called_once_with(
                "up", "-d", "--no-deps", "--no-build", "--pull", "never", "--force-recreate",
                *deploy.ENGAGEMENT_UNITS, overlay=True, timeout=180)
            stack.verify.assert_called_once_with(images, stack.config.return_value)

    def test_failed_activation_restores_base_and_blocks_other_deployments(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            images = dict.fromkeys(deploy.PORTS, OLD)
            (root / "active.json").write_text(json.dumps({"revision": A, "images": images}))
            overlay = {unit: {"image": f"roomscanner/{unit}:testing-{OLD[7:]}", "pull_policy": "never"}
                       for unit in images}
            (root / "images.json").write_text(json.dumps({"services": overlay}))
            stack, previous = Mock(), Mock()
            stack.engagement = True
            stack.inspect.return_value = {"Image": OLD}
            stack.verify.side_effect = RuntimeError("unavailable")
            with patch.object(deploy, "secure"), patch.object(deploy, "run", return_value=OLD), \
                 patch.object(deploy, "Stack", return_value=previous) as constructor:
                with self.assertRaisesRegex(RuntimeError, "unavailable"):
                    deploy.engagement_config(stack, root, "apply")
            constructor.assert_called_once_with(stack.directory, root, engagement=False)
            self.assertTrue((root / "engagement-config.pending").exists())
            previous.verify.assert_called_once()

    def test_live_network_rejects_extra_peers_and_writable_keys(self):
        root = Path("/etc/roomscanner-testing/engagement")
        config = {"services": {unit: {"networks": {"engagement-private": {}}}
                               for unit in ("event-service", "notification-service")}}
        network = deploy.PROJECT + "_engagement-private"
        services = {}
        for unit, key, alias in (("event-service", "event.p12", "event-suggestion-private"),
                                 ("notification-service", "notification.p12", "notification-suggestion-private")):
            services[unit] = {
                "Name": "/" + unit, "NetworkSettings": {"Networks": {network: {"Aliases": [alias]}},
                                                         "Ports": {}},
                "HostConfig": {"PortBindings": {}},
                "Mounts": [{"Source": str(root / key), "Destination": "/run/roomscanner/engagement/workload.p12", "RW": False},
                           {"Source": str(root / "ca.crt"), "Destination": "/run/roomscanner/engagement/ca.crt", "RW": False}],
                "Config": {"Env": ["JDK_JAVA_OPTIONS=-Dsun.net.httpserver.maxReqTime=10 -Dsun.net.httpserver.maxRspTime=15"]},
            }
        stack = deploy.Stack(Path("/tmp"), Path("/tmp"), engagement=False)
        stack.inspect = lambda unit: services[unit]
        info = {"Internal": True, "Containers": {unit: {"Name": unit} for unit in services}}
        with patch.object(deploy, "run", side_effect=lambda *args, **kwargs: json.dumps([info])):
            stack.verify_engagement(config)
            info["Containers"]["other"] = {"Name": "other"}
            with self.assertRaisesRegex(RuntimeError, "network peers"):
                stack.verify_engagement(config)
            del info["Containers"]["other"]
            services["event-service"]["Mounts"][0]["RW"] = True
            with self.assertRaisesRegex(RuntimeError, "mounts"):
                stack.verify_engagement(config)


if __name__ == "__main__":
    unittest.main()
