"""Synthetic tests of proposed guest maintenance dispatch; no live Docker or guest."""
from contextlib import ExitStack, redirect_stdout
from copy import deepcopy
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import sys
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import apply as deploy
import rehearsal_caller as caller
import rehearsal_guest as guest
import rehearsal_ledger as store
from test_rehearsal_caller import A, C, PAIR, SCOPE, FakeRuntime, Interrupted
import time


STACK_IMPL = deploy.Stack


class RecoveryModel:
    """Pure synthetic Compose state with the real overlay builder and update ordering."""
    def __init__(self, stack, directory, state_dir, *, current="baseline", running="baseline"):
        self.stack = stack
        real = STACK_IMPL(directory, state_dir, engagement=False)
        stack.overlay = state_dir / "images.json"
        stack.image_overlay.side_effect = real.image_overlay
        self.config = {"services": {unit: {} for unit in set(deploy.PORTS) | {"nginx"}}}
        self.overlays = {side: real.image_overlay(PAIR[side]["images"], True) for side in ("baseline", "candidate")}
        self.containers = {}
        self.updates = []
        self.interrupt = None
        self.write_overlay(stack.overlay, self.overlays[current])
        for unit in set(deploy.PORTS) | {deploy.PROVIDER, "nginx"}:
            self.set_container(unit, running)
        stack.inspect.side_effect = self.inspect
        stack.compose.side_effect = self.compose
        stack.rehearsal_hashes.side_effect = self.render
        stack.use_images.side_effect = lambda *args, **kwargs: STACK_IMPL.use_images(stack, *args, **kwargs)
        stack.verify_provider.side_effect = lambda images: self.verify_fixture(images)
        stack.verify_restored_mode.side_effect = lambda images, provider: self.verify_fixture(images)

    def digest(self, overlay, unit):
        model = overlay["services"].get(unit, {})
        return hashlib.sha256(json.dumps(model, sort_keys=True).encode()).hexdigest()

    def render(self, overlay):
        units = set(self.config["services"]) | {deploy.PROVIDER}
        return "\n".join(f"{unit} {self.digest(overlay, unit)}" for unit in sorted(units))

    def set_container(self, unit, side):
        data = {"Id": "b" * 64, "Config": {"Labels": {
            "com.docker.compose.config-hash": self.digest(self.overlays[side], unit)}},
            "State": {"Status": "running", "Running": True, "OOMKilled": False},
            "RestartCount": 0, "Mounts": []}
        mapped = deploy.DISCOVERY if unit == deploy.PROVIDER else unit
        if mapped in PAIR[side]["images"]:
            data["Image"] = PAIR[side]["images"][mapped]
            data["Config"]["Labels"].update({
                "org.opencontainers.image.source": deploy.REPOSITORY,
                "org.opencontainers.image.revision": PAIR[side]["source_revisions"][mapped]})
        self.containers[unit] = data

    def inspect(self, unit, *, allow_absent=False, allow_rehearsal_absent=False):
        if unit not in self.containers:
            if allow_absent or allow_rehearsal_absent:
                return None
            raise AssertionError(f"missing synthetic container: {unit}")
        return deepcopy(self.containers[unit])

    def write_overlay(self, path, value):
        path.write_text(json.dumps(value), encoding="utf-8")
        if self.interrupt == "overlay" and value == self.overlays["candidate"]:
            self.interrupt = None
            raise Interrupted()

    def compose(self, *args, overlay=False, timeout=60):
        present = json.loads(self.stack.overlay.read_text(encoding="utf-8"))
        if args == ("config", "--hash", "*") and overlay:
            return self.render(present)
        if args[:6] == ("up", "-d", "--no-deps", "--no-build", "--pull", "never") and overlay:
            unit = args[6]
            side = "candidate" if present == self.overlays["candidate"] else "baseline"
            self.updates.append((unit, side))
            self.set_container(unit, side)
            if self.interrupt == "fixture" and unit == deploy.PROVIDER and side == "candidate":
                self.interrupt = None
                raise Interrupted()
            return ""
        raise AssertionError(f"unexpected synthetic Compose action: {args}")

    def verify_fixture(self, images):
        if self.containers[deploy.PROVIDER]["Image"] != images[deploy.DISCOVERY]:
            raise store.Held("synthetic fixture mismatch")




class EntryTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.config = self.root / "config"
        self.state = self.root / "state"
        self.inbox = self.root / "inbox"
        for directory in (self.config, self.state, self.inbox):
            directory.mkdir(mode=0o700)
        (self.state / "lock").touch()
        self.request = self.config / "request.json"
        self.disposition = self.config / "disposition.json"
        self.target = {"state_directory": str(self.state), "inbox": str(self.inbox), "rehearsal": {
            "request_path": str(self.request), "disposition_path": str(self.disposition),
            "configuration_revision": "f" * 40, "configuration_sha256": "f" * 64}}
        self.stack = Mock()
        self.ctx = ExitStack()
        self.addCleanup(self.ctx.close)
        self.ctx.enter_context(patch.object(deploy, "TARGET", self.config / "target.json"))
        self.ctx.enter_context(patch.object(deploy, "KEY", self.config / "trust.pub"))
        self.ctx.enter_context(patch.object(deploy, "check_target", return_value=(self.config, self.target)))
        self.ctx.enter_context(patch.object(deploy, "root_chain"))
        self.ctx.enter_context(patch.object(deploy, "secure"))
        self.ctx.enter_context(patch.object(deploy, "Stack", return_value=self.stack))
        self.current = self.ctx.enter_context(patch.object(deploy, "current_revision", return_value="a" * 40))
        self.load = self.ctx.enter_context(patch.object(deploy, "load_bundle"))
        self.transact = self.ctx.enter_context(patch.object(deploy, "transact"))
        self.retain = self.ctx.enter_context(patch.object(deploy, "retain"))
        self.engagement = self.ctx.enter_context(patch.object(deploy, "engagement_config"))
        self.google = self.ctx.enter_context(patch.object(deploy, "google_oauth_config"))
        self.read_record = self.ctx.enter_context(patch.object(caller, "read_inherited_record", side_effect=store.Held("no operator descriptor")))
        self.ctx.enter_context(patch.object(deploy.os, "geteuid", return_value=0, create=True))
        real_lstat = Path.lstat

        def fixture_lstat(path):
            value = real_lstat(path)
            if path in (self.state, self.inbox):
                return SimpleNamespace(st_uid=0, st_mode=stat.S_IFDIR | 0o700)
            if path == self.state / guest.LEDGER_NAME:
                return SimpleNamespace(st_uid=0, st_mode=stat.S_IFREG | 0o600, st_nlink=1)
            return value

        self.ctx.enter_context(patch.object(Path, "lstat", fixture_lstat))
        for name, value in (("LOCK_EX", 2), ("LOCK_SH", 1), ("LOCK_NB", 4)):
            self.ctx.enter_context(patch.object(deploy.fcntl, name, value, create=True))
        self.ctx.enter_context(patch.object(deploy.fcntl, "flock", create=True))
        self.ctx.enter_context(patch.object(deploy.os, "O_DIRECTORY", 0, create=True))
        self.ctx.enter_context(patch.object(deploy.os, "O_NOFOLLOW", 0, create=True))
        # Existing local apply acquires the inbox FD only in proposed maintenance;
        # no actual lock or descriptor against a deployment is ever opened.
        self.real_open = os.open
        self.real_close = os.close

    def command(self, args, *, operator=False):
        output = io.StringIO()
        with patch.object(sys, "argv", ["apply.py", *args]), redirect_stdout(output):
            if operator:
                def mapped_open(path, *args, **kwargs):
                    if Path(path) == self.inbox:
                        return 999
                    return self.real_open(path, *args, **kwargs)
                def mapped_close(fd):
                    if fd != 999:
                        return self.real_close(fd)
                with patch.object(deploy.os, "open", side_effect=mapped_open), \
                     patch.object(deploy.os, "close", side_effect=mapped_close):
                    deploy.main()
            else:
                deploy.main()
        return output.getvalue()

    def assert_no_ordinary_mutation(self):
        for mock in (self.current, self.load, self.transact, self.retain, self.engagement, self.google):
            mock.assert_not_called()

    def ordinary_modes(self):
        return (["--current"], ["--source-sha", "b" * 40, "--bundle", str(self.inbox / ("b" * 40))],
                ["--retain", "apply"], ["--engagement-config", "apply"],
                ["--google-oauth-config", "apply"], ["--google-oauth-config", "revert"],
                ["--google-oauth-config", "reconcile"])

    def test_ordinary_unenrolled_current_unchanged(self):
        del self.target["rehearsal"]
        self.assertEqual(self.command(["--current"]).strip(), "a" * 40)
        self.current.assert_called_once()
        self.read_record.assert_not_called()

    def test_unenrolled_google_maintenance_dispatch_preserves_existing_mode(self):
        del self.target["rehearsal"]
        for action in ("apply", "revert", "reconcile"):
            self.assertIn("Google OAuth workload configuration verified",
                          self.command(["--google-oauth-config", action]))
            self.google.assert_called_with(self.stack, self.state, action)
        self.read_record.assert_not_called()

    def test_google_pending_marker_blocks_rehearsal_and_current(self):
        ledger = store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        marker = self.state / "google-oauth-config.pending"
        marker.write_text("synthetic pending configuration", encoding="utf-8")
        with patch.object(guest, "run_operator") as dispatch:
            for action in ("begin", "recover", "dispose"):
                with self.assertRaisesRegex(RuntimeError, "Google OAuth configuration recovery"):
                    self.command(["--rehearsal", action], operator=True)
            with self.assertRaisesRegex(RuntimeError, "Google OAuth configuration recovery"):
                self.command(["--current"])
            dispatch.assert_not_called()
        # The prior Google maintenance selectors may reconcile their marker
        # only when ordinary operations are not held by a rehearsal.
        self.command(["--google-oauth-config", "revert"])
        self.google.assert_called_once()
        self.google.reset_mock()
        ledger.consume(A, PAIR, int(time.time()) + 300)
        for action in ("revert", "reconcile"):
            with self.assertRaises(store.Held):
                self.command(["--google-oauth-config", action])
        self.google.assert_not_called()

    def test_unreadable_google_pending_marker_fails_closed(self):
        store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        marker = self.state / "google-oauth-config.pending"
        original = Path.lstat
        def unreadable(path):
            if path == marker:
                raise PermissionError("synthetic unreadable marker")
            return original(path)
        with patch.object(Path, "lstat", unreadable), patch.object(guest, "run_operator") as dispatch:
            with self.assertRaises(RuntimeError):
                self.command(["--rehearsal", "begin"], operator=True)
            with self.assertRaises(RuntimeError):
                self.command(["--current"])
            dispatch.assert_not_called()
        self.assert_no_ordinary_mutation()

    def test_armed_record_blocks_all_ordinary_modes_without_reading_it(self):
        store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        self.request.write_text("malformed not ordinary input", encoding="utf-8")
        for argv in self.ordinary_modes():
            with self.subTest(argv=argv), self.assertRaises(store.Held):
                self.command(argv)
        self.assert_no_ordinary_mutation()
        self.read_record.assert_not_called()

    def test_unreadable_record_or_ledger_is_not_an_absent_entry(self):
        store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        original = Path.lstat
        for target in (self.request, self.disposition, self.state / guest.LEDGER_NAME):
            def denied(path):
                if path == target:
                    raise PermissionError("unreadable protected entry")
                return original(path)
            with patch.object(Path, "lstat", denied):
                for argv in self.ordinary_modes():
                    with self.assertRaises(RuntimeError):
                        self.command(argv)
        del self.target["rehearsal"]
        def unreadable_marker(path):
            if path == self.state / guest.LEDGER_NAME:
                raise PermissionError("unreadable enrollment marker")
            return original(path)
        with patch.object(Path, "lstat", unreadable_marker):
            with self.assertRaises(RuntimeError):
                self.command(["--current"])
        self.assert_no_ordinary_mutation()
        self.read_record.assert_not_called()

    def test_enrolled_ledger_wrong_mode_or_hardlink_refuses_ordinary(self):
        store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        original = Path.lstat
        for mode, links, uid in ((0o640, 1, 0), (0o600, 2, 0), (0o600, 1, 123)):
            def invalid(path):
                if path == self.state / guest.LEDGER_NAME:
                    return SimpleNamespace(st_uid=uid, st_mode=stat.S_IFREG | mode, st_nlink=links)
                return original(path)
            with patch.object(Path, "lstat", invalid):
                with self.assertRaises(RuntimeError):
                    self.command(["--current"])
        self.assert_no_ordinary_mutation()

    def test_ledger_missing_or_unreconciled_blocks_all_ordinary_modes(self):
        for argv in self.ordinary_modes():
            with self.assertRaises(store.Held):
                self.command(argv)
        self.assertFalse((self.state / guest.LEDGER_NAME).exists())
        ledger = store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        ledger.consume(A, PAIR, int(time.time()) + 60)
        for argv in self.ordinary_modes():
            with self.assertRaises(store.Held):
                self.command(argv)
        del self.target["rehearsal"]
        with self.assertRaises(store.Held):
            self.command(["--current"])
        self.assert_no_ordinary_mutation()
        self.read_record.assert_not_called()

    def test_local_selector_rejects_bundle_and_requires_protected_descriptor(self):
        store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        with self.assertRaises(SystemExit):
            self.command(["--rehearsal", "begin", "--source-sha", "b" * 40])
        with patch.object(guest, "GuestRuntime") as runtime:
            with self.assertRaises(store.Held):
                self.command(["--rehearsal", "begin"], operator=True)
        runtime.assert_not_called()
        self.assert_no_ordinary_mutation()
        self.read_record.assert_called_once_with(self.request)

    def test_actual_local_dispatch_synthetic_begin_and_dispose_not_an_ordinary_receipt(self):
        ledger = store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        runtime = FakeRuntime(ledger)
        request = {"decision": A, "pair": deepcopy(PAIR), "replacement_units": SCOPE.copy(),
                   "expires_at": int(time.time()) + 300, "rollback_compatible": True}
        disposition = {"decision": A, "pair": deepcopy(PAIR), "terminal": "restored", "disposition": C,
                       "restored_baseline": deepcopy(PAIR["baseline"])}
        self.request.write_text("synthetic fixture", encoding="utf-8")
        self.disposition.write_text("synthetic fixture", encoding="utf-8")
        self.read_record.side_effect = lambda path: deepcopy(request if path == self.request else disposition)
        with patch.object(guest, "GuestRuntime", return_value=runtime):
            output = self.command(["--rehearsal", "begin"], operator=True)
            self.assertIn("not an active deployment", output)
            self.assertNotIn("archives_received", output)
            self.assertEqual(ledger.pending()["stage"], "restored")
            with self.assertRaises(store.Held):
                self.command(["--current"])
            self.assertEqual(runtime.changes, ["replace", "restore"])
            output = self.command(["--rehearsal", "dispose"], operator=True)
            self.assertIn("not an active deployment", output)
            ledger.require_settled()
        # The existing operator removes the two protected records only after
        # disposition. This removes the fixture files, not any actual record.
        with self.assertRaises(store.Held):
            self.command(["--current"])
        self.request.unlink()
        self.disposition.unlink()
        self.assertEqual(self.command(["--current"]).strip(), "a" * 40)
        self.assertEqual(runtime.changes, ["replace", "restore"])
        self.load.assert_not_called()
        self.transact.assert_not_called()


    def exercise_interrupted_overlay(self, interruption, *, drift=None, stopped=None):
        ledger = store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        request = {"decision": A, "pair": deepcopy(PAIR), "replacement_units": SCOPE.copy(),
                   "expires_at": int(time.time()) + 300, "rollback_compatible": True}
        disposition = {"decision": A, "pair": deepcopy(PAIR), "terminal": "unsuccessful", "disposition": C,
                       "restored_baseline": deepcopy(PAIR["baseline"])}
        self.request.write_text("synthetic fixture", encoding="utf-8")
        self.disposition.write_text("synthetic fixture", encoding="utf-8")
        self.read_record.side_effect = lambda path: deepcopy(request if path == self.request else disposition)
        active = self.state / "active.json"
        active.write_text(json.dumps({"revision": PAIR["baseline"]["revision"],
                                     "images": PAIR["baseline"]["images"],
                                     "source_revisions": PAIR["baseline"]["source_revisions"],
                                     "provider": True}), encoding="utf-8")
        original = active.read_bytes()
        model = RecoveryModel(self.stack, self.config, self.state)
        model.interrupt = interruption
        baseline_bundle = {"revision": "a" * 40, "digest": "a" * 64, "images": {}}
        candidate_bundle = {"revision": "b" * 40, "base": "a" * 40, "digest": "b" * 64, "images": {
            unit: (self.root / (unit + ".tar.gz"), "tag-" + unit, PAIR["candidate"]["images"][unit], "b" * 40)
            for unit in SCOPE}, "specs": {unit: {"sha256": "d" * 64} for unit in SCOPE}}
        with (patch.object(guest.GuestRuntime, "_configuration", return_value=model.config),
              patch.object(guest.GuestRuntime, "_retained",
                           side_effect=lambda rev: baseline_bundle if rev == "a" * 40 else candidate_bundle),
              patch.object(guest.GuestRuntime, "_unchanged_manifest"),
              patch.object(guest.GuestRuntime, "_image"), patch.object(deploy, "sha", return_value="d" * 64),
              patch.object(deploy, "run"), patch.object(deploy, "atomic_json", side_effect=model.write_overlay),
              patch.object(deploy, "verify_recovery")):
            with self.assertRaises(Interrupted):
                self.command(["--rehearsal", "begin"], operator=True)
            self.assertEqual(ledger.pending()["stage"], "consumed")
            self.assertEqual(active.read_bytes(), original)
            for unit in deploy.PORTS:
                self.assertEqual(model.containers[unit]["Image"], PAIR["baseline"]["images"][unit])
            self.assertEqual(json.loads(self.stack.overlay.read_text(encoding="utf-8")), model.overlays["candidate"])
            expected_fixture = "candidate" if interruption == "fixture" else "baseline"
            self.assertEqual(model.containers[deploy.PROVIDER]["Image"], PAIR[expected_fixture]["images"][deploy.DISCOVERY])
            with self.assertRaises(store.Held):
                self.command(["--current"])
            if drift == "overlay":
                wrong = deepcopy(model.overlays["candidate"])
                wrong["services"]["api-gateway"]["environment"]["SYNTHETIC"] = "stale"
                model.write_overlay(self.stack.overlay, wrong)
            elif drift == "baseline-hash":
                model.containers["identity-service"]["Config"]["Labels"]["com.docker.compose.config-hash"] = "e" * 64
            elif drift == "fixture-hash":
                model.containers[deploy.PROVIDER]["Config"]["Labels"]["com.docker.compose.config-hash"] = "e" * 64
            if stopped:
                unit = deploy.PROVIDER if stopped == "fixture" else "identity-service"
                if stopped == "restore":
                    model.write_overlay(self.stack.overlay, model.overlays["baseline"])
                    model.containers[unit]["State"]["Status"] = "created"
                else:
                    model.containers[unit]["State"]["Status"] = "exited"
                model.containers[unit]["State"]["Running"] = False
                if stopped == "out-of-scope":
                    model.containers["nginx"]["State"].update(Status="exited", Running=False)
                    model.containers[unit]["State"].update(Status="running", Running=True)
            if drift is not None or stopped == "out-of-scope":
                before = deepcopy(model.updates)
                with self.assertRaises(store.Held):
                    self.command(["--rehearsal", "recover"], operator=True)
                self.assertEqual(model.updates, before)
                self.stack.use_images.assert_called_once()  # Only the interrupted candidate.
                self.assertEqual(ledger.pending()["stage"], "failed")
                with self.assertRaises(store.Held):
                    self.command(["--rehearsal", "dispose"], operator=True)
                with self.assertRaises(store.Held):
                    self.command(["--current"])
                return
            # A new invocation must reconstruct authority from the original
            # protected request and a matching durable consumed decision, not
            # the lost process's in-memory candidate or a guessed overlay.
            output = self.command(["--rehearsal", "recover"], operator=True)
            self.assertIn("not an active deployment", output)
            self.assertEqual(ledger.pending()["stage"], "unsuccessful")
            self.assertEqual(active.read_bytes(), original)
            self.assertEqual(json.loads(self.stack.overlay.read_text(encoding="utf-8")), model.overlays["baseline"])
            self.assertEqual(model.containers[deploy.PROVIDER]["Image"], PAIR["baseline"]["images"][deploy.DISCOVERY])
            expected_clients = ["identity-service"] if stopped in ("client", "restore") else []
            self.stack.use_images.assert_called_with(PAIR["baseline"]["images"], expected_clients, True,
                                                    refresh_provider=interruption == "fixture" or stopped == "fixture")
            expected_updates = set(expected_clients)
            if interruption == "fixture" or stopped == "fixture":
                expected_updates.add(deploy.PROVIDER)
            self.assertTrue(all(unit in expected_updates for unit, _ in model.updates))
            for unit in deploy.PORTS:
                self.assertEqual(model.containers[unit]["Image"], PAIR["baseline"]["images"][unit])
            with self.assertRaises(store.Held):
                self.command(["--current"])
            self.assertIn("not an active deployment", self.command(["--rehearsal", "dispose"], operator=True))
            ledger.require_settled()
            # Removal of the source test records is operator-owned and cannot
            # happen through the actual ordinary entry point.
            with self.assertRaises(store.Held):
                self.command(["--current"])
            self.request.unlink()
            self.disposition.unlink()
            self.assertEqual(self.command(["--current"]).strip(), "a" * 40)
            self.transact.assert_not_called()

    def test_entry_recovers_after_candidate_overlay_before_first_client(self):
        self.exercise_interrupted_overlay("overlay")

    def test_entry_recovers_after_candidate_fixture_before_first_client(self):
        self.exercise_interrupted_overlay("fixture")

    def test_entry_interrupted_recovery_refuses_unrelated_overlay(self):
        self.exercise_interrupted_overlay("overlay", drift="overlay")

    def test_entry_interrupted_recovery_refuses_stale_baseline_client_configuration(self):
        self.exercise_interrupted_overlay("overlay", drift="baseline-hash")

    def test_entry_interrupted_recovery_refuses_stale_candidate_fixture_configuration(self):
        self.exercise_interrupted_overlay("fixture", drift="fixture-hash")

    def test_entry_recovers_stopped_baseline_client_during_forward_replacement(self):
        self.exercise_interrupted_overlay("overlay", stopped="client")

    def test_entry_recovers_stopped_baseline_fixture(self):
        self.exercise_interrupted_overlay("overlay", stopped="fixture")

    def test_entry_recovers_created_baseline_client_during_restore(self):
        self.exercise_interrupted_overlay("overlay", stopped="restore")

    def test_entry_refuses_stopped_out_of_scope_service(self):
        self.exercise_interrupted_overlay("overlay", stopped="out-of-scope")


class RuntimeTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.state = self.root / "active.json"
        state = {"revision": PAIR["baseline"]["revision"], "images": PAIR["baseline"]["images"],
                 "source_revisions": PAIR["baseline"]["source_revisions"], "provider": True}
        self.state.write_text(json.dumps(state), encoding="utf-8")
        self.original = self.state.read_bytes()
        self.api = SimpleNamespace(secure=Mock(), accepted_image=deploy.accepted_image, PORTS=deploy.PORTS,
                                   path_present=deploy.path_present, DOCKER=deploy.DOCKER, run=Mock(),
                                   DISCOVERY=deploy.DISCOVERY, PROVIDER=deploy.PROVIDER,
                                   PROVIDER_LABEL=deploy.PROVIDER_LABEL, REPOSITORY=deploy.REPOSITORY,
                                   verify_recovery=Mock(), sha=Mock(return_value="d" * 64))
        self.stack = Mock()
        self.pair = deepcopy(PAIR)
        self.enrollment = SimpleNamespace(settings={"configuration_revision": "f" * 40},
                                          ledger=Mock())
        self.enrollment.ledger.pending.return_value = {
            "pair": deepcopy(PAIR), "replacement_units": SCOPE.copy(), "stage": "failed"}
        self.runtime = guest.GuestRuntime(self.api, self.stack, {}, self.state, self.root / "pending.json",
                                         self.enrollment, self.pair, Mock())
        self.runtime._configuration = Mock(return_value={})
        self.runtime._unchanged_manifest = Mock()
        self.runtime._image = Mock()
        self.runtime._verify_effective_configuration = Mock()
        self.uid = patch.object(guest.os, "geteuid", return_value=0, create=True)
        self.uid.start()
        self.addCleanup(self.uid.stop)
        self.baseline_bundle = {"revision": "a" * 40, "digest": "a" * 64, "images": {
            "identity-service": (None, None, PAIR["baseline"]["images"]["identity-service"], "a" * 40)}}
        self.candidate_bundle = {"revision": "b" * 40, "base": "a" * 40, "digest": "b" * 64, "images": {
            unit: (self.root / (unit + ".tar.gz"), "tag-" + unit,
                   ("sha256:" + "c" * 64, PAIR["candidate"]["images"][unit]), "b" * 40) for unit in SCOPE},
                                 "specs": {unit: {"sha256": "d" * 64} for unit in SCOPE}}
        self.runtime._retained = Mock(side_effect=lambda rev: self.baseline_bundle if rev == "a" * 40 else self.candidate_bundle)

    def test_exact_signed_candidate_derived_before_any_mutation(self):
        self.assertEqual(self.runtime.verified_pair(), PAIR)
        self.api.run.assert_not_called()
        self.stack.use_images.assert_not_called()
        self.assertEqual(self.state.read_bytes(), self.original)
        self.runtime.healthy_runtime = Mock(return_value=PAIR["baseline"])
        self.runtime.replace_candidate(PAIR, SCOPE)
        self.assertEqual(self.api.run.call_count, 7)
        for call, unit in zip(self.api.run.call_args_list, SCOPE):
            self.assertEqual(call.args[-1], str(self.root / (unit + ".tar.gz")))
        self.stack.use_images.assert_called_once_with(PAIR["candidate"]["images"], SCOPE, True)
        self.assertEqual(self.state.read_bytes(), self.original)

    def test_candidate_wrong_signed_identity_or_wrong_base_refuses_before_import(self):
        self.pair["candidate"]["images"]["identity-service"] = "sha256:" + "e" * 64
        self.runtime.pair = deepcopy(self.pair)
        with self.assertRaises(store.Held):
            self.runtime.verified_pair()
        self.runtime.pair = deepcopy(PAIR)
        self.candidate_bundle["base"] = "c" * 40
        with self.assertRaises(store.Held):
            self.runtime.verified_pair()
        self.api.run.assert_not_called()
        self.stack.use_images.assert_not_called()

    def test_incomplete_baseline_metadata_pending_and_active_drift_refuse(self):
        state = json.loads(self.original)
        del state["source_revisions"]["web"]
        self.state.write_text(json.dumps(state), encoding="utf-8")
        with self.assertRaises(store.Held):
            self.runtime.active_checkpoint()
        self.runtime._active_bytes = None
        self.state.write_bytes(self.original)
        self.assertEqual(self.runtime.active_checkpoint(), PAIR["baseline"])
        self.state.write_bytes(self.original + b" ")
        with self.assertRaises(store.Held):
            self.runtime.active_checkpoint()
        self.state.write_bytes(self.original)
        pending = self.root / "pending.json"
        pending.write_text("fixture", encoding="utf-8")
        with self.assertRaises(store.Held):
            self.runtime.active_checkpoint()
        pending.unlink()
        (self.root / "google-oauth-config.pending").write_text("fixture", encoding="utf-8")
        with self.assertRaises(store.Held):
            self.runtime.active_checkpoint()
        self.stack.use_images.assert_not_called()

    def test_candidate_actual_image_provenance_mismatch_refuses_before_replacement(self):
        self.runtime.verified_pair()
        self.runtime.healthy_runtime = Mock(return_value=PAIR["baseline"])
        self.runtime._image.side_effect = store.Held("different actual local ID")
        with self.assertRaises(store.Held):
            self.runtime.replace_candidate(PAIR, SCOPE)
        self.api.run.assert_called_once()
        self.stack.use_images.assert_not_called()
        self.assertEqual(self.state.read_bytes(), self.original)

    def test_runtime_checks_current_exact_identity_and_dependent_verifier(self):
        def inspected(unit):
            return {"Image": PAIR["candidate"]["images"][unit], "Config": {"Labels": {
                "org.opencontainers.image.revision": PAIR["candidate"]["source_revisions"][unit],
                "org.opencontainers.image.source": deploy.REPOSITORY}}}
        self.stack.inspect.side_effect = inspected
        self.assertEqual(self.runtime.healthy_runtime(), PAIR["candidate"])
        self.api.verify_recovery.assert_called_once_with(self.stack, PAIR["candidate"]["images"], {}, True)
        self.stack.inspect.side_effect = lambda unit: {**inspected(unit), "Image": "sha256:" + "e" * 64} if unit == "web" else inspected(unit)
        with self.assertRaises(store.Held):
            self.runtime.healthy_runtime()
        self.assertEqual(self.api.verify_recovery.call_count, 1)

    def restoration_model(self, *, current="baseline", running="baseline"):
        model = RecoveryModel(self.stack, self.root, self.root, current=current, running=running)
        self.runtime._configuration.return_value = model.config
        # Actual Stack.use_images is covered explicitly at the entry-point
        # crash boundary; compare its planned invocation only in these cases.
        self.stack.use_images.side_effect = None
        return model

    def test_baseline_restore_does_not_touch_unrelated_units_or_active_checkpoint(self):
        model = self.restoration_model(current="candidate", running="candidate")
        self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_called_once_with(PAIR["baseline"]["images"], SCOPE, True, refresh_provider=True)
        self.assertEqual(self.state.read_bytes(), self.original)
        self.stack.use_images.reset_mock()
        model.containers["commerce-service"]["Image"] = "sha256:" + "e" * 64
        with self.assertRaises(store.Held):
            self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()

    def test_pre_replacement_failure_with_all_baseline_images_must_not_recreate_stale_config(self):
        self.restoration_model()
        self.runtime.healthy_runtime = Mock(side_effect=store.Held("stale effective configuration"))
        with self.assertRaises(store.Held):
            self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()
        self.runtime.healthy_runtime.return_value = PAIR["baseline"]
        self.runtime.healthy_runtime.side_effect = None
        self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()

    def test_only_demonstrably_missing_authorized_unit_can_be_restored(self):
        model = self.restoration_model(current="candidate")
        del model.containers["discovery-service"]
        self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_called_once_with(PAIR["baseline"]["images"], ["discovery-service"], True,
                                                     refresh_provider=False)
        self.stack.use_images.reset_mock()
        real_stack = deploy.Stack(self.root, self.root, engagement=False)
        real_stack.compose = Mock(return_value="")
        self.assertIsNone(real_stack.inspect("discovery-service", allow_rehearsal_absent=True))
        with self.assertRaises(RuntimeError):
            real_stack.inspect("discovery-service")
        with self.assertRaises(RuntimeError):
            real_stack.inspect("discovery-service", allow_absent=True)
        with self.assertRaises(RuntimeError):
            real_stack.inspect("postgres", allow_rehearsal_absent=True)
        self.assertIsNone(real_stack.inspect("identity-service", allow_absent=True))
        real_stack.compose.return_value = "a" * 64 + "\n" + "b" * 64
        with self.assertRaises(RuntimeError):
            real_stack.inspect("discovery-service", allow_rehearsal_absent=True)

    def test_unrelated_overlay_or_runtime_configuration_prevents_even_partial_recovery(self):
        model = self.restoration_model(current="candidate")
        model.set_container("commerce-service", "candidate")
        stale = deepcopy(model.overlays["candidate"])
        stale["services"]["discovery-service"]["environment"]["SYNTHETIC"] = "unexpected"
        model.write_overlay(self.stack.overlay, stale)
        with self.assertRaisesRegex(store.Held, "unrelated rehearsal overlay"):
            self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()

        model.write_overlay(self.stack.overlay, model.overlays["candidate"])
        for unit in ("identity-service", "commerce-service", "nginx", deploy.PROVIDER):
            with self.subTest(unit=unit):
                labels = model.containers[unit]["Config"]["Labels"]
                original = labels["com.docker.compose.config-hash"]
                labels["com.docker.compose.config-hash"] = "c" * 64
                with self.assertRaisesRegex(store.Held, "running service configuration"):
                    self.runtime.restore_baseline(PAIR, SCOPE)
                labels["com.docker.compose.config-hash"] = original
                self.stack.use_images.assert_not_called()
        model.containers[deploy.PROVIDER]["Image"] = "sha256:" + "e" * 64
        with self.assertRaisesRegex(store.Held, "fixture image outside approved"):
            self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()
        model.set_container(deploy.PROVIDER, "baseline")
        self.enrollment.ledger.pending.return_value = None
        with self.assertRaisesRegex(store.Held, "unverified baseline restoration"):
            self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()

    def test_stopped_recovery_rejects_unrelated_or_ambiguous_containers(self):
        model = self.restoration_model(current="candidate")
        cases = (
            ("web", {"Status": "exited", "Running": False}, 0),
            ("identity-service", {"Status": "dead", "Running": False}, 0),
            ("identity-service", {"Status": "exited", "Running": False, "OOMKilled": True}, 0),
            ("identity-service", {"Status": "exited", "Running": False}, 1),
            (deploy.PROVIDER, {"Status": "paused", "Running": True, "Paused": True}, 0),
        )
        for unit, state, restarts in cases:
            with self.subTest(unit=unit, state=state, restarts=restarts):
                model.set_container(unit, "baseline")
                data = model.containers[unit]
                data["State"].update(state)
                data["RestartCount"] = restarts
                with self.assertRaises(store.Held):
                    self.runtime.restore_baseline(PAIR, SCOPE)
                self.stack.use_images.assert_not_called()
                model.set_container(unit, "baseline")
    def test_baseline_overlay_candidate_fixture_is_recoverable_without_recreating_clients(self):
        model = self.restoration_model(current="baseline")
        model.set_container(deploy.PROVIDER, "candidate")
        self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_called_once_with(PAIR["baseline"]["images"], [], True, refresh_provider=True)

    def test_missing_or_changed_durable_intent_after_recovery_preflight_prevents_restoration(self):
        self.restoration_model(current="candidate")
        record = self.enrollment.ledger.pending.return_value
        self.enrollment.ledger.pending.side_effect = [record, None]
        with self.assertRaisesRegex(store.Held, "durable intent changed"):
            self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()

    def test_alternate_overlay_render_is_read_only_with_fixed_compose_model(self):
        concrete = STACK_IMPL(self.root, self.root, engagement=False)
        active = concrete.image_overlay(PAIR["candidate"]["images"], True)
        previous = concrete.image_overlay(PAIR["baseline"]["images"], True)
        concrete.overlay.write_text(json.dumps(active), encoding="utf-8")
        original = concrete.overlay.read_bytes()
        paths = []
        def render(*args):
            self.assertEqual(args[:-5], concrete.cmd)
            self.assertEqual(args[-5], "-f")
            self.assertEqual(args[-3:], ("config", "--hash", "*"))
            temporary = Path(args[-4])
            self.assertEqual(temporary.parent.parent, self.root)
            self.assertNotEqual(temporary, concrete.overlay)
            self.assertEqual(json.loads(temporary.read_text(encoding="utf-8")), previous)
            self.assertEqual(concrete.overlay.read_bytes(), original)
            paths.append(temporary)
            return "synthetic hashes"
        with patch.object(deploy, "run", side_effect=render) as call:
            self.assertEqual(concrete.rehearsal_hashes(previous), "synthetic hashes")
        call.assert_called_once()
        self.assertEqual(concrete.overlay.read_bytes(), original)
        self.assertFalse(paths[0].exists())

    def test_stale_effective_overlay_or_running_configuration_rejected_even_if_images_healthy(self):
        # Actual adapter's configuration comparison, with no Compose/Docker calls.
        self.runtime._verify_effective_configuration = guest.GuestRuntime._verify_effective_configuration.__get__(self.runtime)
        self.stack.overlay = self.root / "images.json"
        overlay_builder = deploy.Stack(self.root, self.root, engagement=False)
        self.stack.image_overlay.side_effect = overlay_builder.image_overlay
        expected = overlay_builder.image_overlay(PAIR["baseline"]["images"], True)
        self.stack.overlay.write_text(json.dumps(expected), encoding="utf-8")
        source = str(self.root / "nginx.conf")
        self.runtime._controlled_files = {source: "f" * 64}
        config = {"services": {unit: {} for unit in deploy.PORTS}}
        config["services"]["nginx"] = {"volumes": [{"type": "bind", "source": source,
                                                    "target": "/etc/nginx/conf.d/default.conf", "read_only": True}]}
        units = set(config["services"]) | {deploy.PROVIDER}
        self.stack.compose.return_value = "\n".join(f"{unit} {'a' * 64}" for unit in sorted(units))
        containers = {unit: {"Id": "b" * 64, "Config": {"Labels": {"com.docker.compose.config-hash": "a" * 64}},
                             "State": {"Status": "running", "Running": True, "OOMKilled": False},
                             "RestartCount": 0, "Mounts": []} for unit in units}
        for unit in set(deploy.PORTS) | {deploy.PROVIDER}:
            mapped_unit = deploy.DISCOVERY if unit == deploy.PROVIDER else unit
            containers[unit]["Image"] = PAIR["baseline"]["images"][mapped_unit]
            containers[unit]["Config"]["Labels"].update({
                "org.opencontainers.image.source": deploy.REPOSITORY,
                "org.opencontainers.image.revision": PAIR["baseline"]["source_revisions"][mapped_unit]})
        containers["nginx"]["Mounts"] = [{"Type": "bind", "Source": source,
                                           "Destination": "/etc/nginx/conf.d/default.conf", "RW": False}]
        self.stack.inspect.side_effect = containers.__getitem__
        self.api.run.return_value = "f" * 64 + "  /etc/nginx/conf.d/default.conf"
        verify = lambda: self.runtime._verify_effective_configuration(PAIR["baseline"], config)
        verify()
        self.stack.compose.assert_called_with("config", "--hash", "*", overlay=True)
        self.api.run.assert_called_with(*deploy.DOCKER, "exec", "b" * 64, "sha256sum", "/etc/nginx/conf.d/default.conf")
        stale = deepcopy(expected)
        stale["services"]["identity-service"]["environment"] = {"SYNTHETIC": "stale"}
        self.stack.overlay.write_text(json.dumps(stale), encoding="utf-8")
        with self.assertRaisesRegex(store.Held, "overlay"):
            verify()
        self.stack.overlay.write_text(json.dumps(expected), encoding="utf-8")
        containers["identity-service"]["Config"]["Labels"]["com.docker.compose.config-hash"] = "c" * 64
        with self.assertRaisesRegex(store.Held, "running service configuration"):
            verify()
        containers["identity-service"]["Config"]["Labels"]["com.docker.compose.config-hash"] = "a" * 64
        for unit, field, changed in (
                ("identity-service", "Image", "sha256:" + "e" * 64),
                (deploy.PROVIDER, "Image", "sha256:" + "e" * 64),
                ("web", "State", {"Running": False, "OOMKilled": False}),
                ("commerce-service", "State", {"Running": True, "OOMKilled": True}),
                ("event-service", "RestartCount", 1)):
            with self.subTest(unit=unit, field=field):
                original = containers[unit][field]
                containers[unit][field] = changed
                with self.assertRaisesRegex(store.Held, "image, provenance or state changed"):
                    verify()
                containers[unit][field] = original
        for unit in ("api-gateway", deploy.PROVIDER):
            labels = containers[unit]["Config"]["Labels"]
            original = labels["org.opencontainers.image.revision"]
            labels["org.opencontainers.image.revision"] = "c" * 40
            with self.assertRaisesRegex(store.Held, "image, provenance or state changed"):
                verify()
            labels["org.opencontainers.image.revision"] = original
        verify()
        self.api.run.return_value = "e" * 64 + "  /etc/nginx/conf.d/default.conf"
        with self.assertRaisesRegex(store.Held, "configuration content"):
            verify()
        self.stack.use_images.assert_not_called()

    def test_stale_baseline_at_replacement_prevents_any_candidate_import(self):
        self.runtime.verified_pair()
        self.runtime.healthy_runtime = Mock(side_effect=store.Held("running configuration differs"))
        with self.assertRaises(store.Held):
            self.runtime.replace_candidate(PAIR, SCOPE)
        self.api.run.assert_not_called()
        self.stack.use_images.assert_not_called()

    def test_google_overlay_is_part_of_exact_private_configuration_and_selection(self):
        self.runtime._configuration = guest.GuestRuntime._configuration.__get__(self.runtime)
        self.stack.directory = self.root
        self.stack.engagement = False
        self.stack.google_oauth = True
        self.api.root_chain = Mock()
        self.api.COMPOSE_FILES = deploy.COMPOSE_FILES
        self.api.INGRESS_CONFIG = deploy.INGRESS_CONFIG
        self.api.GOOGLE_COMPOSE = deploy.GOOGLE_COMPOSE
        self.api.sha.side_effect = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
        config = {"services": {"identity-service": {}}}
        self.stack.config.return_value = config
        names = (*deploy.COMPOSE_FILES, ".env", "data/kafka-tls.sh", "data/kafka.sh",
                 "data/postgres.sql", deploy.INGRESS_CONFIG, deploy.GOOGLE_COMPOSE)
        hashes = {}
        for name in names:
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("synthetic " + name, encoding="utf-8")
            hashes[name] = self.api.sha(path)
        self.enrollment.settings["configuration_sha256"] = guest.private_configuration_fingerprint(config, hashes)
        self.assertEqual(self.runtime._configuration(), config)
        google = self.root / deploy.GOOGLE_COMPOSE
        self.assertEqual(self.runtime._controlled_files[str(google)], hashes[deploy.GOOGLE_COMPOSE])
        self.api.secure.assert_any_call(google, 0)
        google.write_text("changed synthetic settings", encoding="utf-8")
        with self.assertRaisesRegex(store.Held, "configuration does not match"):
            self.runtime._configuration()
        google.unlink()
        with self.assertRaisesRegex(store.Held, "configuration selection changed"):
            self.runtime._configuration()
        self.stack.google_oauth = False
        hashes.pop(deploy.GOOGLE_COMPOSE)
        self.enrollment.settings["configuration_sha256"] = guest.private_configuration_fingerprint(config, hashes)
        self.assertEqual(self.runtime._configuration(), config)
        google.write_text("unexpected synthetic overlay", encoding="utf-8")
        with self.assertRaisesRegex(store.Held, "configuration selection changed"):
            self.runtime._configuration()

    def test_private_fingerprint_changes_with_effective_settings_and_file_bytes(self):
        original = guest.private_configuration_fingerprint({"environment": {"synthetic": "one"}}, {"file": "a" * 64})
        self.assertNotEqual(original, guest.private_configuration_fingerprint({"environment": {"synthetic": "two"}}, {"file": "a" * 64}))
        self.assertNotEqual(original, guest.private_configuration_fingerprint({"environment": {"synthetic": "one"}}, {"file": "b" * 64}))


if __name__ == "__main__":
    unittest.main(verbosity=2)
