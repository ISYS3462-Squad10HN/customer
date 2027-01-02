"""Local file-backed tests; no production or Testing entry point, credentials or VM."""
from contextlib import closing
from copy import deepcopy
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Barrier, Thread
import time
import unittest
from unittest.mock import patch
from uuid import UUID

import rehearsal_ledger as store


A, B, C = (str(UUID(int=i)) for i in (1, 2, 3))
SOURCE = Path(__file__).resolve().parent


def checkpoint(seed, fixture=False):
    return {"revision": seed * 40, "manifest_sha256": seed * 64,
            "configuration_revision": "f" * 40, "fixture": fixture,
            "images": {unit: "sha256:" + seed * 64 for unit in store.UNITS},
            "source_revisions": {unit: seed * 40 for unit in store.UNITS}}


PAIR = {"target": store.TARGET_INTENT, "baseline": checkpoint("a"), "candidate": checkpoint("b")}


class LedgerTests(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "ledger.sqlite"
        self.ledger = store.Ledger.commission_empty(self.path)
        self.expiry = int(time.time()) + 600

    def new(self):
        return store.Ledger(self.path)

    def consume(self, identity=A, pair=PAIR):
        self.ledger.consume(identity, pair, self.expiry)

    def assert_hold(self, stage):
        ledger = self.new()
        self.assertEqual(ledger.pending()["stage"], stage)
        self.assertEqual(ledger.pending()["pair"], PAIR)
        with self.assertRaisesRegex(store.Held, "ordinary operation held"):
            ledger.require_settled()

    def test_mutation_progress_is_exact_scoped_and_phase_bound(self):
        pair = deepcopy(PAIR)
        for field in ("images", "source_revisions"):
            pair["candidate"][field]["service-registry"] = pair["baseline"][field]["service-registry"]
        self.consume(pair=pair)
        with self.assertRaises(store.Held):
            self.ledger.begin_mutation(B, pair, "identity-service", "candidate")
        with self.assertRaises(store.Held):
            self.ledger.begin_mutation(A, pair, "service-registry", "candidate")
        with self.assertRaises(store.Held):
            self.ledger.begin_mutation(A, pair, "provider-fixture", "candidate")
        with self.assertRaises(store.Held):
            self.ledger.begin_mutation(A, pair, "identity-service", "baseline")
        self.ledger.begin_mutation(A, pair, "identity-service", "candidate")
        self.assertEqual(self.new().pending()["pending_mutations"], {"identity-service": "candidate"})
        with self.assertRaises(store.Held):
            self.ledger.begin_mutation(A, pair, "identity-service", "candidate")
        with self.assertRaises(store.Held):
            self.ledger.candidate_verified(A, pair["candidate"])
        self.ledger.note_failure(A)
        self.assertEqual(self.new().pending()["pending_mutations"], {"identity-service": "candidate"})
        self.ledger.begin_mutation(A, pair, "discovery-service", "baseline")
        self.ledger.begin_mutation(A, pair, "identity-service", "baseline")
        with self.assertRaises(store.Held):
            self.ledger.finish_mutation(A, pair, "identity-service", "candidate")
        self.ledger.finish_mutation(A, pair, "identity-service", "baseline")
        self.assertEqual(self.new().pending()["pending_mutations"], {"discovery-service": "baseline"})
        # Full matched baseline verification can settle a lost unit response,
        # but leaves the separate exact terminal disposition outstanding.
        self.ledger.baseline_restored(A, pair["baseline"], successful=False)
        self.assertEqual(self.new().pending()["pending_mutations"], {})
        with self.assertRaises(store.Held):
            self.ledger.require_settled()
        self.ledger.dispose(A, pair, "unsuccessful", C)
        self.ledger.reconcile_disposition(A, pair, "unsuccessful", C)
        self.ledger.require_settled()

    def test_mutation_fixture_requires_same_enabled_profile_and_discovery_scope(self):
        pair = deepcopy(PAIR)
        pair["baseline"]["fixture"] = pair["candidate"]["fixture"] = True
        self.consume(pair=pair)
        self.ledger.begin_mutation(A, pair, "provider-fixture", "candidate")
        self.ledger.finish_mutation(A, pair, "provider-fixture", "candidate")
        self.assertEqual(self.new().pending()["pending_mutations"], {})

    def test_mutation_marker_before_after_commit_failures_are_durable(self):
        self.consume()
        real_commit = store._commit
        def fail_before(_db):
            raise OSError("synthetic before commit")
        def fail_after(db):
            real_commit(db)
            raise OSError("synthetic after commit")
        with patch.object(store, "_commit", side_effect=fail_before), self.assertRaises(store.Held):
            self.ledger.begin_mutation(A, PAIR, "identity-service", "candidate")
        self.assertEqual(self.new().pending()["pending_mutations"], {})
        with patch.object(store, "_commit", side_effect=fail_after), self.assertRaises(store.Held):
            self.ledger.begin_mutation(A, PAIR, "identity-service", "candidate")
        self.assertEqual(self.new().pending()["pending_mutations"], {"identity-service": "candidate"})
        with patch.object(store, "_commit", side_effect=fail_before), self.assertRaises(store.Held):
            self.ledger.finish_mutation(A, PAIR, "identity-service", "candidate")
        self.assertEqual(self.new().pending()["pending_mutations"], {"identity-service": "candidate"})
        with patch.object(store, "_commit", side_effect=fail_after), self.assertRaises(store.Held):
            self.ledger.finish_mutation(A, PAIR, "identity-service", "candidate")
        self.assertEqual(self.new().pending()["pending_mutations"], {})
        with self.assertRaises(store.Held):
            self.ledger.require_settled()

    def test_legacy_record_without_mutation_marker_is_readable_not_an_ownership_claim(self):
        self.consume()
        with closing(sqlite3.connect(self.path)) as db, db:
            records = json.loads(db.execute("SELECT records FROM rehearsal").fetchone()[0])
            records[0].pop("pending_mutations")
            db.execute("UPDATE rehearsal SET records = ?", (json.dumps(records),))
        self.assertNotIn("pending_mutations", self.new().pending())
        with self.assertRaises(store.Held):
            self.ledger.finish_mutation(A, PAIR, "identity-service", "candidate")
        with self.assertRaises(store.Held):
            self.ledger.require_settled()
        self.ledger.note_failure(A)
        self.assertEqual(self.new().pending()["stage"], "failed")
        self.ledger.begin_mutation(A, PAIR, "identity-service", "baseline")
        self.assertEqual(self.new().pending()["pending_mutations"], {"identity-service": "baseline"})

    def test_invalid_mutation_marker_in_stored_record_never_authorizes(self):
        self.consume()
        good = self.new().pending()
        for bad in ({"postgres": "candidate"}, {"provider-fixture": "candidate"},
                    {"identity-service": "baseline"}, {"identity-service": "unknown"}):
            record = deepcopy(good)
            record["pending_mutations"] = bad
            with closing(sqlite3.connect(self.path)) as db, db:
                db.execute("UPDATE rehearsal SET records = ?", (json.dumps([record]),))
            with self.assertRaisesRegex(store.Held, "invalid rehearsal per-unit mutation"):
                self.new().pending()

    def test_initialized_empty_is_settled_but_missing_is_not(self):
        self.ledger.require_settled()
        with self.assertRaises(FileExistsError):
            store.Ledger.commission_empty(self.path)
        absent = store.Ledger(self.path.with_name("absent"))
        with self.assertRaises(store.Held):
            absent.require_settled()
        self.assertFalse(absent.path.exists())
        empty = self.path.with_name("empty")
        empty.touch()
        with self.assertRaises(store.Held):
            store.Ledger(empty).require_settled()

    def test_corruption_or_unknown_version_is_a_hold(self):
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("UPDATE rehearsal SET records = ?", ('[{"stage":"restored"}]',))
        with self.assertRaises(store.Held):
            self.new().require_settled()
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("DELETE FROM rehearsal")
        with self.assertRaises(store.Held):
            self.new().require_settled()

    def test_unexpected_schema_and_duplicate_record_fields_refused(self):
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("CREATE TABLE other (value)")
        with self.assertRaises(store.Held):
            self.new().require_settled()
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("DROP TABLE other")
            db.execute("UPDATE rehearsal SET records = ?", ('[{"decision":"a","decision":"b"}]',))
        with self.assertRaises(store.Held):
            self.new().require_settled()

    def test_invalid_pair_scope_lifetime_or_zero_change_refuses(self):
        for mutation in (
            lambda p: p["candidate"]["images"].pop("api-gateway"),
            lambda p: p.update(target="production"),
            lambda p: p["candidate"]["source_revisions"].pop("api-gateway"),
            lambda p: p["candidate"].update(images=p["baseline"]["images"]),
            lambda p: p["candidate"].update(revision=p["baseline"]["revision"]),
            lambda p: p["candidate"].update(configuration_revision="unknown"),
            lambda p: p["candidate"].update(manifest_sha256="unknown"),
        ):
            pair = deepcopy(PAIR)
            mutation(pair)
            with self.assertRaises(store.Held):
                self.consume(pair=pair)
        with self.assertRaises(store.Held):
            self.ledger.consume(A, PAIR, int(time.time()) - 1)
        self.new().require_settled()

    def test_valid_but_different_configuration_pair_is_unsupported_before_consumption(self):
        changed_config = deepcopy(PAIR)
        changed_config["candidate"]["configuration_revision"] = "e" * 40
        with self.assertRaisesRegex(store.Held, "configuration-changing rehearsal pair"):
            self.consume(pair=changed_config)
        self.assertIsNone(self.new().record(A))
        self.new().require_settled()
        # Refusal did not consume the ID for the supported same-configuration pair.
        self.consume()
        self.assert_hold("consumed")

    def test_stored_configuration_mismatch_cannot_be_reopened_as_valid(self):
        self.consume()
        with closing(sqlite3.connect(self.path)) as db, db:
            records = json.loads(db.execute("SELECT records FROM rehearsal").fetchone()[0])
            records[0]["pair"]["candidate"]["configuration_revision"] = "e" * 40
            db.execute("UPDATE rehearsal SET records = ?", (json.dumps(records),))
        with self.assertRaisesRegex(store.Held, "configuration-changing rehearsal pair"):
            self.new().require_settled()
        with self.assertRaisesRegex(store.Held, "configuration-changing rehearsal pair"):
            self.new().candidate_verified(A, PAIR["candidate"])

    def test_reopen_each_stage_and_hold_retention_until_exact_disposition(self):
        self.consume()
        self.assert_hold("consumed")
        self.assertEqual(set(self.new().pending()["replacement_units"]), store.UNITS)
        with self.assertRaises(store.Held):
            self.new().dispose(A, PAIR, "restored", C)
        self.new().candidate_verified(A, PAIR["candidate"])
        self.assert_hold("candidate-verified")
        self.new().baseline_restored(A, PAIR["baseline"], successful=True)
        self.assert_hold("restored")
        for decision, outcome in ((B, "restored"), (A, "unsuccessful")):
            with self.assertRaises(store.Held):
                self.new().dispose(decision, PAIR, outcome, C)
        wrong_pair = deepcopy(PAIR)
        wrong_pair["baseline"]["configuration_revision"] = "a" * 40
        wrong_pair["candidate"]["configuration_revision"] = "a" * 40
        with self.assertRaises(store.Held):
            self.new().dispose(A, wrong_pair, "restored", C)
        self.new().dispose(A, PAIR, "restored", C)
        self.assert_hold("restored")
        self.new().reconcile_disposition(A, PAIR, "restored", C)
        self.new().require_settled()
        self.assertEqual(self.new().record(A)["stage"], "restored")
        self.assertEqual(self.new().record(A)["disposition"], C)
        self.assertEqual(self.new().record(A)["reconciled_disposition"], C)
        for spent in (A, C):
            with self.assertRaises(store.Held):
                self.consume(spent)
        self.consume(B)
        self.assert_hold("consumed")

    def test_exact_pair_required_on_both_legs(self):
        self.consume()
        altered = deepcopy(PAIR["candidate"])
        altered["configuration_revision"] = "e" * 40
        with self.assertRaises(store.Held):
            self.new().candidate_verified(A, altered)
        with self.assertRaises(store.Held):
            self.new().baseline_restored(A, PAIR["baseline"], successful=True)
        self.assert_hold("consumed")
        self.new().candidate_verified(A, PAIR["candidate"])
        altered = deepcopy(PAIR["baseline"])
        altered["images"]["review-service"] = PAIR["candidate"]["images"]["review-service"]
        with self.assertRaises(store.Held):
            self.new().baseline_restored(A, altered, successful=True)
        self.assert_hold("candidate-verified")

    def test_replacement_scope_keeps_fixture_recovery_units(self):
        pair = deepcopy(PAIR)
        pair["candidate"]["images"] = pair["baseline"]["images"].copy()
        pair["candidate"]["images"]["web"] = PAIR["candidate"]["images"]["web"]
        pair["candidate"]["source_revisions"] = pair["baseline"]["source_revisions"].copy()
        pair["candidate"]["source_revisions"]["web"] = PAIR["candidate"]["source_revisions"]["web"]
        pair["candidate"]["fixture"] = True
        self.consume(pair=pair)
        self.assertEqual(self.new().pending()["replacement_units"],
                         ["api-gateway", "discovery-service", "web"])
        with self.assertRaises(store.Held):
            self.new().require_settled()

    def test_forged_malformed_observation_and_lost_ledger_hold(self):
        self.consume()
        malformed = deepcopy(PAIR["candidate"])
        malformed["fixture"] = 0
        with self.assertRaises(store.Held):
            self.new().candidate_verified(A, malformed)
        self.assert_hold("consumed")
        self.path.unlink()  # isolated fixture; never simulate a deployed ledger
        with self.assertRaises(store.Held):
            self.new().require_settled()
        self.assertFalse(self.path.exists())

    def test_interrupted_candidate_verification_only_permits_unsuccessful_terminal(self):
        self.consume()
        self.new().baseline_restored(A, PAIR["baseline"], successful=False)
        self.assert_hold("unsuccessful")
        with self.assertRaises(store.Held):
            self.new().candidate_verified(A, PAIR["candidate"])
        self.new().dispose(A, PAIR, "unsuccessful", C)
        self.assert_hold("unsuccessful")
        self.new().reconcile_disposition(A, PAIR, "unsuccessful", C)
        self.new().require_settled()

    def test_candidate_failure_never_becomes_success_on_restart(self):
        self.consume()
        self.new().candidate_verified(A, PAIR["candidate"])
        self.new().note_failure(A)
        self.assert_hold("failed")
        with self.assertRaises(store.Held):
            self.new().baseline_restored(A, PAIR["baseline"], successful=True)
        self.new().baseline_restored(A, PAIR["baseline"], successful=False)
        self.assert_hold("unsuccessful")

    def test_expired_spent_request_still_holds_until_disposition(self):
        self.consume()
        with patch.object(store.time, "time", return_value=self.expiry + 100):
            self.assert_hold("consumed")
            self.new().baseline_restored(A, PAIR["baseline"], successful=False)
            self.assert_hold("unsuccessful")

    def test_concurrent_independent_connections_only_one_consumes(self):
        barrier = Barrier(2)
        results = []

        def worker(decision):
            barrier.wait(timeout=5)
            try:
                self.new().consume(decision, PAIR, self.expiry)
                results.append((decision, "consumed"))
            except store.Held:
                results.append((decision, "held"))

        threads = [Thread(target=worker, args=(identity,)) for identity in (A, B)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join(timeout=7)
            self.assertFalse(thread.is_alive())
        self.assertCountEqual([status for _, status in results], ["consumed", "held"])
        winner = next(identity for identity, status in results if status == "consumed")
        self.assertEqual(self.new().pending()["decision"], winner)
        self.assert_hold("consumed")

    def test_busy_ledger_never_becomes_empty_or_settled(self):
        self.consume()
        with closing(sqlite3.connect(self.path)) as db:
            db.execute("BEGIN IMMEDIATE")
            with self.assertRaises(store.Held):
                self.new().require_settled()
            db.rollback()
        self.assert_hold("consumed")

    def test_write_failure_before_and_after_commit(self):
        original = store._commit

        def uncertain(db):
            original(db)
            raise OSError("synthetic lost commit response")

        with patch.object(store, "_commit", side_effect=OSError("synthetic failure")):
            with self.assertRaises(store.Held):
                self.consume()
        self.new().require_settled()
        with patch.object(store, "_commit", uncertain):
            with self.assertRaises(store.Held):
                self.consume()
        self.assert_hold("consumed")
        with self.assertRaises(store.Held):
            self.consume()
        with patch.object(store, "_commit", side_effect=OSError("synthetic failure")):
            with self.assertRaises(store.Held):
                self.new().candidate_verified(A, PAIR["candidate"])
        self.assert_hold("consumed")
        self.new().candidate_verified(A, PAIR["candidate"])
        with patch.object(store, "_commit", uncertain):
            with self.assertRaises(store.Held):
                self.new().baseline_restored(A, PAIR["baseline"], successful=True)
        self.assert_hold("restored")

    def test_disposition_commit_failures_stay_held_until_explicit_reconciliation(self):
        self.consume()
        self.new().candidate_verified(A, PAIR["candidate"])
        self.new().baseline_restored(A, PAIR["baseline"], successful=True)
        original = store._commit

        def uncertain(db):
            original(db)
            raise OSError("synthetic lost commit response")

        with patch.object(store, "_commit", side_effect=OSError("synthetic failure")):
            with self.assertRaises(store.Held):
                self.new().dispose(A, PAIR, "restored", C)
        self.assert_hold("restored")
        self.assertIsNone(self.new().pending()["disposition"])
        with self.assertRaises(store.Held):
            self.new().reconcile_disposition(A, PAIR, "restored", C)

        with patch.object(store, "_commit", uncertain):
            with self.assertRaises(store.Held):
                self.new().dispose(A, PAIR, "restored", C)
        self.assert_hold("restored")
        self.assertEqual(self.new().pending()["disposition"], C)
        self.assertIsNone(self.new().pending()["reconciled_disposition"])

        wrong_pair = deepcopy(PAIR)
        wrong_pair["baseline"]["configuration_revision"] = "a" * 40
        wrong_pair["candidate"]["configuration_revision"] = "a" * 40
        for decision, pair, stage, disposition in (
            (B, PAIR, "restored", C), (A, wrong_pair, "restored", C),
            (A, PAIR, "unsuccessful", C), (A, PAIR, "restored", B),
        ):
            with self.assertRaises(store.Held):
                self.new().reconcile_disposition(decision, pair, stage, disposition)
        with self.assertRaises(store.Held):
            self.new().dispose(A, PAIR, "restored", B)

        with patch.object(store, "_commit", side_effect=OSError("synthetic failure")):
            with self.assertRaises(store.Held):
                self.new().reconcile_disposition(A, PAIR, "restored", C)
        self.assert_hold("restored")
        self.assertIsNone(self.new().pending()["reconciled_disposition"])
        with patch.object(store, "_commit", uncertain):
            # Fresh authoritative read confirms that this exact reconciliation committed.
            self.new().reconcile_disposition(A, PAIR, "restored", C)
        self.new().require_settled()
        self.assertEqual(self.new().record(A)["reconciled_disposition"], C)

    def test_lost_final_ack_and_unreadable_record_must_fail_closed(self):
        self.consume()
        self.new().baseline_restored(A, PAIR["baseline"], successful=False)
        self.new().dispose(A, PAIR, "unsuccessful", C)
        original = store._commit

        def uncertain(db):
            original(db)
            raise OSError("synthetic lost commit response")

        # The initial transaction reads successfully; only its subsequent
        # authoritative acknowledgement and the ordinary query are unavailable.
        ledger = self.new()
        with patch.object(store, "_commit", uncertain), patch.object(
            ledger, "record", side_effect=store.Held("synthetic unreadable acknowledgement")
        ):
            with self.assertRaises(store.Held):
                ledger.reconcile_disposition(A, PAIR, "unsuccessful", C)
        with patch.object(store.Ledger, "_read", side_effect=store.Held("synthetic unreadable record")):
            with self.assertRaises(store.Held):
                self.new().require_settled()
        # A later exact, durable read—not the lost response—is authoritative.
        self.assertEqual(self.new().record(A)["reconciled_disposition"], C)
        self.new().require_settled()

    def test_mismatched_reconciliation_marker_never_settles(self):
        self.consume()
        self.new().baseline_restored(A, PAIR["baseline"], successful=False)
        self.new().dispose(A, PAIR, "unsuccessful", C)
        with closing(sqlite3.connect(self.path)) as db, db:
            records = json.loads(db.execute("SELECT records FROM rehearsal").fetchone()[0])
            records[0]["reconciled_disposition"] = B
            db.execute("UPDATE rehearsal SET records = ?", (json.dumps(records),))
        with self.assertRaises(store.Held):
            self.new().require_settled()

    def test_process_exit_disposition_and_reconciliation_boundaries(self):
        self.consume()
        self.new().baseline_restored(A, PAIR["baseline"], successful=False)
        command = ("import os,sys,json,rehearsal_ledger as store; "
                   "original=store._commit\n"
                   "def die(db):\n"
                   "    if sys.argv[2]=='commit': original(db)\n"
                   "    os._exit(37)\n"
                   "store._commit=die\n"
                   "ledger=store.Ledger(sys.argv[1])\n"
                   "action=(ledger.dispose if sys.argv[3]=='dispose' else ledger.reconcile_disposition)\n"
                   "action(sys.argv[4], json.loads(sys.argv[5]), 'unsuccessful', sys.argv[6])")

        for action, mode, staged, reconciled in (
            ("dispose", "before", None, None),
            ("dispose", "commit", C, None),
            ("reconcile", "before", C, None),
            ("reconcile", "commit", C, C),
        ):
            result = subprocess.run([sys.executable, "-B", "-c", command, str(self.path),
                                     mode, action, A, json.dumps(PAIR), C],
                                    timeout=10, cwd=SOURCE, check=False)
            self.assertEqual(result.returncode, 37)
            record = self.new().record(A)
            self.assertEqual(record["disposition"], staged)
            self.assertEqual(record["reconciled_disposition"], reconciled)
            if reconciled is None:
                self.assert_hold("unsuccessful")
            else:
                self.new().require_settled()

    def test_real_process_exit_before_and_after_sqlite_commit(self):
        self.consume()
        command = ("import os,sys,json,rehearsal_ledger as store; "
                   "original=store._commit\n"
                   "def die(db):\n"
                   "    if sys.argv[2]=='commit': original(db)\n"
                   "    os._exit(37)\n"
                   "store._commit=die\n"
                   "store.Ledger(sys.argv[1]).candidate_verified(sys.argv[3], json.loads(sys.argv[4]))")
        for mode, stage in (("before", "consumed"), ("commit", "candidate-verified")):
            result = subprocess.run([sys.executable, "-B", "-c", command, str(self.path), mode, A,
                                     json.dumps(PAIR["candidate"])],
                                    timeout=10, cwd=SOURCE, check=False)
            self.assertEqual(result.returncode, 37)
            self.assert_hold(stage)
        self.new().baseline_restored(A, PAIR["baseline"], successful=False)
        self.assert_hold("unsuccessful")


if __name__ == "__main__":
    unittest.main()
