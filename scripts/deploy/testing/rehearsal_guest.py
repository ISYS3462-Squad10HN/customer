"""Proposed guest-side adapter for the existing protected Testing maintenance path.

No installation, operator record location, configuration fingerprint or signed
candidate is supplied by this source. Ordinary transport is unchanged. The
operator-only selector in apply.py requires the fixed inherited root-only
record descriptor; all container work reuses the reviewed guest verifier.
"""
from copy import deepcopy
import hashlib
import json
import os
from pathlib import Path
import stat

import rehearsal_caller as caller
import rehearsal_ledger as store


LEDGER_NAME = "rehearsal.sqlite"


class Enrollment:
    def __init__(self, target, state_dir, config_root, api):
        self.ledger_path = state_dir / LEDGER_NAME
        self.api = api
        self.settings = target.get("rehearsal")
        self.enabled = "rehearsal" in target
        if not self.enabled:
            store.need(not api.path_present(self.ledger_path), "rehearsal enrollment missing; ledger retained")
            return
        settings = self.settings
        store.need(isinstance(settings, dict) and set(settings) == {
            "request_path", "disposition_path", "configuration_revision", "configuration_sha256"
        } and store.valid_text(store.REV, settings["configuration_revision"]) and
                   store.valid_text(store.DIGEST, settings["configuration_sha256"]), "invalid protected rehearsal enrollment")
        reserved = (config_root, api.TARGET, api.KEY, api.RETIRED_KEY, api.TRUST_COMMISSIONED)
        paths = []
        for key in ("request_path", "disposition_path"):
            store.need(isinstance(settings[key], str), "invalid operator record path")
            path = Path(settings[key])
            store.need(path.is_absolute() and ".." not in path.parts and path.is_relative_to(config_root) and
                       path not in reserved, "operator record outside protected configuration")
            api.root_chain(path.parent)
            paths.append(path)
        self.request_path, self.disposition_path = paths
        store.need(self.request_path != self.disposition_path, "operator records must be distinct")
        self._ledger_provenance()
        self.ledger = store.Ledger(self.ledger_path)  # Never commission here.

    def _ledger_provenance(self):
        try:
            self.api.secure(self.ledger_path, os.geteuid())
            info = self.ledger_path.lstat()
            store.need(stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid() and
                       info.st_nlink == 1 and stat.S_IMODE(info.st_mode) == 0o600,
                       "invalid private rehearsal ledger provenance")
        except OSError as error:
            raise store.Held("rehearsal ledger unavailable after enrollment") from error

    def require_ordinary(self):
        if not self.enabled:
            return
        # Do not read either operator record. An armed or unreconciled
        # maintenance window blocks ordinary apply/current/retention/config.
        self._ledger_provenance()
        store.need(not self.api.path_present(self.request_path) and not self.api.path_present(self.disposition_path),
                   "operator rehearsal records present; ordinary operation held")
        self.ledger.require_settled()

    def records(self, operation):
        store.need(self.enabled, "operator rehearsal not commissioned")
        return caller.InheritedRecords(operation, self.request_path, self.disposition_path)


def private_configuration_fingerprint(config, files):
    """Private digest; callers must never print rendered settings or this digest."""
    material = {"rendered": config, "files": files}
    return hashlib.sha256(json.dumps(material, sort_keys=True, separators=(",", ":"),
                                     allow_nan=False).encode("utf-8")).hexdigest()


class GuestRuntime:
    """Adapter with the current deployment/inbox locks already held by apply.py."""

    def __init__(self, api, stack, target, state_file, journal_file, enrollment, pair, require_exclusive):
        self.api, self.stack, self.target = api, stack, target
        self.state_file, self.journal_file = state_file, journal_file
        self.enrollment, self.pair = enrollment, deepcopy(pair)
        self.require_exclusive = require_exclusive
        self._active_bytes = None
        self._baseline_bundle = None
        self._candidate_bundle = None
        self._controlled_files = {}

    def _configuration(self):
        self.require_exclusive()
        self.api.root_chain(self.stack.directory)
        google_overlay = self.stack.directory / self.api.GOOGLE_COMPOSE
        google_present = self.api.path_present(google_overlay)
        store.need(google_present == self.stack.google_oauth, "Google OAuth configuration selection changed")
        if google_present:
            self.api.secure(google_overlay, 0)
        config = self.stack.config()
        paths = {name: self.stack.directory / name for name in self.api.COMPOSE_FILES + (
            ".env", "data/kafka-tls.sh", "data/kafka.sh", "data/postgres.sql", self.api.INGRESS_CONFIG)}
        if self.stack.engagement:
            paths.update({name: self.stack.directory / name for name in (self.api.ENGAGEMENT_COMPOSE, *self.api.ENGAGEMENT_ENVS)})
            paths.update({"engagement/" + name: self.api.ENGAGEMENT_ROOT / name
                          for name in ("event.p12", "notification.p12", "ca.crt")})
        if google_present:
            paths[self.api.GOOGLE_COMPOSE] = google_overlay
        # A settled selected Gmail configuration can be part of a separately
        # enrolled same-configuration rehearsal. Preserve the historical digest
        # for ordinary stacks; never silently accept an old pre-Gmail enrollment.
        gmail_files = getattr(self.stack, "gmail_files", ())
        if isinstance(gmail_files, tuple) and gmail_files:
            paths.update({name: self.stack.directory / name for name in gmail_files})
            identity_env = self.stack.directory / ".env.testing-identity"
            if self.api.path_present(identity_env):
                paths[identity_env.name] = identity_env
        for volume in config["services"]["identity-service"].get("volumes", []):
            if volume.get("target") == "/etc/roomscanner/mail/ca.p12":
                path = Path(volume["source"])
                self.api.trusted_mail_store(path)
                paths["identity-mail-truststore"] = path
        files = {}
        controlled = {}
        for name, path in paths.items():
            self.api.root_chain(path.parent)
            self.api.secure(path, 0)
            files[name] = self.api.sha(path)
            controlled[str(path)] = files[name]
        store.need(self.api.path_present(google_overlay) == google_present and
                   private_configuration_fingerprint(config, files) == self.enrollment.settings["configuration_sha256"],
                   "installed rehearsal configuration does not match protected revision")
        self._controlled_files = controlled
        return config

    def _retained(self, revision):
        self.require_exclusive()
        store.need(store.valid_text(store.REV, revision), "invalid rehearsal bundle revision")
        bundle = Path(self.target["inbox"]) / revision
        manifest = bundle / "testing-manifest.json"
        store.need(bundle.is_dir() and not bundle.is_symlink(), "signed rehearsal bundle unavailable")
        self.api.secure(manifest, os.geteuid())
        store.need(0 < manifest.stat().st_size <= 65536, "invalid rehearsal manifest size")
        original = manifest.read_bytes()
        source, base, images = self.api.load_bundle(bundle, self.target, revision)
        store.need(source == revision and manifest.read_bytes() == original, "signed rehearsal manifest changed")
        data = json.loads(original, object_pairs_hook=store.unique_fields)
        return {"revision": source, "base": base, "manifest": manifest, "bytes": original,
                "digest": hashlib.sha256(original).hexdigest(), "images": images, "specs": data["images"]}

    def _unchanged_manifest(self, bundle):
        self.require_exclusive()
        self.api.secure(bundle["manifest"], os.geteuid())
        store.need(bundle["manifest"].stat().st_size == len(bundle["bytes"]) and
                   bundle["manifest"].read_bytes() == bundle["bytes"], "retained rehearsal manifest changed")

    def active_checkpoint(self):
        self.require_exclusive()
        store.need(not self.api.path_present(self.journal_file) and
                   not self.api.path_present(self.state_file.parent / "engagement-config.pending") and
                   not self.api.path_present(self.state_file.parent / "google-oauth-config.pending"),
                   "ordinary deployment/configuration recovery is pending")
        self._configuration()
        self.api.secure(self.state_file, os.geteuid())
        raw = self.state_file.read_bytes()
        if self._active_bytes is None:
            self._active_bytes = raw
        store.need(raw == self._active_bytes, "ordinary active checkpoint changed during rehearsal")
        state = json.loads(raw, object_pairs_hook=store.unique_fields)
        revision = state.get("revision")
        store.need(store.valid_text(store.REV, revision) and type(state.get("provider", False)) is bool,
                   "invalid active rehearsal checkpoint")
        if self._baseline_bundle is None:
            self._baseline_bundle = self._retained(revision)
        bundle = self._baseline_bundle
        self._unchanged_manifest(bundle)
        store.need(bundle["revision"] == revision, "signed baseline revision mismatch")
        checkpoint = {"revision": revision, "manifest_sha256": bundle["digest"],
                      "configuration_revision": self.enrollment.settings["configuration_revision"],
                      "images": state.get("images"), "source_revisions": state.get("source_revisions"),
                      "fixture": state.get("provider", False)}
        store.checkpoint(checkpoint)
        for unit, (_, _, expected, source) in bundle["images"].items():
            store.need(self.api.accepted_image(checkpoint["images"][unit], expected) and
                       checkpoint["source_revisions"][unit] == source, "active signed manifest identity mismatch")
        return checkpoint

    def _image(self, image, unit, checkpoint, *, tag=None):
        meta = json.loads(self.api.run(*self.api.DOCKER, "image", "inspect", tag or image))[0]
        labels = meta["Config"]["Labels"] or {}
        store.need(meta["Id"] == image and
                   labels.get("org.opencontainers.image.revision") == checkpoint["source_revisions"][unit] and
                   labels.get("org.opencontainers.image.source") == self.api.REPOSITORY,
                   "rehearsal image provenance or local identity mismatch")
        if unit == self.api.DISCOVERY:
            store.need((labels.get(self.api.PROVIDER_LABEL) == "1") == checkpoint["fixture"],
                       "rehearsal image fixture identity mismatch")

    def verified_pair(self):
        self.require_exclusive()
        baseline = self.active_checkpoint()
        for unit, image in baseline["images"].items():
            self._image(image, unit, baseline)  # Baseline must be locally restorable before consumption.
        wanted = self.pair["candidate"]
        bundle = self._retained(wanted["revision"])
        store.need(bundle["base"] == baseline["revision"], "signed rehearsal has stale or incomplete base")
        next_images, next_sources = baseline["images"].copy(), baseline["source_revisions"].copy()
        for unit, (_, _, expected, source) in bundle["images"].items():
            image = wanted["images"][unit]
            # Docker can report a manifest ID or config ID. Only the exact
            # approved local ID, bound to the signed archive, may be installed.
            store.need(self.api.accepted_image(image, expected), "approved rehearsal image not signed by candidate")
            next_images[unit], next_sources[unit] = image, source
        candidate = {"revision": bundle["revision"], "manifest_sha256": bundle["digest"],
                     "configuration_revision": baseline["configuration_revision"], "images": next_images,
                     "source_revisions": next_sources, "fixture": baseline["fixture"]}
        observed = {"target": store.TARGET_INTENT, "baseline": baseline, "candidate": candidate}
        store.replacements(observed)
        self._candidate_bundle = bundle
        return observed

    def _overlay(self):
        self.require_exclusive()
        self.api.secure(self.stack.overlay, os.geteuid())
        return json.loads(self.stack.overlay.read_text(encoding="utf-8"), object_pairs_hook=store.unique_fields)

    def _hashes(self, checkpoint, config, *, current=True):
        expected_units = set(config["services"])
        if checkpoint["fixture"]:
            expected_units.add(self.api.PROVIDER)
        output = (self.stack.compose("config", "--hash", "*", overlay=True) if current else
                  self.stack.rehearsal_hashes(self.stack.image_overlay(checkpoint["images"], checkpoint["fixture"])))
        hashes = {}
        for line in output.splitlines():
            fields = line.split()
            store.need(len(fields) == 2 and fields[0] not in hashes and
                       store.valid_text(store.DIGEST, fields[1]), "invalid effective Compose service hash")
            hashes[fields[0]] = fields[1]
        store.need(set(hashes) == expected_units, "incomplete effective Compose service hashes")
        return hashes

    @staticmethod
    def _stable_flags(state):
        return not any(state.get(flag, False) for flag in ("Dead", "Paused", "Restarting"))

    def _configuration_unit(self, checkpoint, config, unit, expected, data, *,
                            allow_stopped=False, failed_candidate=False):
        labels = data["Config"]["Labels"] or {}
        store.need(labels.get("com.docker.compose.config-hash") == expected,
                   "running service configuration differs from enrolled revision")
        mapped_unit = self.api.DISCOVERY if unit == self.api.PROVIDER else unit
        state = data["State"]
        if mapped_unit in checkpoint["images"]:
            running = (state.get("Running") is True and state.get("Status") == "running" and
                       state.get("OOMKilled") is False and self._stable_flags(state) and
                       data["RestartCount"] == 0)
            stopped = (allow_stopped and state.get("Running") is False and
                       state.get("Status") in ("created", "exited") and state.get("OOMKilled") is False and
                       self._stable_flags(state) and data["RestartCount"] == 0)
            # Exact candidate images may genuinely have failed. Recovery
            # replaces those scoped images, never certifies them as healthy.
            store.need(data["Image"] == checkpoint["images"][mapped_unit] and
                       labels.get("org.opencontainers.image.source") == self.api.REPOSITORY and
                       labels.get("org.opencontainers.image.revision") == checkpoint["source_revisions"][mapped_unit] and
                       (running or stopped or (failed_candidate and type(state.get("Running")) is bool)),
                       "running rehearsal image, provenance or state changed during configuration verification")
        elif unit in ("kafka-tls", "kafka-init"):
            store.need(state.get("Running") is False and state.get("Status") == "exited" and
                       state.get("ExitCode") == 0 and self._stable_flags(state),
                       "unexpected bootstrap state during rehearsal recovery")
        else:
            store.need(state.get("Running") is True and state.get("Status") == "running" and
                       state.get("OOMKilled") is False and self._stable_flags(state),
                       "unrelated service stopped during rehearsal recovery")
        # A service config hash binds mount paths, not the bytes inside a
        # bind-mounted file. Compare controlled file mounts and, when running,
        # their contents without exposing values.
        if unit in ("kafka-tls", "kafka-init") and state["Status"] == "exited":
            return  # Existing verification checks completion; owner verifies data compatibility.
        for volume in config["services"].get(unit, {}).get("volumes", []):
            source, destination = volume.get("source"), volume.get("target")
            if volume.get("type") != "bind" or source not in self._controlled_files:
                continue
            matches = [row for row in data.get("Mounts", []) if row.get("Destination") == destination]
            store.need(len(matches) == 1 and matches[0].get("Type") == "bind" and
                       matches[0].get("Source") == source and matches[0].get("RW") is False and
                       volume.get("read_only") is True and store.valid_text(store.DIGEST, data.get("Id")),
                       "running controlled configuration mount differs")
            if failed_candidate or (allow_stopped and state["Running"] is False):
                # Exact failed candidates are about to be replaced. Their
                # restart state can change between inspect and exec, so do
                # not depend on executing inside them. The approved mount
                # definition and enrolled host digest still apply, and the
                # complete healthy restored runtime rechecks file content.
                continue
            result = self.api.run(*self.api.DOCKER, "exec", data["Id"], "sha256sum", destination).splitlines()
            fields = result[0].split(maxsplit=1) if len(result) == 1 else []
            store.need(len(fields) == 2 and fields[0] == self._controlled_files[source],
                       "running controlled configuration content differs")

    def _verify_effective_configuration(self, checkpoint, config):
        self.require_exclusive()
        expected_overlay = self.stack.image_overlay(checkpoint["images"], checkpoint["fixture"])
        store.need(self._overlay() == expected_overlay, "running rehearsal image/profile overlay is not the approved one")
        # Compose's own service config hash binds the rendered effective model
        # (including image refs, environment, command and mount definitions) to
        # its current containers. Never assume healthy images alone establish it.
        hashes = self._hashes(checkpoint, config)
        for unit, expected in hashes.items():
            data = self.stack.inspect(unit)
            self._configuration_unit(checkpoint, config, unit, expected, data)
        store.need(self._overlay() == expected_overlay,
                   "running rehearsal image/profile overlay changed during verification")

    def healthy_runtime(self):
        self.require_exclusive()
        config = self._configuration()
        images, sources = {}, {}
        for unit in self.api.PORTS:
            data = self.stack.inspect(unit)
            labels = data["Config"]["Labels"] or {}
            store.need(labels.get("org.opencontainers.image.source") == self.api.REPOSITORY,
                       "unexpected running rehearsal image source")
            images[unit] = data["Image"]
            sources[unit] = labels.get("org.opencontainers.image.revision")
        matching = [checkpoint for checkpoint in (self.pair["baseline"], self.pair["candidate"])
                    if checkpoint["images"] == images and checkpoint["source_revisions"] == sources]
        store.need(len(matching) == 1, "mixed or unrecognized rehearsal runtime")
        observed = matching[0]
        for unit, image in images.items():
            self._image(image, unit, observed)
        self._verify_effective_configuration(observed, config)
        self.api.verify_recovery(self.stack, images, config, observed["fixture"])
        self._verify_effective_configuration(observed, self._configuration())
        return deepcopy(observed)

    def _mutation_hook(self, direction):
        def update(unit, complete):
            self.require_exclusive()
            record = self.enrollment.ledger.pending()
            store.need(record is not None and record["pair"] == self.pair,
                       "rehearsal mutation no longer matches durable intent")
            expected = deepcopy(record)
            mutations = expected.setdefault("pending_mutations", {})
            if complete:
                store.need(mutations.get(unit) == direction, "unmatched rehearsal mutation completion")
                del mutations[unit]
                self.enrollment.ledger.finish_mutation(record["decision"], self.pair, unit, direction)
            else:
                mutations[unit] = direction
                self.enrollment.ledger.begin_mutation(record["decision"], self.pair, unit, direction)
            # Do not proceed on an uncertain start/finish acknowledgement.
            store.need(self.enrollment.ledger.pending() == expected,
                       "rehearsal mutation intent not durably confirmed")
        return update

    @staticmethod
    def _owns_mutation(record, unit):
        return (unit in store.mutation_units(record) and
                record.get("pending_mutations", {}).get(unit) in ("candidate", "baseline"))

    def _baseline_stopped(self, record, unit, data):
        state = data["State"]
        if state["Running"] is not False:
            return False
        # A stopped old/new-baseline image looks identical after an unrelated
        # failure and interrupted replacement. Only this consumed decision's
        # still-pending exact unit operation can establish ownership.
        store.need(self._owns_mutation(record, unit) and self._stable_flags(state) and
                   state["Status"] in ("created", "exited") and state["OOMKilled"] is False and
                   data["RestartCount"] == 0,
                   "stopped baseline is not a verified transaction-owned intermediate")
        return True

    def replace_candidate(self, pair, units):
        self.require_exclusive()
        store.need(pair == self.pair and set(units) == set(store.replacements(pair)) and
                   self._candidate_bundle is not None, "unverified candidate replacement")
        store.need(self.healthy_runtime() == pair["baseline"], "baseline no longer matches before replacement")
        bundle = self._candidate_bundle
        self._unchanged_manifest(bundle)
        self._configuration()
        candidate = pair["candidate"]
        for unit in units:
            store.need(unit in bundle["images"], "unsigned rehearsal replacement unit")
            archive, tag, _, _ = bundle["images"][unit]
            self.api.secure(archive, os.geteuid())
            store.need(self.api.sha(archive) == bundle["specs"][unit]["sha256"], "rehearsal archive changed")
            self.api.run(*self.api.DOCKER, "image", "load", "-i", str(archive), timeout=1800)
            self._image(candidate["images"][unit], unit, candidate, tag=tag)
        self._unchanged_manifest(bundle)
        self._configuration()
        self.stack.use_images(candidate["images"], units, candidate["fixture"],
                              rehearsal_mutation=self._mutation_hook("candidate"))

    def restore_baseline(self, pair, units):
        self.require_exclusive()
        record = self.enrollment.ledger.pending()
        store.need(record is not None and record["pair"] == pair == self.pair and
                   record["stage"] in ("failed", "candidate-verified") and
                   record["replacement_units"] == units == caller._scope(pair) and
                   self.verified_pair() == pair, "unverified baseline restoration")
        baseline, candidate = pair["baseline"], pair["candidate"]
        config = self._configuration()
        overlay = self._overlay()
        baseline_overlay = self.stack.image_overlay(baseline["images"], baseline["fixture"])
        candidate_overlay = self.stack.image_overlay(candidate["images"], candidate["fixture"])
        store.need(overlay in (baseline_overlay, candidate_overlay), "unrelated rehearsal overlay; recovery held")
        current_is_baseline = overlay == baseline_overlay
        base_hashes = self._hashes(baseline, config, current=current_is_baseline)
        candidate_hashes = self._hashes(candidate, config, current=not current_is_baseline)
        changed = []
        for unit, image in baseline["images"].items():
            data = self.stack.inspect(unit, allow_rehearsal_absent=unit in units)
            if data is None:
                # Discovery of absence alone cannot establish that the
                # selected unit was removed by this exact transaction.
                store.need(unit in units and self._owns_mutation(record, unit),
                           "missing runtime is not a verified transaction-owned intermediate")
                changed.append(unit)
                continue
            actual = data["Image"]
            if actual == image:
                stopped = self._baseline_stopped(record, unit, data)
                self._configuration_unit(baseline, config, unit, base_hashes[unit], data, allow_stopped=stopped)
                if stopped:
                    changed.append(unit)
            else:
                store.need(unit in units and actual == candidate["images"][unit],
                           "runtime image outside approved rehearsal pair")
                self._image(actual, unit, candidate)
                self._configuration_unit(candidate, config, unit, candidate_hashes[unit], data, failed_candidate=True)
                changed.append(unit)
        # Compose persists the new overlay and may recreate the fixture before
        # the first client replacement. The still-active application IDs alone
        # do not prove this interrupted state is a verified baseline.
        fixture_changed = False
        if baseline["fixture"]:
            fixture = self.stack.inspect(self.api.PROVIDER, allow_rehearsal_absent=True)
            if fixture is None:
                # An absent fixture is independently scoped; another client
                # replacement or the candidate overlay alone does not own it.
                store.need(self._owns_mutation(record, self.api.PROVIDER),
                           "missing fixture is not a verified transaction-owned intermediate")
                fixture_changed = True
            elif fixture["Image"] == baseline["images"][self.api.DISCOVERY]:
                stopped = self._baseline_stopped(record, self.api.PROVIDER, fixture)
                self._configuration_unit(baseline, config, self.api.PROVIDER, base_hashes[self.api.PROVIDER], fixture,
                                         allow_stopped=stopped)
                fixture_changed = stopped
            else:
                store.need(self.api.DISCOVERY in units and fixture["Image"] == candidate["images"][self.api.DISCOVERY],
                           "fixture image outside approved rehearsal pair")
                self._image(fixture["Image"], self.api.DISCOVERY, candidate)
                self._configuration_unit(candidate, config, self.api.PROVIDER, candidate_hashes[self.api.PROVIDER],
                                         fixture, failed_candidate=True)
                fixture_changed = True
        else:
            self.stack.verify_restored_mode(baseline["images"], False)
        for unit in set(base_hashes) - set(baseline["images"]) - {self.api.PROVIDER}:
            data = self.stack.inspect(unit)
            self._configuration_unit(baseline, config, unit, base_hashes[unit], data)
        store.need(self._overlay() == overlay and self._configuration() == config and
                   self.active_checkpoint() == baseline and self.enrollment.ledger.pending() == record,
                   "rehearsal recovery configuration or durable intent changed before restoration")
        if current_is_baseline and not changed and not fixture_changed:
            # Do not recreate a stale or unhealthy, otherwise unchanged baseline.
            store.need(self.healthy_runtime() == baseline, "unchanged baseline recovery is not verified")
            return
        # Restore only the observed pair intermediate, never unrelated drift.
        # Even with zero changed clients the approved baseline overlay/fixture
        # may need restoration. Caller must still verify the complete baseline
        # and require explicit disposition of the unsuccessful rehearsal.
        self.stack.use_images(baseline["images"], sorted(changed), baseline["fixture"],
                              rehearsal_mutation=self._mutation_hook("baseline"),
                              refresh_provider=fixture_changed)


def run_operator(operation, api, stack, target, state_file, journal_file, enrollment, require_exclusive):
    """No transport receipt; called only from proposed local apply maintenance mode."""
    require_exclusive()
    records = enrollment.records(operation)
    if operation == "begin":
        request = caller._request(records.request())
        pair = request["pair"]
    else:
        record = enrollment.ledger.pending()
        store.need(record is not None, "no unresolved rehearsal decision")
        pair = record["pair"]
        if operation == "recover":
            # The original protected request authenticates operator selection;
            # expiry no longer blocks recovery of an already consumed decision.
            request = caller._request(records.request(), fresh=False)
            store.need((request["decision"], request["pair"], request["replacement_units"], request["expires_at"]) ==
                       (record["decision"], pair, record["replacement_units"], record["expires_at"]),
                       "operator recovery does not match consumed request")
        else:
            value = caller._disposition(records.disposition())
            store.need(value["decision"] == record["decision"] and value["pair"] == pair,
                       "operator disposition does not match consumed request")
    runtime = GuestRuntime(api, stack, target, state_file, journal_file, enrollment, pair, require_exclusive)
    instance = caller.Caller(enrollment.ledger, runtime, records)
    if operation == "begin":
        return instance.begin()
    if operation == "recover":
        store.need(caller._request(records.request(), fresh=False) == request,
                   "protected recovery record changed before invocation")
        return instance.recover()
    return instance.dispose()
