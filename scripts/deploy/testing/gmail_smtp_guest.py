"""Reviewable Testing-only adapter for the protected Gmail configuration caller."""
import hashlib
import json
import os
import stat
from pathlib import Path
from types import SimpleNamespace

import gmail_smtp_config as guard
import gmail_smtp_caller as caller
import rehearsal_guest
from rehearsal_ledger import unique_fields

UNIT = "identity-service"
NETWORK = "gmail-smtp"


def need(value, message):
    caller.need(value, message)


def credential_group():
    """The existing ingress/retention service primary group, not a supplemental group."""
    try:
        import grp
        gid = grp.getgrnam("roomscanner-deploy").gr_gid
    except (ImportError, KeyError, OSError):
        raise RuntimeError("approved Gmail deployment group unavailable") from None
    need(type(gid) is int and gid > 0, "invalid approved Gmail deployment group")
    return gid


def credential_inputs(api, stack):
    """Validate restricted credential-carrier reads before Compose or hashing."""
    paths = [stack.directory / ".env"]
    identity = stack.directory / ".env.testing-identity"
    if api.path_present(identity):
        paths.append(identity)
    observed = {}
    for path in paths:
        api.root_chain(path.parent)
        api.secure(path, 0)
        info = path.lstat()
        mode = stat.S_IMODE(info.st_mode)
        need(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and info.st_nlink == 1 and
             ((mode in (0o400, 0o600) and (info.st_gid == 0 or info.st_gid == credential_group())) or
              (mode in (0o440, 0o640) and info.st_gid == credential_group())),
             "untrusted Gmail credential input read permissions")
        # Bind permissions and group separately from byte hashes. Identity of
        # the actual directory entry is checked through the whole observation.
        observed[path] = (info.st_dev, info.st_ino, info.st_uid, info.st_gid, mode, info.st_nlink)
    return observed


def configuration(api, stack):
    """Protected render and file identity; never log the contents or fingerprint."""
    api.root_chain(stack.directory)
    credential_snapshot = credential_inputs(api, stack)
    config = stack.config()
    need(credential_inputs(api, stack) == credential_snapshot,
         "Gmail credential input protections changed during render")
    paths = {name: stack.directory / name for name in api.COMPOSE_FILES + (
        ".env", "data/kafka-tls.sh", "data/kafka.sh", "data/postgres.sql", api.INGRESS_CONFIG)}
    if stack.engagement:
        paths.update({name: stack.directory / name for name in (api.ENGAGEMENT_COMPOSE, *api.ENGAGEMENT_ENVS)})
        paths.update({"engagement/" + name: api.ENGAGEMENT_ROOT / name
                      for name in ("event.p12", "notification.p12", "ca.crt")})
    if stack.google_oauth:
        paths[api.GOOGLE_COMPOSE] = stack.directory / api.GOOGLE_COMPOSE
    for name in stack.gmail_files:
        paths[name] = stack.directory / name
    # Preserve the already-reviewed synthetic mail truststore provenance when
    # observing an existing model; the ordinary Gmail render guard still
    # refuses this synthetic configuration. Never admit an arbitrary CA mount.
    for volume in config["services"][UNIT].get("volumes", []):
        if volume.get("target") == "/etc/roomscanner/mail/ca.p12":
            path = stack.directory / "data/rs508-mail-ca.p12"
            need(volume.get("type") == "bind" and volume.get("read_only") is True and
                 volume.get("source") == str(path), "untrusted existing Testing mail truststore")
            api.trusted_mail_store(path)
            paths["identity-mail-truststore"] = path
    identity_env = stack.directory / ".env.testing-identity"
    if api.path_present(identity_env):
        paths[identity_env.name] = identity_env
    need(credential_inputs(api, stack) == credential_snapshot,
         "Gmail credential input protections changed before hashing")

    def observed_sha(path):
        if path in credential_snapshot:
            need(credential_inputs(api, stack) == credential_snapshot,
                 "Gmail credential input protections changed before read")
        digest = api.sha(path)
        if path in credential_snapshot:
            need(credential_inputs(api, stack) == credential_snapshot,
                 "Gmail credential input protections changed during read")
        return digest

    files, controlled = {}, {}
    for name, path in paths.items():
        api.root_chain(path.parent)
        api.secure(path, 0)
        need(path.lstat().st_nlink == 1, "untrusted Gmail protected configuration file")
        files[name] = observed_sha(path)
        controlled[str(path)] = files[name]
    # Re-render after the protected input observations. The root operator
    # publishes/changes configuration only under the existing exclusive lock.
    need(credential_inputs(api, stack) == credential_snapshot,
         "Gmail credential input protections changed before re-render")
    need(stack.config() == config and credential_inputs(api, stack) == credential_snapshot and
         api.path_present(identity_env) == (identity_env.name in paths) and
         all(observed_sha(path) == files[name] for name, path in paths.items()) and
         credential_inputs(api, stack) == credential_snapshot,
         "Gmail protected configuration changed during proof")
    # Access metadata is private too. Pin it across operations, but leave
    # controlled runtime mount bytes as raw hashes for existing mount checks.
    protected = dict(files)
    for path, (_, _, owner, group, mode, _) in credential_snapshot.items():
        protected[path.name] = {"sha256": files[path.name], "owner": owner, "group": group, "mode": mode}
    # The same stack instance performs the checked operation under the lock.
    # Recheck the exact observed permissions even between proof and Compose.
    stack.gmail_credential_snapshot = credential_snapshot
    return config, rehearsal_guest.private_configuration_fingerprint(config, protected), controlled


def render_pair(api, stack_for, modes, approved):
    selected = set(modes)
    need(selected <= set(caller.MODES), "invalid Gmail configuration selection")
    required = selected | {"ordinary"}
    if "enabled" in required:
        required.add("disabled")
    snapshots = {mode: configuration(api, stack_for(mode)) for mode in required}
    base = snapshots["ordinary"][0]
    try:
        if "disabled" in snapshots:
            guard.validate_transition(base, snapshots["disabled"][0], "testing", approved)
            # Unlike the pure disabled overlay proof, a protected staged
            # selection pins the entire approved sender configuration. Require
            # complete settings before accepting that first disabled checkpoint.
            guard.validate_complete_sender(snapshots["disabled"][0]["services"][UNIT]["environment"])
        if "enabled" in snapshots:
            guard.validate_activation_pair(base, snapshots["disabled"][0], snapshots["enabled"][0],
                                           "testing", approved)
    except (ValueError, KeyError, TypeError, AttributeError):
        raise RuntimeError("protected Gmail render pair rejected") from None
    return snapshots


def guard_presence(config, selected):
    members = {name for name, service in config["services"].items()
               if NETWORK in (service.get("networks") or {})}
    hosts = [(name, entry) for name, service in config["services"].items()
             for entry in service.get("extra_hosts", []) or []
             if guard._hostname(entry) == guard.HOST]
    if selected:
        need(NETWORK in config["networks"] and members == {UNIT} and
             len(hosts) == 1 and hosts[0][0] == UNIT, "unexpected Gmail workload path")
    else:
        need(NETWORK not in config["networks"] and not members and not hosts,
             "Gmail path requires the protected selected configuration")


def verify_network(api, stack, config, identity, *, verify_detached=False):
    """Attribute the fixed private bridge to the current Identity instance only."""
    name = f"{api.PROJECT}_{NETWORK}"
    networks = identity.get("NetworkSettings", {}).get("Networks") or {}
    host_config = identity.get("HostConfig") or {}
    mappings = []
    for entry in host_config.get("ExtraHosts") or []:
        host, sep, address = entry.partition("=")
        if not sep:
            host, sep, address = entry.partition(":")
        if host.rstrip(".").lower() == guard.HOST:
            mappings.append((host, address))
    if stack.gmail_mode == "ordinary":
        need(name not in networks and not mappings, "unexpected live Gmail path")
        if verify_detached:
            # Compose may retain an unused isolated network after removing
            # its Identity attachment. Never delete it here, and never claim
            # restoration while another container remains on that bridge.
            names = api.run(*api.DOCKER, "network", "ls", "--filter", f"name=^{name}$",
                            "--format", "{{.Name}}").splitlines()
            need(names in ([], [name]), "unexpected residual Gmail network")
            if names:
                rows = json.loads(api.run(*api.DOCKER, "network", "inspect", name))
                need(len(rows) == 1 and rows[0].get("Name") == name and
                     rows[0].get("Internal") is True and rows[0].get("Driver") == "bridge" and
                     not rows[0].get("Containers"), "residual Gmail bridge still has a workload")
        return
    service = config["services"][UNIT]
    declared = config["networks"][NETWORK]["ipam"]["config"][0]
    address = service["networks"][NETWORK]["ipv4_address"]
    subnet, gateway = declared["subnet"], declared["gateway"]
    configured = {f"{api.PROJECT}_{network}" for network in service["networks"]}
    need(set(networks) == configured and mappings == [(guard.HOST, gateway)] and
         not host_config.get("PortBindings") and
         not any((identity.get("NetworkSettings", {}).get("Ports") or {}).values()),
         "unexpected live Gmail workload layout")
    actual = {}
    for field in identity.get("Config", {}).get("Env") or []:
        key, sep, value = field.partition("=")
        if sep and guard._property_name(key).startswith("roomscanneridentitymail"):
            need(key not in actual, "ambiguous running Gmail setting")
            actual[key] = value
    expected = {key: value for key, value in service["environment"].items()
                if guard._property_name(key).startswith("roomscanneridentitymail") and value is not None}
    need(actual == expected, "running Gmail settings differ from the protected model")
    rows = json.loads(api.run(*api.DOCKER, "network", "inspect", name))
    need(len(rows) == 1, "unexpected live Gmail bridge count")
    network = rows[0]
    peers = network.get("Containers") or {}
    endpoint = networks[name]
    options = network.get("Options") or {}
    defaults = {"com.docker.network.enable_ipv4": "true", "com.docker.network.enable_ipv6": "false"}
    need(isinstance(options, dict) and all(defaults.get(key) == value for key, value in options.items()) and
         network.get("Name") == name and network.get("Driver") == "bridge" and network.get("Scope") == "local" and
         network.get("Internal") is True and network.get("EnableIPv4", True) is True and
         not network.get("EnableIPv6") and not network.get("Attachable") and
         len(network.get("IPAM", {}).get("Config") or []) == 1 and
         network["IPAM"]["Config"][0].get("Subnet") == subnet and
         network["IPAM"]["Config"][0].get("Gateway") == gateway,
         "unexpected live Gmail bridge configuration")
    instance = identity.get("Id")
    need(isinstance(instance, str) and caller.DIGEST.fullmatch(instance) and
         isinstance(network.get("Id"), str) and caller.DIGEST.fullmatch(network["Id"]) and
         set(peers) == {instance} and peers[instance].get("Name") == identity.get("Name", "").removeprefix("/") and
         peers[instance].get("IPv4Address") == f"{address}/29" and not peers[instance].get("IPv6Address") and
         endpoint.get("NetworkID") == network["Id"] and endpoint.get("IPAddress") == address and
         endpoint.get("IPPrefixLen") == 29, "unexpected live Gmail bridge peer")


def checkpoint_digest(checkpoint):
    """Bind the exact accepted receipt identity across restarts, never log it."""
    return hashlib.sha256(json.dumps(checkpoint, sort_keys=True, separators=(",", ":"),
                                     allow_nan=False).encode("utf-8")).hexdigest()

class AcceptedProbe(rehearsal_guest.GuestRuntime):
    """Reuse the reviewed signed image and effective runtime checks, not its lifecycle."""

    def _configuration(self):
        self.require_exclusive()
        config, fingerprint, self._controlled_files = configuration(self.api, self.stack)
        need(fingerprint == self.enrollment.settings["configuration_sha256"],
             "Gmail protected configuration no longer matches")
        return config

    def verify_checkpoint(self, checkpoint):
        need(self.active_checkpoint() == checkpoint, "signed Gmail baseline changed")
        config = self._configuration()
        for unit, image in checkpoint["images"].items():
            self._image(image, unit, checkpoint, tag=f"roomscanner/{unit}:testing-{image[7:]}")
        self._verify_effective_configuration(checkpoint, config)
        self.api.verify_recovery(self.stack, checkpoint["images"], config, checkpoint["fixture"])
        verify_network(self.api, self.stack, config, self.stack.inspect(UNIT), verify_detached=True)
        self._verify_effective_configuration(checkpoint, self._configuration())


class Runtime:
    def __init__(self, api, stack_for, target, state_file, journal_file, enrollment, require_exclusive):
        self.api, self.stack_for, self.target = api, stack_for, target
        self.state_file, self.journal_file, self.enrollment = state_file, journal_file, enrollment
        self.require_exclusive = require_exclusive
        self.probe = self.checkpoint = None
        self.snapshots = {}
        self.restore_needed = True
        self.recovery_modes = None

    def _bind(self, mode):
        self.require_exclusive()
        stack = self.stack_for(mode)
        _, digest, _ = self.snapshots[mode]
        if self.probe is None:
            self.api.secure(self.state_file, os.geteuid())
            revision = json.loads(self.state_file.read_text(encoding="utf-8"),
                                  object_pairs_hook=unique_fields).get("revision")
            need(isinstance(revision, str) and caller.REV.fullmatch(revision), "invalid signed Gmail baseline")
            settings = SimpleNamespace(settings={"configuration_revision": revision,
                                                 "configuration_sha256": digest})
            self.probe = AcceptedProbe(self.api, stack, self.target, self.state_file, self.journal_file,
                                       settings, {}, self.require_exclusive)
        else:
            self.probe.stack = stack
            self.probe.enrollment.settings["configuration_sha256"] = digest
        return self.probe

    def prove(self, before, after):
        self.require_exclusive()
        self.snapshots = render_pair(self.api, self.stack_for, (before, after), self.enrollment.approved)
        probe = self._bind(before)
        checkpoint = probe.active_checkpoint()
        need(self.checkpoint is None or checkpoint == self.checkpoint, "signed Gmail checkpoint changed")
        self.checkpoint = checkpoint
        return {"revision": checkpoint["revision"], "checkpoint": checkpoint_digest(checkpoint),
                "before": self.snapshots[before][1],
                "after": self.snapshots[after][1]}

    def verify(self, mode):
        self._bind(mode).verify_checkpoint(self.checkpoint)

    def replace(self, mode):
        probe = self._bind(mode)
        need(probe.active_checkpoint() == self.checkpoint, "signed Gmail checkpoint changed before replacement")
        image = self.checkpoint["images"][UNIT]
        probe._image(image, UNIT, self.checkpoint, tag=f"roomscanner/{UNIT}:testing-{image[7:]}")
        need(probe._overlay() == probe.stack.image_overlay(self.checkpoint["images"], self.checkpoint["fixture"]),
             "signed Gmail image overlay changed before replacement")
        probe._configuration()  # Recheck the pinned private input protections immediately before replacement.
        probe.stack.compose("up", "-d", "--no-deps", "--no-build", "--pull", "never", "--force-recreate",
                            UNIT, overlay=True, timeout=180)

    def verify_recoverable(self, before, after):
        # The only permitted interrupted operation was Identity, under an
        # already confirmed durable mutation intent for this exact pair.
        self.recovery_modes = (before, after)
        before_probe = self._bind(before)
        before_config = before_probe._configuration()
        before_hashes = before_probe._hashes(self.checkpoint, before_config)
        after_probe = self._bind(after)
        after_config = after_probe._configuration()
        after_hashes = after_probe._hashes(self.checkpoint, after_config)
        need(set(before_hashes) == set(after_hashes) and
             all(before_hashes[key] == after_hashes[key] for key in before_hashes if key != UNIT),
             "unrelated Gmail runtime change is not recoverable")
        base = self._bind(before)
        before_config = base._configuration()
        expected_overlay = base.stack.image_overlay(self.checkpoint["images"], self.checkpoint["fixture"])
        need(base._overlay() == expected_overlay, "signed Gmail image overlay changed")
        for unit, digest in before_hashes.items():
            if unit == UNIT:
                continue
            base._configuration_unit(self.checkpoint, before_config, unit, digest, base.stack.inspect(unit))
        current = base.stack.inspect(UNIT, allow_absent=True)
        if current is None:
            self.restore_needed = True
            return
        digest = (current.get("Config", {}).get("Labels") or {}).get("com.docker.compose.config-hash")
        if digest == before_hashes[UNIT] and current["State"].get("Running") is True:
            # Do not recreate an already-running prior image to conceal drift
            # or a failed unrelated dependent-route check.
            self.verify(before)
            self.restore_needed = False
            return
        if digest == before_hashes[UNIT]:
            base._configuration_unit(self.checkpoint, before_config, UNIT, digest, current, allow_stopped=True)
        else:
            need(digest == after_hashes[UNIT], "unrelated Identity configuration drift")
            candidate = self._bind(after)
            candidate._configuration_unit(self.checkpoint, candidate._configuration(), UNIT, digest, current,
                                          failed_candidate=True)
        self.restore_needed = True

    def restore(self, mode):
        need(self.recovery_modes is not None and self.recovery_modes[0] == mode, "missing Gmail recovery proof")
        self.verify_recoverable(*self.recovery_modes)
        if self.restore_needed:
            self.replace(mode)
