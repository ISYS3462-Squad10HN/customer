"""Synthetic tests of proposed guest maintenance dispatch; no live Docker or guest."""
from contextlib import ExitStack, redirect_stdout
from copy import deepcopy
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
from test_rehearsal_caller import A, C, PAIR, SCOPE, FakeRuntime
import time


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
        self.read_record = self.ctx.enter_context(patch.object(caller, "read_inherited_record", side_effect=store.Held("no operator descriptor")))
        self.ctx.enter_context(patch.object(deploy.os, "geteuid", return_value=0, create=True))
        real_lstat = Path.lstat

        def fixture_lstat(path):
            value = real_lstat(path)
            if path in (self.state, self.inbox):
                return SimpleNamespace(st_uid=0, st_mode=stat.S_IFDIR | 0o700)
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
        for mock in (self.current, self.load, self.transact, self.retain, self.engagement):
            mock.assert_not_called()

    def ordinary_modes(self):
        return (["--current"], ["--source-sha", "b" * 40, "--bundle", str(self.inbox / ("b" * 40))],
                ["--retain", "apply"], ["--engagement-config", "apply"])

    def test_ordinary_unenrolled_current_unchanged(self):
        del self.target["rehearsal"]
        self.assertEqual(self.command(["--current"]).strip(), "a" * 40)
        self.current.assert_called_once()
        self.read_record.assert_not_called()

    def test_armed_record_blocks_all_ordinary_modes_without_reading_it(self):
        store.Ledger.commission_empty(self.state / guest.LEDGER_NAME)
        self.request.write_text("malformed not ordinary input", encoding="utf-8")
        for argv in self.ordinary_modes():
            with self.subTest(argv=argv), self.assertRaises(store.Held):
                self.command(argv)
        self.assert_no_ordinary_mutation()
        self.read_record.assert_not_called()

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
                                   DOCKER=deploy.DOCKER, run=Mock(), DISCOVERY=deploy.DISCOVERY,
                                   PROVIDER_LABEL=deploy.PROVIDER_LABEL, REPOSITORY=deploy.REPOSITORY,
                                   verify_recovery=Mock(), sha=Mock(return_value="d" * 64))
        self.stack = Mock()
        self.pair = deepcopy(PAIR)
        self.enrollment = SimpleNamespace(settings={"configuration_revision": "f" * 40})
        self.runtime = guest.GuestRuntime(self.api, self.stack, {}, self.state, self.root / "pending.json",
                                         self.enrollment, self.pair, Mock())
        self.runtime._configuration = Mock(return_value={})
        self.runtime._unchanged_manifest = Mock()
        self.runtime._image = Mock()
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
        (self.root / "pending.json").write_text("fixture", encoding="utf-8")
        with self.assertRaises(store.Held):
            self.runtime.active_checkpoint()
        self.stack.use_images.assert_not_called()

    def test_candidate_actual_image_provenance_mismatch_refuses_before_replacement(self):
        self.runtime.verified_pair()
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

    def test_baseline_restore_does_not_touch_unrelated_units_or_active_checkpoint(self):
        self.stack.inspect.side_effect = lambda unit: {"Image": PAIR["baseline"]["images"][unit]}
        self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_called_once_with(PAIR["baseline"]["images"], SCOPE, True)
        self.assertEqual(self.state.read_bytes(), self.original)
        self.stack.use_images.reset_mock()
        self.stack.inspect.side_effect = lambda unit: {"Image": "sha256:" + "e" * 64}
        with self.assertRaises(store.Held):
            self.runtime.restore_baseline(PAIR, SCOPE)
        self.stack.use_images.assert_not_called()

    def test_private_fingerprint_changes_with_effective_settings_and_file_bytes(self):
        original = guest.private_configuration_fingerprint({"environment": {"synthetic": "one"}}, {"file": "a" * 64})
        self.assertNotEqual(original, guest.private_configuration_fingerprint({"environment": {"synthetic": "two"}}, {"file": "a" * 64}))
        self.assertNotEqual(original, guest.private_configuration_fingerprint({"environment": {"synthetic": "one"}}, {"file": "b" * 64}))


if __name__ == "__main__":
    unittest.main(verbosity=2)
