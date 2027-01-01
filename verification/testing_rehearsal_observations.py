"""Pure comparison of synthetic rehearsal observations, not deployment authority.

No filesystem, process, network, signature, authorization or health checks are
performed here. The trusted release and recovery checks remain separate.
"""
import re
from collections.abc import Mapping


_REVISION = re.compile(r"[0-9a-f]{40}\Z")
_IMAGE = re.compile(r"sha256:[0-9a-f]{64}\Z")


def observation_issues(*, units, baseline_revision, candidate_revision,
                       baseline_images, candidate_images, before_images,
                       observed_candidate_images, restored_images,
                       final_active_revision):
    """Return only consistency errors for already-supplied observation data.

    `units` is the complete expected application scope, supplied by the caller.
    Empty errors do not prove the source, health, authorization, durability or
    actual execution of these observations, nor permit a deployment/rehearsal.
    No action or durable receipt is produced.
    """
    if (not isinstance(units, (tuple, list, set, frozenset)) or not units or
            any(not isinstance(unit, str) or not unit for unit in units) or
            len(set(units)) != len(units)):
        return ("invalid-scope",)
    units = frozenset(units)

    def valid_revision(value):
        return isinstance(value, str) and _REVISION.fullmatch(value) is not None

    def valid_images(images):
        return (isinstance(images, Mapping) and set(images) == units and
                all(isinstance(value, str) and _IMAGE.fullmatch(value)
                    for value in images.values()))

    if (not all(valid_revision(value) for value in
                (baseline_revision, candidate_revision)) or
            baseline_revision == candidate_revision):
        return ("invalid-revision-pair",)
    if not valid_images(baseline_images) or not valid_images(candidate_images):
        return ("invalid-expected-image-scope",)
    if baseline_images == candidate_images:
        return ("no-image-change",)

    issues = []
    for reason, observed, expected in (
            ("baseline-image-mismatch", before_images, baseline_images),
            ("candidate-image-mismatch", observed_candidate_images, candidate_images),
            ("restored-image-mismatch", restored_images, baseline_images),
    ):
        if not valid_images(observed) or observed != expected:
            issues.append(reason)
    if final_active_revision != baseline_revision:
        issues.append("active-checkpoint-mismatch")
    return tuple(issues)
