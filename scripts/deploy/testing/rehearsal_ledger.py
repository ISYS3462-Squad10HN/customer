"""Durable rehearsal record storage, with no operational caller.

This stores facts supplied by a future reviewed, authenticated Testing caller.
It neither authenticates an operator nor verifies a release or health, and
cannot start, restore, activate, sign, authorize or report a deployment.
"""
from contextlib import closing, contextmanager
from copy import deepcopy
import json
from pathlib import Path
import re
import sqlite3
import time
from uuid import UUID


UNITS = frozenset(("identity-service", "discovery-service", "commerce-service",
                   "event-service", "notification-service", "review-service",
                   "service-registry", "api-gateway", "web"))
TARGET_INTENT = "roomscanner-main-testing"
REV = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"[0-9a-f]{64}")
IMAGE = re.compile(r"sha256:[0-9a-f]{64}")
PENDING = {"consumed", "candidate-verified", "failed"}
TERMINAL = {"restored", "unsuccessful"}
SCHEMA = ("CREATE TABLE rehearsal (id INTEGER PRIMARY KEY CHECK (id = 1), "
          "schema INTEGER NOT NULL CHECK (schema = 1), records TEXT NOT NULL)")


class Held(RuntimeError):
    """No authority to proceed from this record (including unreadable storage)."""


def need(condition, reason):
    if not condition:
        raise Held(reason)


def valid_id(value):
    try:
        return isinstance(value, str) and str(UUID(value)) == value
    except ValueError:
        return False


def valid_text(pattern, value):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def checkpoint(value):
    need(isinstance(value, dict) and set(value) == {
        "revision", "manifest_sha256", "configuration_revision", "images", "source_revisions", "fixture"
    }, "invalid rehearsal checkpoint")
    need(valid_text(REV, value["revision"]) and
         valid_text(DIGEST, value["manifest_sha256"]) and
         valid_text(REV, value["configuration_revision"]) and
         isinstance(value["images"], dict) and set(value["images"]) == UNITS and
         all(valid_text(IMAGE, image) for image in value["images"].values()) and
         isinstance(value["source_revisions"], dict) and set(value["source_revisions"]) == UNITS and
         all(valid_text(REV, revision) for revision in value["source_revisions"].values()) and
         type(value["fixture"]) is bool, "invalid rehearsal checkpoint identity")


def replacements(pair):
    need(isinstance(pair, dict) and set(pair) == {"target", "baseline", "candidate"} and
         pair["target"] == TARGET_INTENT,
         "invalid rehearsal pair")
    baseline, candidate = pair["baseline"], pair["candidate"]
    checkpoint(baseline)
    checkpoint(candidate)
    # This rehearsal only replaces images under one unchanged configuration.
    need(baseline["configuration_revision"] == candidate["configuration_revision"],
         "configuration-changing rehearsal pair is unsupported")
    changed = {unit for unit in UNITS if baseline["images"][unit] != candidate["images"][unit]}
    need(baseline["revision"] != candidate["revision"] and
         baseline["manifest_sha256"] != candidate["manifest_sha256"] and changed,
         "rehearsal requires distinct image-changing revisions")
    need(all(baseline["source_revisions"][unit] == candidate["source_revisions"][unit]
             for unit in UNITS - changed), "unchanged image has inconsistent source revision")
    if baseline["fixture"] != candidate["fixture"]:
        changed.update(("discovery-service", "api-gateway"))
    return sorted(changed)


def mutation_units(record):
    units = set(record["replacement_units"])
    pair = record["pair"]
    if pair["baseline"]["fixture"] and pair["candidate"]["fixture"] and "discovery-service" in units:
        units.add("provider-fixture")
    return units


def valid_record(record):
    fields = {"decision", "pair", "replacement_units", "consumed_at", "expires_at",
              "stage", "disposition", "reconciled_disposition"}
    # Previously written records remain readable, but absence of the optional
    # progress field confers no stopped-container restoration authority.
    need(isinstance(record, dict) and set(record) in (fields, fields | {"pending_mutations"}),
         "invalid rehearsal record")
    need(valid_id(record["decision"]) and record["replacement_units"] == replacements(record["pair"]),
         "invalid rehearsal record identity")
    need(type(record["consumed_at"]) is int and type(record["expires_at"]) is int and
         0 < record["consumed_at"] < record["expires_at"], "invalid rehearsal lifetime")
    stage, disposition = record["stage"], record["disposition"]
    need(isinstance(stage, str) and stage in PENDING | TERMINAL, "invalid rehearsal stage")
    mutations = record.get("pending_mutations", {})
    permitted_directions = ({"candidate"} if stage == "consumed" else
                            {"baseline"} if stage == "candidate-verified" else
                            {"candidate", "baseline"} if stage == "failed" else set())
    need(isinstance(mutations, dict) and set(mutations) <= mutation_units(record) and
         all(isinstance(direction, str) and direction in permitted_directions for direction in mutations.values()),
         "invalid rehearsal per-unit mutation record")
    need(disposition is None or (stage in TERMINAL and valid_id(disposition)),
         "invalid rehearsal disposition")
    reconciled = record["reconciled_disposition"]
    need(reconciled is None or (disposition is not None and reconciled == disposition),
         "invalid reconciled rehearsal disposition")


def validate(records):
    need(isinstance(records, list), "invalid rehearsal records")
    identities = set()
    for record in records:
        valid_record(record)
        for identity in (record["decision"], record["disposition"]):
            if identity is not None:
                need(identity not in identities, "reused rehearsal identity")
                identities.add(identity)
    need(all(record["reconciled_disposition"] is not None for record in records[:-1]),
         "rehearsal history overtook an open record")


def unique_fields(items):
    result = {}
    for key, value in items:
        need(key not in result, "duplicate rehearsal record field")
        result[key] = value
    return result


def _commit(connection):
    connection.execute("COMMIT")


class Ledger:
    """Existing private storage only; the deployment lock remains an outer requirement.

    SQLite serializes independent writers to this one ledger. It is not the lock
    for any container or deployment operation. A missing or invalid file is a
    hold, never treated as an initialized empty ledger. No path is implicit.
    """

    def __init__(self, path):
        self.path = Path(path).absolute()

    @classmethod
    def commission_empty(cls, path):
        """Explicit initialization only, never recovery of an existing/absent record.

        A future authorized operator must establish first installation outside
        this class. Ordinary entry points must never call this method.
        """
        ledger = cls(path)
        with ledger.path.open("xb"):
            pass
        with ledger._transaction() as db:
            db.execute(SCHEMA)
            db.execute("INSERT INTO rehearsal VALUES (1, 1, '[]')")
        return ledger

    @contextmanager
    def _transaction(self, *, read_only=False):
        try:
            need(self.path.is_file() and not self.path.is_symlink(), "rehearsal ledger unavailable")
            uri = self.path.as_uri() + "?mode=rw"
            with closing(sqlite3.connect(uri, uri=True, isolation_level=None, timeout=2)) as db:
                need(db.execute("PRAGMA journal_mode").fetchone() == ("delete",),
                     "unexpected rehearsal journal mode")
                db.execute("PRAGMA trusted_schema=OFF")
                db.execute("PRAGMA synchronous=EXTRA")
                need(db.execute("PRAGMA synchronous").fetchone() == (3,), "durable mode unavailable")
                db.execute("BEGIN IMMEDIATE")
                try:
                    yield db
                    if read_only:
                        db.execute("ROLLBACK")  # Read the durable record, never publish another write.
                    else:
                        _commit(db)
                except BaseException:
                    if db.in_transaction:
                        db.execute("ROLLBACK")
                    raise
        except (OSError, sqlite3.Error, ValueError) as error:
            raise Held("rehearsal record not durably available") from error

    @staticmethod
    def _read(db):
        need(db.execute("PRAGMA quick_check").fetchall() == [("ok",)], "invalid rehearsal ledger")
        schema = db.execute("SELECT type, name, sql FROM sqlite_schema").fetchall()
        need(schema == [("table", "rehearsal", SCHEMA)], "unexpected rehearsal ledger schema")
        rows = db.execute("SELECT id, schema, records FROM rehearsal").fetchall()
        need(len(rows) == 1 and rows[0][:2] == (1, 1) and isinstance(rows[0][2], str),
             "invalid rehearsal ledger format")
        records = json.loads(rows[0][2], object_pairs_hook=unique_fields)
        validate(records)
        return records

    @staticmethod
    def _write(db, records):
        validate(records)
        need(db.execute("UPDATE rehearsal SET records = ? WHERE id = 1",
                        (json.dumps(records, sort_keys=True, allow_nan=False),)).rowcount == 1,
             "rehearsal record not written")

    def _mutate(self, update):
        with self._transaction() as db:
            records = self._read(db)
            update(records)
            self._write(db, records)

    @staticmethod
    def _held_record(records):
        return next((record for record in records if record["reconciled_disposition"] is None), None)

    def pending(self):
        """An open record pins both snapshots until its disposition is reconciled."""
        with self._transaction(read_only=True) as db:
            return self._held_record(self._read(db))

    def record(self, decision):
        """Return retained evidence metadata for an exact decision, not a receipt."""
        need(valid_id(decision), "invalid rehearsal decision")
        with self._transaction(read_only=True) as db:
            return next((item for item in self._read(db) if item["decision"] == decision), None)

    def require_settled(self):
        """An ordinary caller must freshly validate durable reconciliation under its outer lock."""
        need(self.pending() is None, "unresolved rehearsal; ordinary operation held")

    def consume(self, decision, pair, expires_at):
        """Store already-authorized, already-verified intent before any state change."""
        pair = deepcopy(pair)
        changed = replacements(pair)

        def add(records):
            need(self._held_record(records) is None, "another rehearsal is held")
            records.append({"decision": decision, "pair": pair, "replacement_units": changed,
                            "consumed_at": int(time.time()), "expires_at": expires_at,
                            "stage": "consumed", "disposition": None, "reconciled_disposition": None,
                            "pending_mutations": {}})

        self._mutate(add)

    def _transition(self, decision, update):
        def change(records):
            record = self._held_record(records)
            need(record is not None and record["decision"] == decision, "wrong rehearsal decision")
            update(record)
        self._mutate(change)

    def begin_mutation(self, decision, pair, unit, direction):
        """Persist the exact scoped unit immediately before its existing Compose update."""
        def change(record):
            permitted = ((direction == "candidate" and record["stage"] == "consumed") or
                         (direction == "baseline" and record["stage"] in ("candidate-verified", "failed")))
            need(record["pair"] == pair and permitted and unit in mutation_units(record),
                 "unmatched rehearsal mutation intent")
            mutations = record.setdefault("pending_mutations", {})
            need(direction == "baseline" or unit not in mutations, "candidate mutation cannot be repeated")
            mutations[unit] = direction
        self._transition(decision, change)

    def finish_mutation(self, decision, pair, unit, direction):
        """Clear only the explicitly matched unit after its Compose update returns."""
        def change(record):
            permitted = ((direction == "candidate" and record["stage"] == "consumed") or
                         (direction == "baseline" and record["stage"] in ("candidate-verified", "failed")))
            mutations = record.get("pending_mutations", {})
            need(record["pair"] == pair and permitted and mutations.get(unit) == direction,
                 "unmatched rehearsal mutation completion")
            del mutations[unit]
        self._transition(decision, change)

    def candidate_verified(self, decision, observed):
        def change(record):
            checkpoint(observed)
            need(record["stage"] == "consumed" and observed == record["pair"]["candidate"] and
                 not record.get("pending_mutations"), "candidate verification not matched")
            record["stage"] = "candidate-verified"
        self._transition(decision, change)

    def note_failure(self, decision):
        def change(record):
            need(record["stage"] in PENDING, "terminal rehearsal cannot change")
            record["stage"] = "failed"
        self._transition(decision, change)

    def baseline_restored(self, decision, observed, *, successful):
        """Record a caller-verified recovery; never infer success from restoration alone."""
        def change(record):
            checkpoint(observed)
            need(type(successful) is bool and record["stage"] in PENDING and
                 observed == record["pair"]["baseline"], "baseline recovery not matched")
            need(not successful or record["stage"] == "candidate-verified",
                 "candidate success was not durably recorded")
            # A complete freshly verified baseline settles leftover ambiguous
            # per-unit responses, not the separate operator disposition.
            if "pending_mutations" in record:
                record["pending_mutations"] = {}
            record["stage"] = "restored" if successful else "unsuccessful"
        self._transition(decision, change)

    @staticmethod
    def _matches_disposition(record, pair, terminal, disposition):
        replacements(pair)
        return (record is not None and pair == record["pair"] and
                isinstance(terminal, str) and terminal in TERMINAL and
                record["stage"] == terminal and valid_id(disposition))

    def dispose(self, decision, pair, terminal, disposition):
        """Stage an independently authorized disposition without releasing the hold."""
        def change(record):
            need(self._matches_disposition(record, pair, terminal, disposition) and
                 record["disposition"] is None, "unmatched or already recorded rehearsal disposition")
            record["disposition"] = disposition
        self._transition(decision, change)

    def reconcile_disposition(self, decision, pair, terminal, disposition):
        """Close only after explicitly matching the exact durable staged disposition.

        The committed reconciliation marker is the closure point, not a process
        return. A lost commit response is resolved only by a fresh authoritative
        read of that exact marker. No caller should proceed on an error or assume
        authorization; the existing operator and deployment locks are required.
        Even a confirmed reconciliation does not establish that no newer hold
        exists: ordinary callers must check require_settled separately.
        """
        def matches(record):
            return (self._matches_disposition(record, pair, terminal, disposition) and
                    record["disposition"] == disposition)

        def change(record):
            need(matches(record), "unmatched staged rehearsal disposition")
            record["reconciled_disposition"] = disposition

        try:
            self._transition(decision, change)
        except Held:
            # The transaction may have committed before its response was lost.
            # A new connection must confirm the precise reconciled record.
            record = self.record(decision)
            if not (matches(record) and record["reconciled_disposition"] == disposition):
                raise
