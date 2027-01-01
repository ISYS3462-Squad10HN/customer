"""Offline rehearsal trace model; intentionally not a live authorization path.

The model only assesses fixture records. It cannot start work, authenticate an
operator, consume real approval, write a journal or issue an acceptance receipt.
"""
from collections.abc import Mapping
from dataclasses import dataclass
from enum import Enum

from testing_rehearsal_observations import observation_issues


class Stage(Enum):
    INTENT_RECORDED = "intent-recorded"
    CANDIDATE_VERIFIED = "candidate-verified"
    BASELINE_VERIFIED = "baseline-verified"
    COMPLETION_RECORDED = "completion-recorded"


class Finding(Enum):
    NOT_REQUESTED = "not-requested"
    REFUSED = "refused"
    HOLD = "hold"
    CONSISTENT_FIXTURE = "consistent-fixture"


@dataclass(frozen=True)
class Pair:
    baseline: str
    candidate: str


@dataclass(frozen=True)
class FixtureDecision:
    pair: Pair
    approved: bool
    current: bool
    previously_consumed: bool = False  # Before this trace, not its recorded intent.


@dataclass(frozen=True)
class FixtureRecord:
    pair: Pair
    stage: Stage
    durable: bool = True
    verified: bool = True


def assess_trace(pair, decision, records, observations=None):
    """Classify an offline trace, with no transition or side effect.

    The booleans are synthetic assertions, not authentication or persistence.
    A consistent completed trace is not permission to start, resume or repeat
    work, and never represents an actual deployment or rollback receipt.
    """
    if not isinstance(pair, Pair) or not isinstance(records, (tuple, list)):
        return Finding.HOLD
    if decision is None:
        return Finding.HOLD if records else Finding.NOT_REQUESTED
    if (not isinstance(decision, FixtureDecision) or decision.pair != pair or
            decision.approved is not True or decision.current is not True or
            decision.previously_consumed is not False or pair.baseline == pair.candidate):
        return Finding.HOLD if records else Finding.REFUSED

    expected = tuple(Stage)
    if len(records) > len(expected):
        return Finding.HOLD
    for record, stage in zip(records, expected):
        if (not isinstance(record, FixtureRecord) or record.pair != pair or
                record.stage is not stage or record.durable is not True or
                record.verified is not True):
            return Finding.HOLD
    if len(records) != len(expected) or not isinstance(observations, Mapping):
        return Finding.HOLD
    if (observations.get("baseline_revision") != pair.baseline or
            observations.get("candidate_revision") != pair.candidate):
        return Finding.HOLD
    try:
        issues = observation_issues(**observations)
    except (TypeError, ValueError):
        return Finding.HOLD
    return Finding.HOLD if issues else Finding.CONSISTENT_FIXTURE
