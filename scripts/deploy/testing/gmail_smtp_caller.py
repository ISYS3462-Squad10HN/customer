"""Protected Testing Gmail configuration transaction, independent of image delivery.

Only an existing local operator boundary may select a request. The request is
kept outside the deployment state and never deleted by this caller; ordinary
intake holds while it exists or a configuration transition is unresolved.
"""
from copy import deepcopy
import json
import os
from pathlib import Path
import re
import stat

import rehearsal_caller
from rehearsal_ledger import unique_fields

STATE = "gmail-smtp-config.json"
REQUEST = "gmail-smtp-config-request.json"
MODES = ("ordinary", "disabled", "enabled")
TRANSITIONS = {("ordinary", "disabled"), ("disabled", "ordinary"),
               ("disabled", "enabled"), ("enabled", "disabled")}
REV = re.compile(r"[0-9a-f]{40}\Z")
DIGEST = re.compile(r"[0-9a-f]{64}\Z")


def need(ok, message):
    if not ok:
        raise RuntimeError(message)


def request_record(value):
    need(isinstance(value, dict) and set(value) == {"revision", "checkpoint", "from", "to", "before", "after"},
         "invalid Gmail operator selection")
    need(all(isinstance(value[key], str) for key in value) and
         REV.fullmatch(value["revision"]) and DIGEST.fullmatch(value["checkpoint"]) and
         DIGEST.fullmatch(value["before"]) and
         DIGEST.fullmatch(value["after"]) and value["before"] != value["after"] and
         (value["from"], value["to"]) in TRANSITIONS, "invalid Gmail configuration pair")
    return value


def settled(request, mode):
    need(mode in (request["from"], request["to"]), "invalid Gmail settled mode")
    return {"phase": "settled", "mode": mode,
            "configuration": request["before" if mode == request["from"] else "after"],
            "request": request}


def validate_state(value):
    if value == {"phase": "initial"}:
        return value
    need(isinstance(value, dict) and set(value) in (
        {"phase", "request", "prior", "started"}, {"phase", "mode", "configuration", "request"}),
        "invalid private Gmail configuration state")
    request = request_record(value["request"])
    if value["phase"] == "pending":
        need(set(value) == {"phase", "request", "prior", "started"} and type(value["started"]) is bool,
             "invalid pending Gmail transition")
        prior = value["prior"]
        if prior is None:
            need(request["from"] == "ordinary", "missing prior Gmail configuration state")
        else:
            need(isinstance(prior, dict) and prior.get("phase") == "settled" and
                 validate_state(prior) == prior and prior["mode"] == request["from"] and
                 prior["configuration"] == request["before"], "Gmail pending prior does not match selection")
    else:
        need(value["phase"] == "settled" and value == settled(request, value.get("mode")),
             "invalid settled Gmail configuration")
    return value


class Enrollment:
    """Fixed root operator record, private state and the existing deployment lock."""

    def __init__(self, target, state_dir, config_root, api):
        self.api = api
        self.path = state_dir / STATE
        self.request_path = config_root / REQUEST
        self.enabled = "gmail_smtp" in target
        self.approved = target.get("gmail_smtp")
        if not self.enabled:
            need(not api.path_present(self.path) and not api.path_present(self.request_path),
                 "Gmail enrollment missing; protected state retained")
        else:
            # The reviewed fixed bridge values are supplied by the target owner.
            # The source render validator independently checks their exact shape.
            need(isinstance(self.approved, dict) and set(self.approved) == {"subnet", "identity", "adapter"} and
                 all(isinstance(value, str) for value in self.approved.values()),
                 "invalid protected Gmail enrollment")

    def read(self):
        if not self.api.path_present(self.path):
            need(not self.enabled, "enrolled Gmail configuration state is missing")
            return None
        self.api.secure(self.path, os.geteuid())
        info = self.path.lstat()
        need(stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid() and
             info.st_nlink == 1 and stat.S_IMODE(info.st_mode) == 0o600 and
             0 < info.st_size <= 8192, "invalid private Gmail state provenance")
        return validate_state(json.loads(self.path.read_text(encoding="utf-8"),
                                         object_pairs_hook=unique_fields))

    def write(self, value):
        validate_state(value)
        self.api.atomic_json(self.path, value)
        need(self.read() == value, "Gmail configuration state write not verified")

    def request(self):
        need(self.enabled, "Gmail configuration not commissioned")
        return request_record(rehearsal_caller.read_inherited_record(self.request_path))

    def ordinary(self):
        need(not self.api.path_present(self.request_path), "Gmail operator request present; ordinary operation held")
        record = self.read()
        need(record is None or record["phase"] in ("initial", "settled"), "Gmail configuration recovery is required")
        return record


class Caller:
    """One local operation, using already-held deployment and inbox locks.

    Runtime independently verifies protected renders, signed checkpoint and
    effective configuration; this class never trusts request values as proof.
    A still-present root request blocks ordinary commands even if a terminal
    write succeeded just before an interruption. The operator removes it
    only after successful matching reconciliation.
    """

    def __init__(self, enrollment, runtime):
        self.enrollment = enrollment
        self.runtime = runtime

    def _request(self, expected=None):
        self.runtime.require_exclusive()
        value = self.enrollment.request()
        need(expected is None or value == expected, "Gmail operator selection changed")
        return deepcopy(value)

    def _prove(self, request):
        self.runtime.require_exclusive()
        observed = self.runtime.prove(request["from"], request["to"])
        need(observed == {"revision": request["revision"], "checkpoint": request["checkpoint"],
                          "before": request["before"],
                          "after": request["after"]}, "current signed Gmail configuration pair differs")

    def _finish(self, request, mode):
        self.runtime.require_exclusive()
        self._prove(request)
        self.runtime.verify(mode)
        self._request(request)
        record = settled(request, mode)
        self.enrollment.write(record)
        return record

    def apply(self):
        request = self._request()
        existing = self.enrollment.read()
        need(existing == {"phase": "initial"} and request["from"] == "ordinary" or
             existing is not None and existing["phase"] == "settled" and
             existing["mode"] == request["from"] and (existing["mode"] == "ordinary" or
             existing["configuration"] == request["before"]),
             "Gmail configuration already held or prior selection differs")
        self._prove(request)
        self.runtime.verify(request["from"])
        self._request(request)
        prior = None if request["from"] == "ordinary" else existing
        pending = {"phase": "pending", "request": request, "prior": prior, "started": False}
        self.enrollment.write(pending)
        self._prove(request)
        self._request(request)
        need(self.enrollment.read() == pending, "Gmail pending intent changed")
        self.runtime.verify(request["from"])
        pending["started"] = True
        self.enrollment.write(pending)
        self._request(request)
        need(self.enrollment.read() == pending, "Gmail mutation intent changed")
        self.runtime.replace(request["to"])
        return self._finish(request, request["to"])

    def recover(self):
        request = self._request()
        record = self.enrollment.read()
        need(record is not None and record.get("request") == request, "no matching Gmail configuration recovery")
        self._prove(request)
        if record["phase"] == "settled":
            # A terminal commit may have happened before the response was
            # observed. Never replay it or silently choose a different mode.
            return self._finish(request, record["mode"])
        if not record["started"]:
            return self._finish(request, request["from"])
        self.runtime.verify_recoverable(request["from"], request["to"])
        self._request(request)
        need(self.enrollment.read() == record, "Gmail recovery intent changed")
        self.runtime.restore(request["from"])
        return self._finish(request, request["from"])
