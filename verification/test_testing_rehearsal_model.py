#!/usr/bin/env python3
"""Offline state/transaction scenarios; no real authorization or actions."""
from dataclasses import replace
import unittest

from testing_rehearsal_model import (Finding, FixtureDecision, FixtureRecord,
                                     Pair, Stage, assess_trace)


BASE, NEXT, LATER = (char * 40 for char in "abc")
OLD, NEW = ("sha256:" + char * 64 for char in "ab")


class TraceTests(unittest.TestCase):
    def setUp(self):
        self.pair = Pair(BASE, NEXT)
        self.decision = FixtureDecision(self.pair, approved=True, current=True)
        self.records = tuple(FixtureRecord(self.pair, stage) for stage in Stage)
        self.observations = dict(units=("fixture",), baseline_revision=BASE,
                                 candidate_revision=NEXT, baseline_images={"fixture": OLD},
                                 candidate_images={"fixture": NEW}, before_images={"fixture": OLD},
                                 observed_candidate_images={"fixture": NEW},
                                 restored_images={"fixture": OLD}, final_active_revision=BASE)

    def result(self, decision=None, records=None, observations=None, pair=None):
        return assess_trace(pair or self.pair, decision, records or (), observations)

    def test_no_decision_is_not_a_rehearsal(self):
        self.assertEqual(self.result(), Finding.NOT_REQUESTED)
        self.assertEqual(self.result(records=self.records), Finding.HOLD)

    def test_refused_expired_mismatched_and_used_decisions(self):
        for decision in (replace(self.decision, approved=False),
                         replace(self.decision, current=False),
                         replace(self.decision, previously_consumed=True),
                         replace(self.decision, pair=Pair(BASE, LATER))):
            with self.subTest(decision=decision):
                self.assertEqual(self.result(decision), Finding.REFUSED)
                self.assertEqual(self.result(decision, self.records), Finding.HOLD)

    def test_same_decision_cannot_describe_a_new_candidate(self):
        self.assertEqual(self.result(self.decision, pair=Pair(BASE, LATER)), Finding.REFUSED)
        self.assertEqual(self.result(self.decision, self.records, pair=Pair(BASE, LATER)), Finding.HOLD)

    def test_a_durable_prefix_without_completion_remains_held_after_restart(self):
        for length in range(len(self.records)):
            with self.subTest(interrupted_after=length):
                persisted = self.records[:length]
                self.assertEqual(self.result(self.decision, persisted, self.observations), Finding.HOLD)

    def test_failure_to_record_any_stage_remains_held(self):
        for index, record in enumerate(self.records):
            with self.subTest(stage=record.stage):
                records = self.records[:index] + (replace(record, durable=False),)
                self.assertEqual(self.result(self.decision, records, self.observations), Finding.HOLD)
                full = records + self.records[index + 1:]
                self.assertEqual(self.result(self.decision, full, self.observations), Finding.HOLD)

    def test_unverified_candidate_or_recovery_never_completes(self):
        for index in (1, 2):
            records = list(self.records)
            records[index] = replace(records[index], verified=False)
            self.assertEqual(self.result(self.decision, records, self.observations), Finding.HOLD)

    def test_duplicate_out_of_order_and_other_pair_records_are_held(self):
        traces = (self.records + self.records, self.records[::-1],
                  (replace(self.records[0], pair=Pair(BASE, LATER)),) + self.records[1:])
        for records in traces:
            self.assertEqual(self.result(self.decision, records, self.observations), Finding.HOLD)

    def test_terminal_requires_exact_observations_and_unchanged_active_checkpoint(self):
        for changes in ({"candidate_revision": LATER}, {"restored_images": {"fixture": NEW}},
                        {"final_active_revision": NEXT}, {"candidate_images": {"fixture": OLD}}):
            self.assertEqual(self.result(self.decision, self.records, self.observations | changes), Finding.HOLD)
        self.assertEqual(self.result(self.decision, self.records), Finding.HOLD)

    def test_malformed_fixture_records_cannot_support_a_terminal(self):
        for observations in (None, {}, {"baseline_revision": BASE, "candidate_revision": NEXT},
                             self.observations | {"unknown": True}):
            self.assertEqual(self.result(self.decision, self.records, observations), Finding.HOLD)
        malformed = replace(self.decision, approved="true")
        self.assertEqual(self.result(malformed), Finding.REFUSED)
        records = (replace(self.records[0], durable="true"),) + self.records[1:]
        self.assertEqual(self.result(self.decision, records, self.observations), Finding.HOLD)

    def test_complete_synthetic_trace_is_consistent_but_not_an_authorization(self):
        self.assertEqual(self.result(self.decision, self.records, self.observations), Finding.CONSISTENT_FIXTURE)
        used = replace(self.decision, previously_consumed=True)
        self.assertEqual(self.result(used), Finding.REFUSED)
        self.assertEqual(self.result(used, self.records, self.observations), Finding.HOLD)


if __name__ == "__main__":
    unittest.main()
