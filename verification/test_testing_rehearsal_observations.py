#!/usr/bin/env python3
"""Fixture-only checks of image/revision observation consistency."""
import unittest

from testing_rehearsal_observations import observation_issues


BASE, CANDIDATE = "a" * 40, "b" * 40
OLD, NEW, OTHER = ("sha256:" + char * 64 for char in "abc")


class ObservationTests(unittest.TestCase):
    def setUp(self):
        baseline = {"first": OLD, "second": OTHER}
        candidate = {"first": NEW, "second": OTHER}
        self.data = dict(units=tuple(baseline), baseline_revision=BASE,
                         candidate_revision=CANDIDATE, baseline_images=baseline,
                         candidate_images=candidate, before_images=baseline.copy(),
                         observed_candidate_images=candidate.copy(),
                         restored_images=baseline.copy(), final_active_revision=BASE)

    def issues(self, **changes):
        return observation_issues(**(self.data | changes))

    def test_consistent_synthetic_observations_have_no_mismatch(self):
        self.assertEqual(self.issues(), ())

    def test_revision_pair_must_be_distinct_and_well_formed(self):
        for revision in (BASE, "b", None):
            with self.subTest(revision=revision):
                self.assertEqual(self.issues(candidate_revision=revision),
                                 ("invalid-revision-pair",))

    def test_complete_expected_scope_is_required(self):
        for units in ((), None, "first", ("first", "first"), (["first"],)):
            with self.subTest(units=units):
                self.assertEqual(self.issues(units=units), ("invalid-scope",))
        for images in ({}, {"first": NEW}, self.data["candidate_images"] | {"extra": NEW},
                       {"first": "unknown", "second": OTHER}, None):
            with self.subTest(images=images):
                self.assertEqual(self.issues(candidate_images=images),
                                 ("invalid-expected-image-scope",))

    def test_an_empty_or_image_identical_candidate_is_not_a_rehearsal(self):
        self.assertEqual(self.issues(candidate_images=self.data["baseline_images"]),
                         ("no-image-change",))

    def test_each_observation_requires_the_exact_complete_image_set(self):
        for field, reason in (("before_images", "baseline-image-mismatch"),
                              ("observed_candidate_images", "candidate-image-mismatch"),
                              ("restored_images", "restored-image-mismatch")):
            for observed in (None, {"first": OLD}, {"first": OTHER, "second": OTHER},
                             self.data[field] | {"extra": OLD}):
                with self.subTest(field=field, observed=observed):
                    self.assertEqual(self.issues(**{field: observed}), (reason,))

    def test_candidate_activation_is_not_a_rehearsal_observation(self):
        self.assertEqual(self.issues(final_active_revision=CANDIDATE),
                         ("active-checkpoint-mismatch",))

    def test_recovery_and_active_mismatches_are_not_hidden_by_a_healthy_candidate(self):
        self.assertEqual(self.issues(restored_images=self.data["candidate_images"],
                                     final_active_revision=CANDIDATE),
                         ("restored-image-mismatch", "active-checkpoint-mismatch"))


if __name__ == "__main__":
    unittest.main()
