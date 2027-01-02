"""Offline Gmail maintenance fixtures. No Docker, provider traffic or live state."""
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest.mock import Mock, patch
import hashlib
import json
import stat
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "release"))

import gmail_smtp_caller as caller
import gmail_smtp_guest as guest
import test_rehearsal_guest as fixtures
from rehearsal_ledger import Held

REVISION = "a" * 40
DIGESTS = {"ordinary": "a" * 64, "disabled": "b" * 64, "enabled": "c" * 64}
APPROVED = {"subnet": "10.222.0.0/29", "identity": "10.222.0.2", "adapter": "10.222.0.1"}


def selection(before, after):
    return {"revision": REVISION, "checkpoint": "d" * 64, "from": before, "to": after,
            "before": DIGESTS[before], "after": DIGESTS[after]}


class Interrupted(Exception):
    pass


class Records:
    def __init__(self, value, prior=None):
        self.value, self.record = deepcopy(value), deepcopy(prior)
        self.interrupt = None

    def request(self):
        if self.interrupt == "request":
            raise Interrupted()
        return caller.request_record(deepcopy(self.value))

    def read(self):
        return deepcopy(self.record)

    def write(self, value):
        caller.validate_state(value)
        phase = value["phase"] if value["phase"] == "settled" else ("started" if value["started"] else "pending")
        if self.interrupt == "before-" + phase:
            self.interrupt = None
            raise Interrupted()
        self.record = deepcopy(value)
        if self.interrupt == "after-" + phase:
            self.interrupt = None
            raise Interrupted()


class Runtime:
    def __init__(self, records, actual):
        self.records, self.actual = records, actual
        self.changed = []
        self.interrupt = False
        self.healthy = True
        self.drift = False
        self.proof_drift = False
        self.checkpoint_drift = False
        self.revision = REVISION
        self.checkpoint_identity = "d" * 64

    def require_exclusive(self):
        pass

    def prove(self, before, after):
        value = selection(before, after) | {"revision": self.revision, "checkpoint": self.checkpoint_identity}
        if self.proof_drift:
            value["after"] = "f" * 64
        if self.checkpoint_drift:
            value["checkpoint"] = "f" * 64
        return {key: value[key] for key in ("revision", "checkpoint", "before", "after")}

    def verify(self, mode):
        caller.need(self.actual == mode and self.healthy and not self.drift, "fixture not verified")

    def replace(self, mode):
        record = self.records.read()
        assert record["phase"] == "pending" and record["started"]
        self.actual = mode
        self.changed.append(mode)
        if self.interrupt:
            self.interrupt = False
            raise Interrupted()

    def verify_recoverable(self, before, after):
        caller.need(self.actual in (before, after, None) and not self.drift, "unrelated fixture drift")

    def restore(self, mode):
        if self.actual != mode:
            self.replace(mode)


class Transaction(unittest.TestCase):
    def setup_pair(self, before="disabled", after="enabled"):
        prior = {"phase": "initial"} if before == "ordinary" else caller.settled(selection("ordinary", "disabled"), "disabled")
        if before == "enabled":
            prior = caller.settled(selection("disabled", "enabled"), "enabled")
        records = Records(selection(before, after), prior)
        runtime = Runtime(records, before)
        return records, runtime, caller.Caller(records, runtime)

    def test_staging_activation_and_matching_disable_are_separate(self):
        records, runtime, operation = self.setup_pair("ordinary", "disabled")
        self.assertEqual(operation.apply()["mode"], "disabled")
        records.value = selection("disabled", "enabled")
        self.assertEqual(operation.apply()["mode"], "enabled")
        records.value = selection("enabled", "disabled")
        self.assertEqual(operation.apply()["mode"], "disabled")
        self.assertEqual(runtime.changed, ["disabled", "enabled", "disabled"])

    def test_failed_configuration_replacement_recovers_exact_prior(self):
        records, runtime, operation = self.setup_pair()
        runtime.interrupt = True
        with self.assertRaises(Interrupted):
            operation.apply()
        self.assertTrue(records.record["started"])
        self.assertEqual(operation.recover()["mode"], "disabled")
        self.assertEqual(runtime.changed, ["enabled", "disabled"])

    def test_interruptions_before_and_after_durable_intent_never_guess(self):
        for where in ("before-pending", "after-pending", "before-started", "after-started"):
            with self.subTest(where=where):
                records, runtime, operation = self.setup_pair()
                records.interrupt = where
                with self.assertRaises(Interrupted):
                    operation.apply()
                self.assertEqual(runtime.changed, [])
                if where == "before-pending":
                    self.assertEqual(operation.apply()["mode"], "enabled")
                else:
                    self.assertEqual(operation.recover()["mode"], "disabled")
                    self.assertEqual(runtime.changed, [])

    def test_terminal_write_uncertainty_reconciles_without_replay(self):
        for where in ("before-settled", "after-settled"):
            with self.subTest(where=where):
                records, runtime, operation = self.setup_pair()
                records.interrupt = where
                with self.assertRaises(Interrupted):
                    operation.apply()
                expected = "disabled" if where == "before-settled" else "enabled"
                self.assertEqual(operation.recover()["mode"], expected)
                self.assertEqual(runtime.changed, ["enabled", "disabled"] if expected == "disabled" else ["enabled"])

    def test_wrong_prior_selection_or_changed_config_never_mutates(self):
        for variant in ("prior", "revision", "digest", "runtime"):
            with self.subTest(variant=variant):
                records, runtime, operation = self.setup_pair()
                if variant == "prior":
                    records.record = None
                elif variant == "revision":
                    records.value["revision"] = "f" * 40
                elif variant == "digest":
                    runtime.proof_drift = True
                else:
                    runtime.healthy = False
                with self.assertRaises(RuntimeError):
                    operation.apply()
                self.assertEqual(runtime.changed, [])

    def test_recovery_refuses_different_request_or_unrelated_drift(self):
        for variant in ("record", "runtime", "source", "same-revision-checkpoint"):
            with self.subTest(variant=variant):
                records, runtime, operation = self.setup_pair()
                runtime.interrupt = True
                with self.assertRaises(Interrupted):
                    operation.apply()
                if variant == "record":
                    records.value["revision"] = "f" * 40
                elif variant == "runtime":
                    runtime.drift = True
                elif variant == "same-revision-checkpoint":
                    runtime.checkpoint_drift = True
                else:
                    runtime.proof_drift = True
                with self.assertRaises(RuntimeError):
                    operation.recover()
                self.assertEqual(runtime.changed, ["enabled"])

    def test_fresh_transition_may_bind_new_signed_release_with_same_config(self):
        records, runtime, operation = self.setup_pair("ordinary", "disabled")
        self.assertEqual(operation.apply()["mode"], "disabled")
        # An ordinary signed image release is outside the config transaction.
        # Its fresh root-approved request must bind the new receipt, while
        # the previously accepted disabled configuration remains identical.
        runtime.revision = "e" * 40
        runtime.checkpoint_identity = "e" * 64
        records.value = selection("disabled", "enabled") | {
            "revision": runtime.revision, "checkpoint": runtime.checkpoint_identity}
        self.assertEqual(operation.apply()["mode"], "enabled")
        self.assertEqual(records.record["request"]["checkpoint"], "e" * 64)
    def test_same_revision_changed_checkpoint_refuses_terminal_reconciliation(self):
        records, runtime, operation = self.setup_pair()
        records.interrupt = "after-settled"
        with self.assertRaises(Interrupted):
            operation.apply()
        runtime.checkpoint_drift = True
        with self.assertRaises(RuntimeError):
            operation.recover()
        self.assertEqual(runtime.changed, ["enabled"])
        self.assertEqual(records.record["phase"], "settled")
    def test_request_validation_rejects_ordinary_to_active_and_unknown_fields(self):
        for request in (selection("ordinary", "enabled"), selection("enabled", "ordinary"),
                        selection("disabled", "enabled") | {"password": "fixture"},
                        selection("disabled", "enabled") | {"before": "not-a-digest"}):
            with self.subTest(request=request), self.assertRaises(RuntimeError):
                caller.request_record(request)


class GuestBoundary(unittest.TestCase):
    def test_exact_checkpoint_digest_binds_manifest_images_sources_and_fixture(self):
        checkpoint = {"revision": REVISION, "manifest_sha256": "a" * 64,
                      "images": {"identity-service": "sha256:" + "a" * 64},
                      "source_revisions": {"identity-service": REVISION}, "fixture": True}
        original = guest.checkpoint_digest(checkpoint)
        self.assertEqual(original, guest.checkpoint_digest(dict(reversed(list(checkpoint.items())))))
        for key, value in (
            ("manifest_sha256", "b" * 64),
            ("images", {"identity-service": "sha256:" + "b" * 64}),
            ("source_revisions", {"identity-service": "b" * 40}),
            ("fixture", False),
        ):
            with self.subTest(key=key):
                self.assertNotEqual(original, guest.checkpoint_digest(checkpoint | {key: value}))

    def test_protected_stage_refuses_missing_sender_before_pin(self):
        base = {"services": {guest.UNIT: {"environment": {}}}}
        staged = deepcopy(base)
        staged["services"][guest.UNIT]["environment"] = {
            "roomscanner.identity.mail.client-hostname": "fixture.example.invalid",
            "roomscanner.identity.mail.from": "fixture@example.invalid",
            "roomscanner.identity.mail.portal-origin": "https://fixture.example.invalid",
            "roomscanner.identity.mail.username": "fixture-user",
        }
        with patch.object(guest, "configuration", side_effect=lambda _, mode: (
                base if mode == "ordinary" else staged, "a" * 64, {})), \
             patch.object(guest.guard, "validate_transition") as render_only:
            with self.assertRaisesRegex(RuntimeError, "protected Gmail render pair rejected"):
                guest.render_pair(Mock(), lambda mode: mode, ("ordinary", "disabled"), APPROVED)
            render_only.assert_called_once()
            staged["services"][guest.UNIT]["environment"]["roomscanner.identity.mail.password"] = "fixture-only"
            self.assertIn("disabled", guest.render_pair(Mock(), lambda mode: mode,
                                                        ("ordinary", "disabled"), APPROVED))

    def test_observed_existing_truststore_uses_only_existing_provenance_and_binds_bytes(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            store = root / "data" / "rs508-mail-ca.p12"
            store.parent.mkdir()
            (root / "nginx").mkdir()
            for name in ("compose.dev.yml", ".env", "data/kafka-tls.sh", "data/kafka.sh",
                         "data/postgres.sql", "nginx/testing.conf"):
                (root / name).write_text("synthetic", encoding="utf-8")
            store.write_bytes(b"synthetic-public-ca")
            config = {"services": {guest.UNIT: {"volumes": [{"type": "bind", "source": str(store),
                       "target": "/etc/roomscanner/mail/ca.p12", "read_only": True}]}}}
            stack = SimpleNamespace(directory=root, config=lambda: deepcopy(config), engagement=False,
                                    google_oauth=False, gmail_files=())
            api = SimpleNamespace(root_chain=Mock(), secure=Mock(), trusted_mail_store=Mock(),
                                  COMPOSE_FILES=("compose.dev.yml",), INGRESS_CONFIG="nginx/testing.conf",
                                  path_present=Path.exists, sha=lambda p: hashlib.sha256(p.read_bytes()).hexdigest())
            # This fixture is only about the already-reviewed public CA;
            # the restricted credential carriers are exercised separately.
            with patch.object(guest, "credential_inputs", return_value={root / ".env": (0, 0, 0, 0, 0o600, 1)}):
                _, before, controlled = guest.configuration(api, stack)
                api.trusted_mail_store.assert_called_once_with(store)
                self.assertEqual(controlled[str(store)], hashlib.sha256(b"synthetic-public-ca").hexdigest())
                store.write_bytes(b"changed-synthetic-ca")
                _, after, _ = guest.configuration(api, stack)
                self.assertNotEqual(before, after)
                config["services"][guest.UNIT]["volumes"][0]["source"] = str(root / ".env")
                with self.assertRaisesRegex(RuntimeError, "untrusted existing Testing mail truststore"):
                    guest.configuration(api, stack)

    def credential_fixture(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        directory = Path(temporary.name)
        (directory / "data").mkdir()
        (directory / "nginx").mkdir()
        for name in ("compose.dev.yml", ".env", ".env.testing-identity", "data/kafka-tls.sh",
                     "data/kafka.sh", "data/postgres.sql", "nginx/testing.conf"):
            (directory / name).write_text("synthetic-not-a-secret", encoding="utf-8")
        model = {"services": {guest.UNIT: {}}}
        stack = SimpleNamespace(directory=directory, config=Mock(return_value=model), engagement=False,
                                google_oauth=False, gmail_files=())
        api = SimpleNamespace(root_chain=Mock(), secure=Mock(), trusted_mail_store=Mock(),
                              COMPOSE_FILES=("compose.dev.yml",), INGRESS_CONFIG="nginx/testing.conf",
                              path_present=Path.exists,
                              sha=Mock(side_effect=lambda p: hashlib.sha256(p.read_bytes()).hexdigest()))
        paths = [directory / ".env", directory / ".env.testing-identity"]
        metadata = {path: {"st_mode": stat.S_IFREG | 0o600, "st_uid": 0, "st_gid": 0, "st_nlink": 1,
                           "st_dev": 1, "st_ino": i + 1} for i, path in enumerate(paths)}
        real_lstat = Path.lstat
        def fixture_lstat(path, *args, **kwargs):
            if path in metadata:
                return SimpleNamespace(**metadata[path])
            return real_lstat(path, *args, **kwargs)
        patcher = patch.object(Path, "lstat", fixture_lstat)
        patcher.start()
        self.addCleanup(patcher.stop)
        patcher = patch.object(guest, "credential_group", return_value=1501)
        patcher.start()
        self.addCleanup(patcher.stop)
        return stack, api, paths, metadata

    def test_approved_group_is_existing_named_deployment_group(self):
        group = Mock(return_value=SimpleNamespace(gr_gid=1501))
        with patch.dict(sys.modules, {"grp": SimpleNamespace(getgrnam=group)}):
            self.assertEqual(guest.credential_group(), 1501)
            group.assert_called_once_with("roomscanner-deploy")
            group.return_value = SimpleNamespace(gr_gid=0)
            with self.assertRaisesRegex(RuntimeError, "invalid approved Gmail deployment group"):
                guest.credential_group()
            group.side_effect = KeyError("synthetic absent group")
            with self.assertRaisesRegex(RuntimeError, "approved Gmail deployment group unavailable"):
                guest.credential_group()

    def test_credential_permissions_reject_unapproved_reads_before_render_or_hash(self):
        stack, api, paths, metadata = self.credential_fixture()
        cases = ((0o400, 0, 0, True), (0o600, 0, 0, True), (0o440, 1501, 0, True),
                 (0o640, 1501, 0, True), (0o600, 1501, 0, True),
                 (0o644, 1501, 0, False), (0o604, 0, 0, False), (0o666, 1501, 0, False),
                 (0o640, 1502, 0, False), (0o600, 1502, 0, False), (0o640, 1501, 99, False),
                 (0o1640, 1501, 0, False), (0o660, 1501, 0, False))
        for path in paths:
            for mode, gid, uid, allowed in cases:
                stack.config.reset_mock()
                api.sha.reset_mock()
                metadata[path].update(st_mode=stat.S_IFREG | mode, st_gid=gid, st_uid=uid)
                try:
                    with self.subTest(path=path.name, mode=oct(mode), gid=gid, uid=uid):
                        if allowed:
                            guest.configuration(api, stack)
                            self.assertGreater(stack.config.call_count, 0)
                        else:
                            with self.assertRaisesRegex(RuntimeError, "untrusted Gmail credential input"):
                                guest.configuration(api, stack)
                            stack.config.assert_not_called()
                            api.sha.assert_not_called()
                finally:
                    metadata[path].update(st_mode=stat.S_IFREG | 0o600, st_gid=0, st_uid=0)

    def test_permission_only_widening_is_held_after_pinned_stage(self):
        stack, api, paths, metadata = self.credential_fixture()
        _, pinned, _ = guest.configuration(api, stack)
        probe = SimpleNamespace(require_exclusive=Mock(), api=api, stack=stack,
                                enrollment=SimpleNamespace(settings={"configuration_sha256": pinned}))
        for path in paths:
            stack.config.reset_mock()
            metadata[path].update(st_mode=stat.S_IFREG | 0o644)
            try:
                with self.assertRaisesRegex(RuntimeError, "untrusted Gmail credential input"):
                    guest.AcceptedProbe._configuration(probe)
                stack.config.assert_not_called()
            finally:
                metadata[path].update(st_mode=stat.S_IFREG | 0o600)
            # Even a different permitted read mode needs the matching pinned
            # private configuration. This is not a credential-content change.
            metadata[path].update(st_mode=stat.S_IFREG | 0o640, st_gid=1501)
            try:
                with self.assertRaisesRegex(RuntimeError, "Gmail protected configuration no longer matches"):
                    guest.AcceptedProbe._configuration(probe)
            finally:
                metadata[path].update(st_mode=stat.S_IFREG | 0o600, st_gid=0)

    def test_installed_configuration_inputs_are_pinned_even_without_render_drift(self):
        stack, api, _, _ = self.credential_fixture()
        _, pinned, _ = guest.configuration(api, stack)
        for name in ("compose.dev.yml", "data/postgres.sql", "data/kafka.sh", "nginx/testing.conf"):
            path = stack.directory / name
            original = path.read_bytes()
            try:
                with self.subTest(name=name):
                    path.write_bytes(original + b"-synthetic-change")
                    _, changed, _ = guest.configuration(api, stack)
                    self.assertNotEqual(pinned, changed)
            finally:
                path.write_bytes(original)
            self.assertEqual(guest.configuration(api, stack)[1], pinned)

    def test_credential_permissions_changed_during_render_hold_before_hash(self):
        stack, api, paths, metadata = self.credential_fixture()
        def change():
            metadata[paths[1]].update(st_mode=stat.S_IFREG | 0o640, st_gid=1501)
            return {"services": {guest.UNIT: {}}}
        stack.config.side_effect = change
        with self.assertRaisesRegex(RuntimeError, "credential input protections changed during render"):
            guest.configuration(api, stack)
        api.sha.assert_not_called()

    def test_selected_compose_rechecks_restricted_read_before_command(self):
        stack, api, paths, metadata = self.credential_fixture()
        selected = object.__new__(fixtures.deploy.Stack)
        selected.directory = stack.directory
        selected.gmail_mode = "enabled"
        selected.cmd = ("synthetic-compose",)
        selected.overlay = stack.directory / "images.json"
        with patch.object(fixtures.deploy, "root_chain", api.root_chain), \
             patch.object(fixtures.deploy, "secure", api.secure), \
             patch.object(fixtures.deploy, "path_present", api.path_present), \
             patch.object(fixtures.deploy, "run") as command:
            selected.compose("config", "--format", "json")
            command.assert_called_once()
            command.reset_mock()
            selected.gmail_credential_snapshot = guest.credential_inputs(api, selected)
            metadata[paths[0]].update(st_mode=stat.S_IFREG | 0o644)
            for use in (lambda: selected.compose("up"), lambda: selected.rehearsal_hashes({})):
                with self.assertRaisesRegex(RuntimeError, "untrusted Gmail credential input"):
                    use()
            command.assert_not_called()
            metadata[paths[0]].update(st_mode=stat.S_IFREG | 0o640, st_gid=1501)
            for use in (lambda: selected.compose("up"), lambda: selected.rehearsal_hashes({})):
                with self.assertRaisesRegex(RuntimeError, "credential input protections changed before Compose"):
                    use()
            command.assert_not_called()

    def test_replacement_refuses_wrong_local_tag_or_changed_overlay_before_compose(self):
        for variant in ("correct", "tag", "overlay", "permissions"):
            with self.subTest(variant=variant):
                runtime = guest.Runtime(Mock(), Mock(), {}, Mock(), Mock(), Mock(), Mock())
                image = "sha256:" + "a" * 64
                runtime.checkpoint = {"images": {guest.UNIT: image}, "fixture": True}
                probe = Mock()
                probe.active_checkpoint.return_value = runtime.checkpoint
                probe.stack.image_overlay.return_value = {"approved": True}
                probe._overlay.return_value = {"approved": variant != "overlay"}
                runtime._bind = Mock(return_value=probe)
                if variant == "tag":
                    probe._image.side_effect = RuntimeError("stale local tag")
                if variant == "permissions":
                    probe._configuration.side_effect = RuntimeError("credential permissions changed")
                if variant == "correct":
                    runtime.replace("disabled")
                    probe.stack.compose.assert_called_once()
                else:
                    with self.assertRaises(RuntimeError):
                        runtime.replace("disabled")
                    probe.stack.compose.assert_not_called()
                probe._image.assert_called_once_with(image, guest.UNIT, runtime.checkpoint,
                                                     tag="roomscanner/identity-service:testing-" + "a" * 64)
    def network_fixture(self):
        project, instance, bridge = "synthetic", "a" * 64, "b" * 64
        name = project + "_gmail-smtp"
        environment = {
            "roomscanner.identity.mail.enabled": "true", "ROOMSCANNER_IDENTITY_MAIL_ENABLED": "true",
            "roomscanner.identity.mail.host": "smtp.gmail.com", "roomscanner.identity.mail.port": "587",
        }
        config = {"services": {guest.UNIT: {"networks": {"app": {}, guest.NETWORK: {"ipv4_address": APPROVED["identity"]}},
                                            "environment": environment}},
                  "networks": {guest.NETWORK: {"ipam": {"config": [{"subnet": APPROVED["subnet"], "gateway": APPROVED["adapter"]}]}}}}
        identity = {"Id": instance, "Name": "/fixture-identity",
                    "Config": {"Env": [f"{key}={value}" for key, value in environment.items()]},
                    "HostConfig": {"ExtraHosts": [f"smtp.gmail.com:{APPROVED['adapter']}"]},
                    "NetworkSettings": {"Networks": {project + "_app": {}, name: {
                        "NetworkID": bridge, "IPAddress": APPROVED["identity"], "IPPrefixLen": 29}}}}
        network = {"Id": bridge, "Name": name, "Driver": "bridge", "Scope": "local",
                   "Internal": True, "EnableIPv4": True, "EnableIPv6": False, "Attachable": False,
                   "IPAM": {"Config": [{"Subnet": APPROVED["subnet"], "Gateway": APPROVED["adapter"]}]},
                   "Containers": {instance: {"Name": "fixture-identity", "IPv4Address": APPROVED["identity"] + "/29",
                                             "IPv6Address": ""}}}
        return config, identity, network, SimpleNamespace(PROJECT=project, DOCKER=("synthetic",),
                                                          run=Mock(return_value=json.dumps([network])))

    def test_network_membership_is_current_identity_only_and_exact(self):
        for mutation in (None, "peer", "address", "bridge", "alias", "env", "port", "not-internal"):
            with self.subTest(mutation=mutation):
                config, identity, network, api = self.network_fixture()
                if mutation == "peer":
                    network["Containers"]["other"] = {}
                elif mutation == "address":
                    network["Containers"][identity["Id"]]["IPv4Address"] = "10.222.0.3/29"
                elif mutation == "bridge":
                    identity["NetworkSettings"]["Networks"]["synthetic_gmail-smtp"]["NetworkID"] = "c" * 64
                elif mutation == "alias":
                    identity["HostConfig"]["ExtraHosts"].append("smtp.gmail.com:10.222.0.3")
                elif mutation == "env":
                    identity["Config"]["Env"].append("roomscanner_identity_mail_enabled=false")
                elif mutation == "port":
                    identity["HostConfig"]["PortBindings"] = {"587/tcp": [{}]}
                elif mutation == "not-internal":
                    network["Internal"] = False
                api.run.return_value = json.dumps([network])
                call = lambda: guest.verify_network(api, SimpleNamespace(gmail_mode="enabled"), config, identity)
                if mutation is None:
                    call()
                else:
                    with self.assertRaises(RuntimeError):
                        call()

    def test_restore_ordinary_refuses_a_residual_workload_but_does_not_remove_network(self):
        name = "synthetic_gmail-smtp"
        identity = {"NetworkSettings": {"Networks": {}}, "HostConfig": {"ExtraHosts": []}}
        stack = SimpleNamespace(gmail_mode="ordinary")
        api = SimpleNamespace(PROJECT="synthetic", DOCKER=("synthetic",), run=Mock())
        api.run.return_value = ""
        guest.verify_network(api, stack, {}, identity, verify_detached=True)
        for peers in ({}, {"foreign": {}}):
            api.run.side_effect = [name, json.dumps([{
                "Name": name, "Internal": True, "Driver": "bridge", "Containers": peers}])]
            if peers:
                with self.assertRaises(RuntimeError):
                    guest.verify_network(api, stack, {}, identity, verify_detached=True)
            else:
                guest.verify_network(api, stack, {}, identity, verify_detached=True)
        self.assertTrue(all(call.args[2] in ("ls", "inspect") for call in api.run.call_args_list))
    def runtime_fixture(self, identity_hash="a" * 64, running=True, absent=False):
        runtime = guest.Runtime(Mock(), Mock(), {}, Mock(), Mock(), Mock(), Mock())
        runtime.checkpoint = {"images": {}, "fixture": False}
        probes = {key: Mock() for key in ("disabled", "enabled")}
        for mode, probe in probes.items():
            probe._configuration.return_value = {"services": {}}
            probe._hashes.return_value = {guest.UNIT: "a" * 64 if mode == "disabled" else "b" * 64,
                                         "commerce-service": "c" * 64}
            probe.stack.image_overlay.return_value = {}
            probe._overlay.return_value = {}
        identity = None if absent else {"Config": {"Labels": {"com.docker.compose.config-hash": identity_hash}},
                                        "State": {"Running": running}}
        probes["disabled"].stack.inspect.side_effect = lambda unit, **_: identity if unit == guest.UNIT else {}
        runtime._bind = Mock(side_effect=lambda mode: probes[mode])
        runtime.verify = Mock()
        runtime.replace = Mock()
        return runtime, probes

    def test_recovery_reuses_prior_healthy_identity_without_recreation(self):
        runtime, probes = self.runtime_fixture()
        runtime.verify_recoverable("disabled", "enabled")
        runtime.restore("disabled")
        runtime.verify.assert_called_with("disabled")
        runtime.replace.assert_not_called()
        probes["disabled"]._configuration_unit.assert_called()

    def test_recovery_refuses_unrelated_failure_and_unknown_identity_hash(self):
        for mutation in ("other-hash", "identity-hash", "prior-health"):
            with self.subTest(mutation=mutation):
                runtime, probes = self.runtime_fixture("f" * 64 if mutation == "identity-hash" else "a" * 64)
                if mutation == "other-hash":
                    probes["enabled"]._hashes.return_value["commerce-service"] = "f" * 64
                elif mutation == "prior-health":
                    runtime.verify.side_effect = RuntimeError("fixture")
                with self.assertRaises(RuntimeError):
                    runtime.verify_recoverable("disabled", "enabled")
                runtime.replace.assert_not_called()

    def test_recovery_owns_only_missing_or_exact_candidate_identity(self):
        for absent in (True, False):
            with self.subTest(absent=absent):
                runtime, probes = self.runtime_fixture("b" * 64, running=False, absent=absent)
                runtime.verify_recoverable("disabled", "enabled")
                runtime.restore("disabled")
                runtime.replace.assert_called_once_with("disabled")
                if not absent:
                    self.assertTrue(probes["enabled"]._configuration_unit.call_args.kwargs["failed_candidate"])

class Dispatch(unittest.TestCase):
    def setUp(self):
        self.fixture = fixtures.EntryTests()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.fixture.target.pop("rehearsal")
        self.fixture.target["gmail_smtp"] = APPROVED.copy()
        self.request = self.fixture.config / caller.REQUEST

    def test_local_mode_without_protected_descriptor_cannot_apply(self):
        records = self.fixture.read_record
        with patch.object(guest, "Runtime") as runtime:
            with self.assertRaises(Held):
                self.fixture.command(["--gmail-smtp-config", "apply"], operator=True)
        records.assert_called_once_with(self.request)
        runtime.return_value.replace.assert_not_called()
        self.fixture.assert_no_ordinary_mutation()

    def test_migrated_lineage_holds_before_gmail_and_ordinary_dispatch(self):
        self.fixture.target["retired_trust"] = {"synthetic": True}
        with patch.object(fixtures.deploy, "verify_migrated_lineage",
                          side_effect=RuntimeError("historical trust held")) as trust, \
             patch.object(guest, "Runtime") as runtime:
            modes = [["--gmail-smtp-config", action] for action in ("apply", "recover")]
            modes += list(self.fixture.ordinary_modes())
            for args in modes:
                with self.subTest(args=args), self.assertRaisesRegex(RuntimeError, "historical trust held"):
                    self.fixture.command(args, operator=True)
                trust.assert_called_with(self.fixture.state / "active.json", self.fixture.target)
            self.assertEqual(trust.call_count, len(modes))
        runtime.assert_not_called()
        self.fixture.read_record.assert_not_called()
        self.fixture.assert_no_ordinary_mutation()

    def test_trust_preflight_refuses_any_gmail_enrollment_or_request(self):
        with patch.object(fixtures.deploy, "verify_migrated_lineage") as trust:
            with self.assertRaisesRegex(RuntimeError, "Gmail configuration enrollment"):
                self.fixture.command(["--retired-trust-preflight"])
            self.fixture.target.pop("gmail_smtp")
            for path in (self.fixture.state / caller.STATE, self.request):
                path.touch()
                try:
                    with self.subTest(path=path.name), self.assertRaisesRegex(
                            RuntimeError, "Gmail configuration enrollment"):
                        self.fixture.command(["--retired-trust-preflight"])
                finally:
                    path.unlink()
        trust.assert_not_called()
        self.fixture.read_record.assert_not_called()
        self.fixture.assert_no_ordinary_mutation()

    def test_successful_migrated_lineage_precedes_gmail_operator(self):
        self.fixture.target["retired_trust"] = {"synthetic": True}
        self.request.touch()
        self.fixture.read_record.side_effect = None
        self.fixture.read_record.return_value = selection("ordinary", "disabled")
        steps = []
        with patch.object(fixtures.deploy, "verify_migrated_lineage",
                          side_effect=lambda *_: steps.append("trust")), \
             patch.object(guest, "Runtime"), patch.object(caller, "Caller") as operator:
            operator.return_value.apply.side_effect = lambda: steps.append("operator")
            self.fixture.command(["--gmail-smtp-config", "apply"], operator=True)
        self.assertEqual(steps, ["trust", "operator"])
        self.fixture.assert_no_ordinary_mutation()

    def test_existing_other_configuration_holds_refuse_gmail_dispatch(self):
        for name in ("engagement-config.pending", "google-oauth-config.pending"):
            marker = self.fixture.state / name
            marker.touch()
            try:
                with self.assertRaises(RuntimeError):
                    self.fixture.command(["--gmail-smtp-config", "apply"], operator=True)
            finally:
                marker.unlink()
        self.fixture.read_record.assert_not_called()
        self.fixture.assert_no_ordinary_mutation()

    def test_root_request_blocks_every_ordinary_and_rehearsal_mode(self):
        self.request.touch()
        for args in [*self.fixture.ordinary_modes(), ["--rehearsal", "begin"]]:
            with self.subTest(args=args), self.assertRaises(RuntimeError):
                self.fixture.command(args)
        self.fixture.read_record.assert_not_called()
        self.fixture.assert_no_ordinary_mutation()

    def test_enrolled_missing_state_holds_instead_of_forgetting_selection(self):
        with self.assertRaisesRegex(RuntimeError, "enrolled Gmail configuration state is missing"):
            self.fixture.command(["--current"])
        self.fixture.assert_no_ordinary_mutation()

    def test_unenrolled_existing_ordinary_entrypoint_unchanged(self):
        self.fixture.target.pop("gmail_smtp")
        self.assertEqual(self.fixture.command(["--current"]).strip(), REVISION)
        self.fixture.current.assert_called_once()
        self.fixture.read_record.assert_not_called()

    @staticmethod
    def settled_selection(mode):
        if mode == "enabled":
            return caller.settled(selection("disabled", "enabled"), mode)
        return caller.settled(selection("ordinary", "disabled"), mode)

    def test_settled_gmail_selection_preserved_by_current_retention_and_signed_release(self):
        for mode in ("disabled", "enabled"):
            with self.subTest(mode=mode):
                record = self.settled_selection(mode)
                selected = Mock(name=f"{mode}-stack")

                def build_stack(*_, gmail_mode="ordinary"):
                    return self.fixture.stack if gmail_mode == "ordinary" else selected

                def render(_, stack_for, modes, approved):
                    self.assertEqual(approved, APPROVED)
                    self.assertEqual(modes, (mode,))
                    self.assertIs(stack_for(mode), selected)
                    return {mode: ({}, DIGESTS[mode], {})}

                # All workload and network calls are replaced by the EntryTests fixture.
                # The post-transaction browser check is also mocked for offline execution.
                self.fixture.load.return_value = ("b" * 40, REVISION, {})
                self.fixture.transact.return_value = []
                with (
                    patch.object(caller.Enrollment, "read", return_value=record),
                    patch.object(guest, "render_pair", side_effect=render) as proof,
                    patch.object(fixtures.deploy, "Stack", side_effect=build_stack) as stack,
                    patch.object(fixtures.deploy, "browser_search_status", return_value="synthetic"),
                ):
                    state, journal = self.fixture.state / "active.json", self.fixture.state / "pending.json"
                    self.assertEqual(self.fixture.command(["--current"]).strip(), REVISION)
                    self.fixture.current.assert_called_with(selected, state, journal, selected.config.return_value)
                    self.fixture.command(["--retain", "apply"])
                    self.fixture.retain.assert_called_with(selected, state, journal, self.fixture.inbox,
                                                          preview=False, target=self.fixture.target)
                    bundle = self.fixture.inbox / ("b" * 40)
                    self.fixture.command(["--source-sha", "b" * 40, "--bundle", str(bundle)])
                    self.fixture.load.assert_called_with(bundle, self.fixture.target, "b" * 40)
                    self.fixture.transact.assert_called_with(selected, state, journal, "b" * 40, REVISION,
                                                             {}, selected.config.return_value)
                    self.assertEqual(proof.call_count, 3)
                    self.assertEqual([call.kwargs for call in stack.call_args_list], [{"gmail_mode": mode}] * 3)
                self.fixture.read_record.assert_not_called()
                self.fixture.engagement.assert_not_called()
                self.fixture.google.assert_not_called()

    def test_selected_gmail_protected_configuration_drift_holds_ordinary_dispatch(self):
        for mode in ("disabled", "enabled"):
            record = self.settled_selection(mode)
            with (
                patch.object(caller.Enrollment, "read", return_value=record),
                patch.object(guest, "render_pair", return_value={mode: ({}, "f" * 64, {})}),
            ):
                for args in self.fixture.ordinary_modes():
                    with self.subTest(mode=mode, args=args), self.assertRaisesRegex(
                            RuntimeError, "accepted Gmail protected configuration changed"):
                        self.fixture.command(args)
        self.fixture.assert_no_ordinary_mutation()
        self.fixture.read_record.assert_not_called()

    def test_selected_gmail_refuses_unrelated_configuration_even_without_drift(self):
        actions = [["--google-oauth-config", action] for action in ("apply", "revert", "reconcile")]
        actions += [["--engagement-config", action] for action in ("apply", "revert")]
        for mode in ("disabled", "enabled"):
            record = self.settled_selection(mode)
            with (
                patch.object(caller.Enrollment, "read", return_value=record),
                patch.object(guest, "render_pair", return_value={mode: ({}, DIGESTS[mode], {})}),
            ):
                for args in actions:
                    with self.subTest(mode=mode, args=args), self.assertRaisesRegex(
                            RuntimeError, "selected Gmail configuration requires separate reviewed maintenance coordination"):
                        self.fixture.command(args)
        self.fixture.assert_no_ordinary_mutation()
        self.fixture.read_record.assert_not_called()

    def test_local_dispatch_selects_only_matching_configuration_mode(self):
        self.request.touch()
        self.fixture.read_record.return_value = selection("ordinary", "disabled")
        self.fixture.read_record.side_effect = None
        with patch.object(guest, "Runtime") as runtime, patch.object(caller, "Caller") as operator:
            for action in ("apply", "recover"):
                output = self.fixture.command(["--gmail-smtp-config", action], operator=True)
                self.assertIn("not an image deployment or mailbox receipt", output)
            operator.return_value.apply.assert_called_once()
            operator.return_value.recover.assert_called_once()
        self.fixture.assert_no_ordinary_mutation()


if __name__ == "__main__":
    unittest.main()
