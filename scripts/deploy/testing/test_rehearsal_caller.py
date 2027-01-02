"""Synthetic caller checks: no guest, deployment entry point, Docker or credentials."""
from copy import deepcopy
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import time
import unittest
from unittest.mock import Mock, patch
from uuid import UUID

import rehearsal_caller as caller
import rehearsal_ledger as store


A, B, C = (str(UUID(int=i)) for i in (1, 2, 3))


def checkpoint(seed):
    return {"revision": seed * 40, "manifest_sha256": seed * 64,
            "configuration_revision": "f" * 40, "fixture": True,
            "images": {unit: "sha256:" + seed * 64 for unit in store.UNITS},
            "source_revisions": {unit: seed * 40 for unit in store.UNITS}}


PAIR = {"target": store.TARGET_INTENT, "baseline": checkpoint("a"), "candidate": checkpoint("b")}
# This scenario exercises precisely all seven client image replacements.
for unit in store.UNITS - caller.REGISTRY_CLIENTS:
    for field in ("images", "source_revisions"):
        PAIR["candidate"][field][unit] = PAIR["baseline"][field][unit]
SCOPE = sorted(caller.REGISTRY_CLIENTS)


class Interrupted(BaseException):
    """Model abrupt process loss which must not be treated as a clean return."""


class FakeRuntime:
    """No real I/O; observations and workload transitions are independently staged."""

    def __init__(self, ledger):
        self.ledger = ledger
        self.pair = deepcopy(PAIR)
        self.active = deepcopy(PAIR["baseline"])
        self.running = deepcopy(PAIR["baseline"])
        self.operations = []
        self.lock = True
        self.on_replace = lambda: None
        self.on_restore = lambda: None
        self.on_observe = lambda: None

    def require_exclusive(self):
        store.need(self.lock, "exclusive deployment lock required")

    def verified_pair(self):
        self.require_exclusive()
        self.operations.append("verified-pair")
        return deepcopy(self.pair)

    def active_checkpoint(self):
        self.require_exclusive()
        return deepcopy(self.active)

    def healthy_runtime(self):
        self.require_exclusive()
        self.on_observe()
        self.operations.append("verified-runtime")
        return deepcopy(self.running)

    def replace_candidate(self, pair, units):
        self.require_exclusive()
        record = self.ledger.pending()
        assert record["stage"] == "consumed" and record["pair"] == pair and units == SCOPE
        self.operations.append("replace")
        self.running = deepcopy(pair["candidate"])
        self.on_replace()

    def restore_baseline(self, pair, units):
        self.require_exclusive()
        record = self.ledger.pending()
        assert record["stage"] in {"candidate-verified", "failed"} and record["pair"] == pair and units == SCOPE
        self.operations.append("restore")
        self.on_restore()
        self.running = deepcopy(pair["baseline"])

    @property
    def changes(self):
        return [value for value in self.operations if value in ("replace", "restore")]


class CallerTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "ledger.sqlite"
        self.ledger = store.Ledger.commission_empty(self.path)
        self.runtime = FakeRuntime(self.ledger)
        self.records = Mock()
        self.fixed_request = self.request()
        self.records.request.side_effect = lambda: deepcopy(self.fixed_request)
        self.records.disposition.side_effect = lambda: self.disposition()
        self.caller = caller.Caller(self.ledger, self.runtime, self.records)

    def request(self, decision=A, pair=PAIR):
        return {"decision": decision, "pair": deepcopy(pair), "replacement_units": SCOPE.copy(),
                "expires_at": int(time.time()) + 300, "rollback_compatible": True}

    def disposition(self, terminal="restored", disposition=C):
        return {"decision": A, "pair": deepcopy(PAIR), "terminal": terminal,
                "disposition": disposition, "restored_baseline": deepcopy(PAIR["baseline"])}

    def hold(self, stage, changes):
        reopened = store.Ledger(self.path)
        self.assertEqual(reopened.pending()["stage"], stage)
        self.assertEqual(reopened.pending()["pair"], PAIR)
        with self.assertRaises(store.Held):
            reopened.require_settled()
        self.assertEqual(self.runtime.active, PAIR["baseline"])
        self.assertEqual(self.runtime.changes, changes)

    def settled_no_mutation(self):
        store.Ledger(self.path).require_settled()
        self.assertEqual(self.runtime.changes, [])
        self.assertEqual(self.runtime.running, PAIR["baseline"])
        self.assertEqual(self.runtime.active, PAIR["baseline"])

    def test_only_exact_healthy_candidate_and_baseline_then_separate_disposition(self):
        record = self.caller.begin()
        self.assertEqual(record["stage"], "restored")
        self.hold("restored", ["replace", "restore"])
        self.assertEqual(self.runtime.running, PAIR["baseline"])
        self.records.disposition.assert_not_called()
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.assertEqual(self.records.request.call_count, 2)
        result = self.caller.dispose()
        self.assertEqual(result["reconciled_disposition"], C)
        self.ledger.require_settled()
        self.assertEqual(self.runtime.changes, ["replace", "restore"])
        with self.assertRaises(store.Held):
            self.caller.begin()  # same durable decision cannot re-enter
        with self.assertRaises(store.Held):
            self.caller.dispose()  # disposition cannot be replayed
        self.assertEqual(self.runtime.changes, ["replace", "restore"])

    def test_protected_request_absent_malformed_expired_or_wrong_scope_never_mutates(self):
        mutations = [
            lambda r: r.update(expires_at=int(time.time()) - 1),
            lambda r: r.update(expires_at=True),
            lambda r: r.update(decision="bad"),
            lambda r: r.update(extra=True),
            lambda r: r.pop("rollback_compatible"),
            lambda r: r.update(rollback_compatible=False),
            lambda r: r.update(rollback_compatible="true"),
            lambda r: r.update(replacement_units=SCOPE[:-1]),
            lambda r: r["pair"].update(target="production"),
            lambda r: r["pair"]["candidate"].update(configuration_revision="e" * 40),
            lambda r: r["pair"]["candidate"].update(fixture=False),
            lambda r: r["pair"]["candidate"]["images"].update({"api-gateway": PAIR["baseline"]["images"]["api-gateway"]}),
            lambda r: r["pair"]["candidate"]["source_revisions"].pop("identity-service"),
        ]
        for mutate in mutations:
            with self.subTest(mutate=mutate):
                request = self.request()
                mutate(request)
                self.records.request.side_effect = None
                self.records.request.return_value = request
                with self.assertRaises(store.Held):
                    self.caller.begin()
                self.settled_no_mutation()
        self.records.request.side_effect = store.Held("no protected record")
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.settled_no_mutation()

    def test_fixture_mode_expansion_cannot_substitute_for_seven_real_changes(self):
        pair = deepcopy(PAIR)
        for unit in ("api-gateway", "discovery-service"):
            for field in ("images", "source_revisions"):
                pair["candidate"][field][unit] = pair["baseline"][field][unit]
        pair["candidate"]["fixture"] = False
        self.assertEqual(store.replacements(pair), SCOPE)
        self.records.request.side_effect = lambda: self.request(pair=pair)
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.settled_no_mutation()

    def test_signed_pair_manifest_baseline_source_image_or_config_mismatch_never_mutates(self):
        for mutate in (
            lambda p: p["candidate"].update(manifest_sha256="c" * 64),
            lambda p: p["baseline"].update(revision="c" * 40),
            lambda p: p["candidate"]["source_revisions"].update({"identity-service": "c" * 40}),
            lambda p: p["candidate"]["images"].update({"identity-service": "sha256:" + "c" * 64}),
            lambda p: p["baseline"].update(configuration_revision="c" * 40),
        ):
            self.runtime.pair = deepcopy(PAIR)
            mutate(self.runtime.pair)
            with self.assertRaises(store.Held):
                self.caller.begin()
            self.settled_no_mutation()

    def test_unhealthy_baseline_wrong_active_or_missing_lock_never_consumes(self):
        self.runtime.on_observe = Mock(side_effect=store.Held("readiness"))
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.settled_no_mutation()
        self.runtime.on_observe = lambda: None
        self.runtime.active["revision"] = "e" * 40
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.ledger.require_settled()
        self.assertEqual(self.runtime.changes, [])
        self.runtime.active = deepcopy(PAIR["baseline"])
        self.runtime.lock = False
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.settled_no_mutation()

    def test_missing_ledger_and_consume_failures_do_not_mutate(self):
        absent = store.Ledger(self.path.with_name("absent.sqlite"))
        with self.assertRaises(store.Held):
            caller.Caller(absent, self.runtime, self.records).begin()
        self.assertFalse(absent.path.exists())
        self.settled_no_mutation()
        with patch.object(store, "_commit", side_effect=OSError("commit unavailable")):
            with self.assertRaises(store.Held):
                self.caller.begin()
        self.settled_no_mutation()
        commit = store._commit

        def lost(db):
            commit(db)
            raise OSError("lost acknowledgement")

        with patch.object(store, "_commit", side_effect=lost):
            with self.assertRaises(store.Held):
                self.caller.begin()
        self.hold("consumed", [])
        self.assertEqual(self.caller.recover()["stage"], "unsuccessful")
        self.hold("unsuccessful", ["restore"])

    def test_expiry_rechecked_at_durable_consumption_after_verification(self):
        expiry = int(time.time()) + 60
        request = self.request()
        request["expires_at"] = expiry
        self.records.request.side_effect = lambda: request
        with patch.object(caller.time, "time", side_effect=(expiry - 2, expiry - 1, expiry + 1)):
            with self.assertRaises(store.Held):
                self.caller.begin()
        self.settled_no_mutation()

    def test_protected_request_changed_while_verifying_never_consumes(self):
        first = self.request()
        second = deepcopy(first)
        second["decision"] = B
        self.records.request.side_effect = (first, second)
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.settled_no_mutation()

    def test_lost_outer_lock_after_consumption_holds_without_mutating(self):
        actual = self.ledger.consume

        def lost(*args):
            actual(*args)
            self.runtime.lock = False

        with patch.object(self.ledger, "consume", side_effect=lost):
            with self.assertRaises(store.Held):
                self.caller.begin()
        self.hold("consumed", [])
        self.runtime.lock = True
        self.assertEqual(self.caller.recover()["stage"], "unsuccessful")

    def test_candidate_wrong_actual_image_or_route_failure_is_unsuccessful(self):
        def mismatch():
            self.runtime.running["images"]["api-gateway"] = "sha256:" + "c" * 64
        self.runtime.on_replace = mismatch
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.hold("unsuccessful", ["replace", "restore"])
        self.assertEqual(self.runtime.running, PAIR["baseline"])

    def test_candidate_health_or_registry_failure_recovers_baseline(self):
        def bad_route():
            if self.runtime.running == PAIR["candidate"]:
                raise store.Held("dependent route failed")
        self.runtime.on_observe = bad_route
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.hold("unsuccessful", ["replace", "restore"])
        self.assertEqual(self.runtime.running, PAIR["baseline"])
        self.records.disposition.side_effect = lambda: self.disposition("unsuccessful")
        self.assertEqual(self.caller.dispose()["stage"], "unsuccessful")
        self.ledger.require_settled()

    def test_interrupted_after_replacement_does_not_restart_candidate(self):
        self.runtime.on_replace = Mock(side_effect=Interrupted())
        with self.assertRaises(Interrupted):
            self.caller.begin()
        self.hold("consumed", ["replace"])
        self.assertEqual(self.runtime.running, PAIR["candidate"])
        self.records.request.side_effect = AssertionError("request must not be reread during recovery")
        self.assertEqual(self.caller.recover()["stage"], "unsuccessful")
        self.hold("unsuccessful", ["replace", "restore"])

    def test_interrupted_after_verified_candidate_only_recovers_unsuccessful(self):
        self.runtime.on_restore = Mock(side_effect=Interrupted())
        with self.assertRaises(Interrupted):
            self.caller.begin()
        self.hold("candidate-verified", ["replace", "restore"])
        self.runtime.on_restore = lambda: None
        self.assertEqual(self.caller.recover()["stage"], "unsuccessful")
        self.hold("unsuccessful", ["replace", "restore", "restore"])

    def test_restore_failure_remains_held_until_exact_operator_recovery(self):
        self.runtime.on_restore = Mock(side_effect=store.Held("recovery unhealthy"))
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.hold("failed", ["replace", "restore"])
        with self.assertRaises(store.Held):
            self.caller.dispose()
        self.runtime.on_restore = lambda: None
        self.assertEqual(self.caller.recover()["stage"], "unsuccessful")
        self.hold("unsuccessful", ["replace", "restore", "restore"])

    def test_candidate_verification_lost_acknowledgement_cannot_credit_success(self):
        actual = self.ledger.candidate_verified

        def lost(*args):
            actual(*args)
            raise store.Held("lost candidate acknowledgement")

        with patch.object(self.ledger, "candidate_verified", side_effect=lost):
            with self.assertRaises(store.Held):
                self.caller.begin()
        self.hold("unsuccessful", ["replace", "restore"])

    def test_runtime_adapter_must_not_promote_candidate_checkpoint(self):
        def invalid_commit():
            self.runtime.active = deepcopy(PAIR["candidate"])
        self.runtime.on_replace = invalid_commit
        with self.assertRaises(store.Held):
            self.caller.begin()
        self.assertEqual(self.ledger.pending()["stage"], "failed")
        self.assertEqual(self.runtime.changes, ["replace"])
        with self.assertRaises(store.Held):
            self.caller.recover()
        self.assertEqual(self.runtime.changes, ["replace"])

    def test_terminal_lost_acknowledgement_stays_held_no_second_replacement(self):
        actual = self.ledger.baseline_restored

        def lost(*args, **kwargs):
            actual(*args, **kwargs)
            raise store.Held("lost terminal acknowledgement")

        with patch.object(self.ledger, "baseline_restored", side_effect=lost):
            with self.assertRaises(store.Held):
                self.caller.begin()
        self.hold("restored", ["replace", "restore"])
        self.assertEqual(self.caller.recover()["stage"], "restored")
        self.hold("restored", ["replace", "restore"])
        self.assertEqual(self.caller.dispose()["stage"], "restored")

    def test_disposition_wrong_id_pair_terminal_baseline_and_failed_fresh_health_stay_held(self):
        self.caller.begin()
        for mutate in (
            lambda d: d.update(decision=B),
            lambda d: d.update(terminal="unsuccessful"),
            lambda d: d["pair"]["candidate"].update(manifest_sha256="c" * 64),
            lambda d: d["restored_baseline"].update(manifest_sha256="c" * 64),
            lambda d: d.update(disposition="bad"),
        ):
            value = self.disposition()
            mutate(value)
            self.records.disposition.side_effect = None
            self.records.disposition.return_value = value
            with self.assertRaises(store.Held):
                self.caller.dispose()
            self.hold("restored", ["replace", "restore"])
        self.records.disposition.side_effect = lambda: self.disposition()
        self.runtime.on_observe = Mock(side_effect=store.Held("baseline not healthy"))
        with self.assertRaises(store.Held):
            self.caller.dispose()
        self.hold("restored", ["replace", "restore"])
        self.assertIsNone(self.ledger.pending()["disposition"])

    def test_staged_disposition_lost_response_requires_matching_explicit_retry(self):
        self.caller.begin()
        actual = self.ledger.dispose

        def lost(*args):
            actual(*args)
            raise store.Held("lost disposition acknowledgement")

        with patch.object(self.ledger, "dispose", side_effect=lost):
            with self.assertRaises(store.Held):
                self.caller.dispose()
        self.hold("restored", ["replace", "restore"])
        self.assertEqual(self.ledger.pending()["disposition"], C)
        self.assertIsNone(self.ledger.pending()["reconciled_disposition"])
        self.records.disposition.side_effect = lambda: self.disposition(disposition=B)
        with self.assertRaises(store.Held):
            self.caller.dispose()
        self.hold("restored", ["replace", "restore"])
        self.records.disposition.side_effect = lambda: self.disposition()
        self.assertEqual(self.caller.dispose()["reconciled_disposition"], C)
        self.ledger.require_settled()


    def test_disposition_changed_after_staging_cannot_reconcile(self):
        self.caller.begin()
        first = self.disposition()
        second = self.disposition(disposition=B)
        self.records.disposition.side_effect = (first, first, second)
        with self.assertRaises(store.Held):
            self.caller.dispose()
        self.hold("restored", ["replace", "restore"])
        self.assertEqual(self.ledger.pending()["disposition"], C)
        self.records.disposition.side_effect = lambda: first
        self.assertEqual(self.caller.dispose()["reconciled_disposition"], C)

    def test_reconciliation_failure_before_commit_keeps_exact_staged_hold(self):
        self.caller.begin()
        with patch.object(self.ledger, "reconcile_disposition", side_effect=store.Held("write failed")):
            with self.assertRaises(store.Held):
                self.caller.dispose()
        self.hold("restored", ["replace", "restore"])
        self.assertEqual(self.ledger.pending()["disposition"], C)
        self.assertIsNone(self.ledger.pending()["reconciled_disposition"])
        self.assertEqual(self.caller.dispose()["reconciled_disposition"], C)
        self.ledger.require_settled()


class RecordTests(unittest.TestCase):
    def test_strict_json_and_unprotected_metadata(self):
        self.assertEqual(caller._decode(b'{"key":1}'), {"key": 1})
        for raw in (b'', b'[]', b'{"key":1,"key":2}', b'{"key":NaN}', b'\xff', b'x' * (caller.MAX_RECORD_BYTES + 1)):
            with self.subTest(raw=raw[:30]), self.assertRaises(store.Held):
                caller._decode(raw)
        good = dict(st_mode=stat.S_IFREG | 0o640, st_uid=0, st_nlink=1, st_size=7)
        caller._file(SimpleNamespace(**good))
        for mutation in ({"st_uid": 123}, {"st_nlink": 2}, {"st_mode": stat.S_IFLNK | 0o777},
                         {"st_mode": stat.S_IFREG | 0o660}, {"st_mode": stat.S_IFREG | 0o644},
                         {"st_size": 0}, {"st_size": caller.MAX_RECORD_BYTES + 1}):
            with self.assertRaises(store.Held):
                caller._file(SimpleNamespace(**(good | mutation)))
        caller._directory(SimpleNamespace(st_mode=stat.S_IFDIR | 0o755, st_uid=0))
        for mode, uid in ((stat.S_IFDIR | 0o777, 0), (stat.S_IFDIR | 0o755, 1), (stat.S_IFLNK | 0o777, 0)):
            with self.assertRaises(store.Held):
                caller._directory(SimpleNamespace(st_mode=mode, st_uid=uid))

    def test_inherited_descriptor_requires_root_only_exact_read_only_record(self):
        values = dict(st_mode=stat.S_IFREG | 0o600, st_uid=0, st_nlink=1, st_size=9,
                      st_dev=1, st_ino=2, st_mtime_ns=3, st_ctime_ns=4)
        record = SimpleNamespace(**values)
        with patch.object(caller.os, "O_ACCMODE", 3, create=True):  # POSIX flag fixture on Windows too.
            caller._require_inherited_descriptor(record, record, os.O_RDONLY)
            for changed, flags in (({"st_mode": stat.S_IFREG | 0o640}, os.O_RDONLY),
                                   ({"st_ino": 9}, os.O_RDONLY), ({"st_uid": 123}, os.O_RDONLY),
                                   ({"st_nlink": 2}, os.O_RDONLY), ({}, os.O_RDWR)):
                with self.assertRaises(store.Held):
                    caller._require_inherited_descriptor(record, SimpleNamespace(**(values | changed)), flags)
                if "st_mode" in changed:
                    with self.assertRaises(store.Held):
                        group_readable = SimpleNamespace(**(values | changed))
                        caller._require_inherited_descriptor(group_readable, group_readable, flags)

    def test_records_read_only_fixed_distinct_paths_from_trusted_adapter(self):
        with TemporaryDirectory() as tmp:
            directory = Path(tmp)
            p, q = directory / "request", directory / "disposition"
            records = caller.ProtectedRecords(p, q)
            with patch.object(caller, "read_protected_record", return_value={}) as read:
                self.assertEqual(records.request(), {})
                self.assertEqual(records.disposition(), {})
                self.assertEqual([entry.args for entry in read.call_args_list], [(p,), (q,)])
            with self.assertRaises(store.Held):
                caller.ProtectedRecords(p, p)
            with self.assertRaises(store.Held):
                caller.ProtectedRecords(Path("untrusted-relative"), q)

    @unittest.skipUnless(os.name == "posix" and os.open in os.supports_dir_fd, "Linux descriptor test")
    def test_record_reader_refuses_symlinks_hardlinks_and_changed_snapshot(self):
        # Real descriptor operations in a temporary unprivileged fixture; only
        # owner/mode metadata of its parent directories is mocked as approved.
        with TemporaryDirectory() as tmp:
            directory = Path(tmp).resolve()
            p = directory / "record"
            p.write_bytes(b'{"key":1}')
            p.chmod(0o640)
            q = directory / "symlink"
            q.symlink_to(p)
            alias = directory / "hardlink"
            actual_fstat = os.fstat
            file_reads = 0

            def fake_fstat(fd, changed=False):
                nonlocal file_reads
                info = actual_fstat(fd)
                mode = info.st_mode
                if stat.S_ISDIR(mode):
                    mode = stat.S_IFDIR | 0o755
                else:
                    file_reads += 1
                return SimpleNamespace(st_mode=mode, st_uid=0, st_nlink=info.st_nlink, st_size=info.st_size,
                                       st_dev=info.st_dev, st_ino=info.st_ino,
                                       st_mtime_ns=info.st_mtime_ns + int(changed and file_reads > 1),
                                       st_ctime_ns=info.st_ctime_ns)

            with patch.object(caller.os, "fstat", side_effect=fake_fstat):
                self.assertEqual(caller.read_protected_record(p), {"key": 1})
                with self.assertRaises(store.Held):
                    caller.read_protected_record(q)
                os.link(p, alias)
                with self.assertRaises(store.Held):
                    caller.read_protected_record(p)
                alias.unlink()
            replacement = directory / "replacement"
            replacement.write_bytes(b'{"key":2}')
            replacement.chmod(0o640)
            file_reads = 0

            def swapped(fd):
                info = fake_fstat(fd)
                if file_reads == 2 and stat.S_ISREG(info.st_mode):
                    replacement.replace(p)
                return info

            with patch.object(caller.os, "fstat", side_effect=swapped):
                with self.assertRaises(store.Held):
                    caller.read_protected_record(p)
            file_reads = 0
            with patch.object(caller.os, "fstat", side_effect=lambda fd: fake_fstat(fd, changed=True)):
                with self.assertRaises(store.Held):
                    caller.read_protected_record(p)

    @unittest.skipUnless(os.name == "posix", "Linux inherited-descriptor fixture")
    def test_inherited_reader_actual_descriptor_matches_only_fixed_record(self):
        # The child alone maps its synthetic file onto FD 3. Real descriptor
        # identity/access mode are exercised; ownership of the temporary root
        # chain is simulated, no privileged operation or host path is needed.
        with TemporaryDirectory() as tmp:
            directory = Path(tmp).resolve()
            p, other = directory / "request", directory / "other"
            p.write_bytes(b'{"key":1}')
            other.write_bytes(b'{"key":2}')
            p.chmod(0o600)
            other.chmod(0o600)
            fd = os.open(p, os.O_RDONLY)
            try:
                code = r"""
import os, stat, sys
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
import rehearsal_caller as caller
import rehearsal_ledger as store
fd = int(sys.argv[3])
if fd != 3:
    os.dup2(fd, 3)
path, other = Path(sys.argv[1]), Path(sys.argv[2])
real_fstat, real_lstat = os.fstat, Path.lstat
def approved(info):
    mode = stat.S_IFDIR | 0o755 if stat.S_ISDIR(info.st_mode) else info.st_mode
    return SimpleNamespace(st_mode=mode, st_uid=0, st_nlink=info.st_nlink, st_size=info.st_size,
                           st_dev=info.st_dev, st_ino=info.st_ino, st_mtime_ns=info.st_mtime_ns,
                           st_ctime_ns=info.st_ctime_ns)
with patch.object(caller.os, 'fstat', side_effect=lambda fd: approved(real_fstat(fd))), \
     patch.object(Path, 'lstat', lambda path: approved(real_lstat(path))):
    assert caller.read_inherited_record(path) == {'key': 1}
    assert not os.get_inheritable(3)
    try:
        caller.read_inherited_record(other)
    except store.Held:
        pass
    else:
        raise AssertionError('descriptor must not select another operator record')
"""
                subprocess.run([sys.executable, "-B", "-c", code, str(p), str(other), str(fd)],
                               cwd=Path(__file__).resolve().parent, pass_fds=(fd,), check=True)
            finally:
                os.close(fd)

    def test_ordinary_entrypoints_have_no_caller_selection(self):
        # No remote intake can select the proposed local-only maintenance mode.
        # Actual guest invocation is exercised separately with synthetic fixtures.
        source = Path(__file__).resolve().parent
        root = source.parents[2]
        for path in (root / "scripts/release/testing_transport.py",
                     root / "scripts/release/testing_ingress.py", root / "scripts/release/testing_poll.py"):
            text = path.read_text(encoding="utf-8")
            self.assertNotIn("rehearsal_caller", text)
            self.assertNotIn("ProtectedRecords", text)
            self.assertNotIn('"--rehearsal"', text)
        self.assertNotIn('if __name__ == "__main__"', (source / "rehearsal_caller.py").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
