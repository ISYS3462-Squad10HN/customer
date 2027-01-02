"""Offline rehearsal caller orchestration; no installed or runnable entry point.

The reviewed maintenance adapter must authenticate the existing operator
invocation, supply the fixed protected record locations, and implement the
Runtime contract under the existing deployment lock. Operator publication of
the records must also be serialized with that boundary; a fresh snapshot
comparison is additional protection, not proof of that serialization. This module does not
select an invocation, sign or obtain release material, start Docker, write an
active checkpoint, or commission a ledger. Ordinary intake must not import or
invoke it. The callbacks in this source candidate are tested synthetically;
actual operator, release and runtime verification are not established here.
"""
from copy import deepcopy
import json
import os
from pathlib import Path
import stat
import time
from typing import Protocol

import rehearsal_ledger as store


REGISTRY_CLIENTS = store.UNITS - {"service-registry", "web"}
MAX_RECORD_BYTES = 64 * 1024


class Runtime(Protocol):
    """Future independently reviewed adapter, with no implementation here.

    Every method is called under an existing exclusive deployment lock. The
    adapter must inspect signed material, protected configuration, settled
    active state and live evidence independently; it must never echo the
    request as evidence. Only the two workload methods may mutate runtime,
    and neither may publish or alter the active checkpoint/normal receipt.
    """

    def require_exclusive(self) -> None: ...

    def verified_pair(self) -> dict:
        """Verify original signed bytes, exact base, archives and configuration without mutation."""
        ...

    def active_checkpoint(self) -> dict:
        """Verify current signed active identity, complete metadata and installed configuration."""
        ...

    def healthy_runtime(self) -> dict:
        """Observe actual images/source/config/fixture; verify registry, health and dependent routes."""
        ...

    def replace_candidate(self, pair: dict, units: list[str]) -> None:
        """Use retained verified bytes and exact scope; never reread mutable material or commit the candidate."""
        ...

    def restore_baseline(self, pair: dict, units: list[str]) -> None:
        """Independently verify and restore only the recorded compatible baseline; reconcile idempotently."""
        ...


def _directory(info):
    store.need(stat.S_ISDIR(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
               "unprotected operator record directory")


def _file(info):
    store.need(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and info.st_nlink == 1 and
               stat.S_IMODE(info.st_mode) in (0o400, 0o440, 0o600, 0o640) and
               0 < info.st_size <= MAX_RECORD_BYTES, "unprotected operator record file")


def _fingerprint(info):
    return (info.st_dev, info.st_ino, info.st_uid, info.st_mode, info.st_nlink,
            info.st_size, info.st_mtime_ns, info.st_ctime_ns)


def _decode(raw):
    def nonfinite(_):
        raise store.Held("invalid operator record value")

    store.need(0 < len(raw) <= MAX_RECORD_BYTES, "invalid operator record size")
    try:
        value = json.loads(raw.decode("utf-8"), object_pairs_hook=store.unique_fields,
                           parse_constant=nonfinite)
    except (UnicodeError, ValueError, RecursionError) as error:
        raise store.Held("invalid operator record JSON") from error
    store.need(isinstance(value, dict), "invalid operator record format")
    return value


def read_protected_record(path):
    """Read one snapshot through a canonical root-controlled directory chain.

    No location is selected here. A future trusted adapter supplies its
    independently agreed fixed path, never a release-controlled argument.
    Reject symlinks, hardlinks, non-regular files and mutable/unbounded records.
    """
    path = Path(path)
    store.need(os.name == "posix" and os.open in os.supports_dir_fd and
               hasattr(os, "O_NOFOLLOW") and hasattr(os, "O_DIRECTORY") and
               path.is_absolute() and path.parts[0] == "/" and len(path.parts) > 1 and
               ".." not in path.parts, "operator record location is not supported")
    directory = file = confirmed = None
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_DIRECTORY | os.O_CLOEXEC
    try:
        directory = os.open("/", flags)
        _directory(os.fstat(directory))
        for component in path.parts[1:-1]:
            child = os.open(component, flags, dir_fd=directory)
            os.close(directory)
            directory = child
            _directory(os.fstat(directory))
        file = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC,
                       dir_fd=directory)
        before = os.fstat(file)
        _file(before)
        with os.fdopen(file, "rb", closefd=False) as stream:
            raw = stream.read(MAX_RECORD_BYTES + 1)
        after = os.fstat(file)
        _file(after)
        # Confirm the fixed directory entry still names the same snapshot,
        # including an atomic operator replacement rather than an in-place edit.
        confirmed = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC,
                            dir_fd=directory)
        current = os.fstat(confirmed)
        _file(current)
        store.need(_fingerprint(before) == _fingerprint(after) == _fingerprint(current) and
                   len(raw) == before.st_size, "operator record changed during read")
        return _decode(raw)
    except OSError as error:
        raise store.Held("protected operator record unavailable") from error
    finally:
        if confirmed is not None:
            os.close(confirmed)
        if file is not None:
            os.close(file)
        if directory is not None:
            os.close(directory)


def _require_inherited_descriptor(named, opened, flags):
    _file(named)
    _file(opened)
    store.need(stat.S_IMODE(named.st_mode) in (0o400, 0o600) and
               _fingerprint(named) == _fingerprint(opened) and
               (flags & os.O_ACCMODE) == os.O_RDONLY,
               "operator descriptor does not bind the root-only record")


def read_inherited_record(path):
    """Proposed existing-admin handoff: FD 3 for the fixed root-only record.

    The administrator opens the existing protected record before dropping to
    the existing deployment identity. Neither the descriptor number nor the
    file path comes from ordinary transport or a command-line argument.
    """
    path = Path(path)
    store.need(os.name == "posix" and path.is_absolute(), "invalid protected operator descriptor location")
    import fcntl
    try:
        store.need(path.resolve(strict=True) == path, "invalid protected operator descriptor location")
        for parent in (path.parent, *path.parent.parents):
            _directory(parent.lstat())
        named = path.lstat()
        opened = os.fstat(3)
        _require_inherited_descriptor(named, opened, fcntl.fcntl(3, fcntl.F_GETFL))
        os.set_inheritable(3, False)
        os.lseek(3, 0, os.SEEK_SET)
        with os.fdopen(os.dup(3), "rb") as stream:
            raw = stream.read(MAX_RECORD_BYTES + 1)
        store.need(_fingerprint(opened) == _fingerprint(os.fstat(3)) == _fingerprint(path.lstat()) and
                   len(raw) == opened.st_size, "operator descriptor changed during read")
        return _decode(raw)
    except OSError as error:
        raise store.Held("protected operator descriptor unavailable") from error


class InheritedRecords:
    """Only local maintenance may select this reader; ordinary intake never does."""

    def __init__(self, operation, request_path, disposition_path):
        store.need(operation in ("begin", "recover", "dispose") and request_path != disposition_path,
                   "invalid operator record selection")
        self._operation = operation
        self._request_path = request_path
        self._disposition_path = disposition_path

    def request(self):
        store.need(self._operation in ("begin", "recover"), "request not selected by operator")
        return read_inherited_record(self._request_path)

    def disposition(self):
        store.need(self._operation == "dispose", "disposition not selected by operator")
        return read_inherited_record(self._disposition_path)


class ProtectedRecords:
    """Only an authenticated future adapter may bind these fixed locations."""

    def __init__(self, request_path, disposition_path):
        self._request_path = Path(request_path)
        self._disposition_path = Path(disposition_path)
        store.need(self._request_path != self._disposition_path and
                   self._request_path.is_absolute() and self._disposition_path.is_absolute(),
                   "distinct fixed operator record paths required")

    def request(self):
        return read_protected_record(self._request_path)

    def disposition(self):
        return read_protected_record(self._disposition_path)


def _scope(pair):
    units = store.replacements(pair)
    baseline, candidate = pair["baseline"], pair["candidate"]
    changed = {unit for unit in store.UNITS if baseline["images"][unit] != candidate["images"][unit]}
    store.need(REGISTRY_CLIENTS <= changed and baseline["fixture"] == candidate["fixture"],
               "replacement rehearsal requires seven changed registry-client images and the same fixture profile")
    return units


def _request(value, *, fresh=True):
    store.need(isinstance(value, dict) and set(value) ==
               {"decision", "pair", "replacement_units", "expires_at", "rollback_compatible"} and
               value["rollback_compatible"] is True and
               store.valid_id(value["decision"]) and type(value["expires_at"]) is int and
               0 < value["expires_at"] and (not fresh or int(time.time()) < value["expires_at"]),
               "invalid or expired operator request")
    store.need(value["replacement_units"] == _scope(value["pair"]), "operator replacement scope mismatch")
    return deepcopy(value)


def _disposition(value):
    store.need(isinstance(value, dict) and set(value) ==
               {"decision", "pair", "terminal", "disposition", "restored_baseline"} and
               store.valid_id(value["decision"]) and store.valid_id(value["disposition"]) and
               isinstance(value["terminal"], str) and value["terminal"] in store.TERMINAL,
               "invalid operator disposition")
    _scope(value["pair"])
    _expect(value["restored_baseline"], value["pair"]["baseline"], "disposition baseline mismatch")
    return deepcopy(value)


def _expect(observed, expected, message):
    store.checkpoint(observed)
    store.need(observed == expected, message)
    return observed


class Caller:
    """Orchestrate only an authenticated, locked future operator invocation.

    No public or ordinary entry point constructs this class. The existing
    ledger owns durable state; the future adapter owns invocation authority,
    protected locations, signed/runtime verification and the outer lock.
    """

    def __init__(self, ledger: store.Ledger, runtime: Runtime, records: ProtectedRecords):
        self._ledger = ledger
        self._runtime = runtime
        self._records = records

    def _pending(self, decision=None, pair=None, stage=None):
        self._runtime.require_exclusive()
        record = self._ledger.pending()
        store.need(record is not None and (decision is None or decision == record["decision"]) and
                   (pair is None or pair == record["pair"]) and (stage is None or stage == record["stage"]),
                   "rehearsal hold does not match durable intent")
        store.need(record["replacement_units"] == _scope(record["pair"]), "durable replacement scope mismatch")
        return record

    def _active(self, pair):
        self._runtime.require_exclusive()
        return _expect(self._runtime.active_checkpoint(), pair["baseline"], "active baseline changed")

    def _healthy(self, expected):
        self._runtime.require_exclusive()
        return _expect(self._runtime.healthy_runtime(), expected, "verified runtime does not match rehearsal identity")

    def _mark_failure(self, decision, pair):
        record = self._pending(decision, pair)
        if record["stage"] in store.TERMINAL:
            return record  # Never rewrite a durable terminal after an ambiguous response.
        if record["stage"] != "failed":
            self._ledger.note_failure(decision)
        return self._pending(decision, pair, "failed")

    def _restore(self, record, *, successful):
        decision, pair = record["decision"], record["pair"]
        required = "candidate-verified" if successful else "failed"
        record = self._pending(decision, pair, required)
        self._active(pair)
        self._runtime.restore_baseline(deepcopy(pair), record["replacement_units"].copy())
        self._active(pair)
        observed = self._healthy(pair["baseline"])
        self._ledger.baseline_restored(decision, observed, successful=successful)
        return self._pending(decision, pair, "restored" if successful else "unsuccessful")

    def begin(self):
        self._runtime.require_exclusive()
        self._ledger.require_settled()
        request = _request(self._records.request())
        decision, pair = request["decision"], request["pair"]
        observed_pair = self._runtime.verified_pair()
        _scope(observed_pair)
        store.need(observed_pair == pair, "operator signed pair does not match verified material")
        self._active(pair)
        self._healthy(pair["baseline"])
        store.need(_request(self._records.request()) == request, "operator request changed before consumption")
        # The ledger must authoritatively confirm consumption before the first
        # workload mutation (including candidate image import by the adapter).
        self._ledger.consume(decision, pair, request["expires_at"])
        record = self._pending(decision, pair, "consumed")
        try:
            self._active(pair)
            self._runtime.replace_candidate(deepcopy(pair), record["replacement_units"].copy())
            self._active(pair)
            observed = self._healthy(pair["candidate"])
            self._ledger.candidate_verified(decision, observed)
            record = self._pending(decision, pair, "candidate-verified")
        except Exception:
            # Never restart a candidate. An ordinary error may attempt the
            # exact baseline recovery; uncertainty/failed recovery stays held.
            try:
                failed = self._mark_failure(decision, pair)
                if failed["stage"] not in store.TERMINAL:
                    self._restore(failed, successful=False)
            except Exception:
                raise store.Held("rehearsal failed; operator recovery remains held") from None
            raise store.Held("rehearsal unsuccessful; operator disposition required") from None
        try:
            return self._restore(record, successful=True)
        except Exception:
            # No second replacement or automatic retry of failed restoration.
            # A committed terminal is preserved, even if its reply was lost.
            try:
                self._mark_failure(decision, pair)
            except Exception:
                pass  # A storage error cannot authorize ordinary intake.
            raise store.Held("rehearsal recovery uncertain; operator reconciliation required") from None

    def recover(self):
        """Explicit operator recovery only; no request reread or candidate replay."""
        record = self._pending()
        decision, pair = record["decision"], record["pair"]
        if record["stage"] in store.TERMINAL:
            self._active(pair)
            self._healthy(pair["baseline"])
            return record  # Still held for disposition; no workload change.
        failed = self._mark_failure(decision, pair)
        return self._restore(failed, successful=False)

    def dispose(self):
        """Explicit operator disposition only; never an ordinary receipt or apply."""
        record = self._pending()
        value = _disposition(self._records.disposition())
        decision, pair, terminal, disposition = (value[k] for k in
                                                 ("decision", "pair", "terminal", "disposition"))
        store.need((decision, pair, terminal) == (record["decision"], record["pair"], record["stage"]),
                   "operator disposition does not match durable terminal")
        self._active(pair)
        self._healthy(pair["baseline"])
        store.need(_disposition(self._records.disposition()) == value, "operator disposition changed before staging")
        if record["disposition"] is None:
            self._ledger.dispose(decision, pair, terminal, disposition)
            record = self._pending(decision, pair, terminal)
        store.need(record["disposition"] == disposition, "operator disposition does not match staged marker")
        store.need(_disposition(self._records.disposition()) == value, "operator disposition changed before reconciliation")
        self._ledger.reconcile_disposition(decision, pair, terminal, disposition)
        self._runtime.require_exclusive()
        reconciled = self._ledger.record(decision)
        store.need(reconciled is not None and reconciled["pair"] == pair and reconciled["stage"] == terminal and
                   reconciled["disposition"] == disposition and reconciled["reconciled_disposition"] == disposition,
                   "operator disposition was not durably reconciled")
        self._ledger.require_settled()
        return reconciled
