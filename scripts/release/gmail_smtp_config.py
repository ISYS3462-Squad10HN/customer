"""Render-only validation of staged and separately authorized ordinary Identity SMTP selection.

No host access, state mutation, signatures, activation or deployment decisions.
Models and approved synthetic/private inputs arrive over stdin, never logged.
"""
from copy import deepcopy
import ipaddress
import json
import re
import sys

HOST = "smtp.gmail.com"
PORT = "587"
INTERFACE = "eth5"
NETWORKS = {"testing": "gmail-smtp", "production": "gmail-smtp-production"}
SYNTHETIC_NETWORKS = {"rs508-mail", "rs508-prod-mail"}
PRIVATE = tuple(ipaddress.IPv4Network(value) for value in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
SETTINGS = {
    "roomscanner.identity.mail.enabled": "false",
    "ROOMSCANNER_IDENTITY_MAIL_ENABLED": "false",
    "roomscanner.identity.mail.host": HOST,
    "ROOMSCANNER_IDENTITY_MAIL_HOST": HOST,
    "roomscanner.identity.mail.port": PORT,
    "ROOMSCANNER_IDENTITY_MAIL_PORT": PORT,
}


def need(condition):
    if not condition:
        raise ValueError("staged ordinary Gmail SMTP configuration rejected")


def _approved(settings):
    need(isinstance(settings, dict) and set(settings) == {"subnet", "identity", "adapter"})
    subnet = ipaddress.IPv4Network(settings["subnet"], strict=True)
    workload = ipaddress.IPv4Address(settings["identity"])
    adapter = ipaddress.IPv4Address(settings["adapter"])
    need((str(subnet), str(workload), str(adapter)) ==
         (settings["subnet"], settings["identity"], settings["adapter"]))
    need(subnet.prefixlen == 29 and any(subnet.subnet_of(private) for private in PRIVATE))
    need(workload != adapter and workload in subnet.hosts() and adapter in subnet.hosts())
    return subnet, workload, adapter


def _hosts(service):
    hosts = service.get("extra_hosts") or []
    need(isinstance(hosts, list) and all(isinstance(item, str) for item in hosts))
    return hosts


def _hostname(mapping):
    return mapping.split("=", 1)[0].split(":", 1)[0].rstrip(".").lower()


def _property_name(key):
    # Spring's relaxed and system-environment resolution use separator/case
    # variants (including removal of a hyphen). Reject ambiguous spellings
    # rather than attempting to reproduce its complete precedence algorithm.
    need(isinstance(key, str))
    return re.sub(r"[^a-z0-9]", "", key.lower())


CONTROLLED_KEYS = frozenset((*SETTINGS, "roomscanner.identity.sandbox-only",
                            "ROOMSCANNER_IDENTITY_SANDBOX_ONLY"))
CONTROLLED_NAMES = {_property_name(key) for key in CONTROLLED_KEYS}
PROFILE_ALIASES = {"SPRING_PROFILES_ACTIVE", "spring.profiles.active"}
JVM_ALIASES = {"JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "JAVA_OPTS"}
JVM_NAMES = {_property_name(key) for key in JVM_ALIASES}
# The reviewed images run the normal Java entrypoint. Preserve ordinary heap,
# GC and CPU tuning, but not opaque arguments, external argument files, agents,
# config properties, or custom startup commands in a disabled-stage proof.
JVM_TUNING = re.compile(
    r"(?:-Xm[sx][0-9]+[kKmMgG]?|-XX:MaxRAMPercentage=[0-9]+(?:\.[0-9]+)?|"
    r"-XX:\+UseSerialGC|-XX:ActiveProcessorCount=[0-9]+|"
    r"-XX:TieredStopAtLevel=[0-9]+|-XX:ReservedCodeCacheSize=[0-9]+[kKmMgG]?)"
)
CONFIG_CARRIERS = (
    "springapplicationjson", "springconfig", "springcloudconfig",
    "springcloudbootstrap", "springmainsources", "springmainenvironmentprefix",
    "loaderpath", "loaderhome", "loaderconfig", "loaderargs", "loadermain",
)
MAIL_ENABLE_NAME = "roomscanneridentitymailenabled"
MAIL_ENABLE_KEYS = ("roomscanner.identity.mail.enabled", "ROOMSCANNER_IDENTITY_MAIL_ENABLED")


def _ordinary(config, *, mail_enabled=False):
    identity = config["services"]["identity-service"]
    env = identity["environment"]
    need(isinstance(env, dict) and not identity.get("network_mode"))
    need(not (set(config["networks"]) & SYNTHETIC_NETWORKS) and
         not (set(identity["networks"]) & SYNTHETIC_NETWORKS))
    for key, value in env.items():
        name = _property_name(key)
        if name in CONTROLLED_NAMES:
            need(key in CONTROLLED_KEYS)
            if name == "roomscanneridentitysandboxonly":
                need(isinstance(value, str) and value.lower() == "false")
            if name == MAIL_ENABLE_NAME:
                expected = "true" if mail_enabled else "false"
                need(isinstance(value, str) and value.lower() == expected)
        if name.startswith(("roomscanneridentitysandboxkey", "roomscanneridentitysandboxemails")):
            need(value in (None, ""))
        need(not name.startswith(CONFIG_CARRIERS))
        if name.startswith("springprofiles"):
            need(key in PROFILE_ALIASES and value in ("local", "default"))
        if name in JVM_NAMES:
            need(key in JVM_ALIASES and isinstance(value, str) and
                 all(JVM_TUNING.fullmatch(arg) for arg in value.split()))
        if name == "springcloudinetutilsignoredinterfaces":
            need(key == "SPRING_CLOUD_INETUTILS_IGNOREDINTERFACES")
    need(env.get("SPRING_CLOUD_INETUTILS_IGNOREDINTERFACES") == "eth[1-9][0-9]*")
    # Do not infer the effect of another application entrypoint or opaque
    # configuration mounts. The ordinary reviewed model uses the image's
    # fixed entrypoint and its one read-only Kafka CA location.
    need(all(identity.get(key) is None for key in ("command", "entrypoint", "working_dir")))
    need(not any(identity.get(key) for key in ("configs", "secrets", "volumes_from", "post_start", "pre_stop")))
    for volume in identity.get("volumes", []):
        need(volume.get("target") == "/etc/roomscanner/kafka-tls" and volume.get("read_only") is True)
    return identity

def validate_transition(before, after, scope, approved):
    """Permit only the exact normal-mode *disabled* Identity overlay delta."""
    need(scope in NETWORKS)
    network = NETWORKS[scope]
    subnet, workload, adapter = _approved(approved)
    identity, candidate = _ordinary(before), _ordinary(after)
    need(not any(name in before["networks"] for name in NETWORKS.values()))
    need(not any(name in after["networks"] for name in NETWORKS.values() if name != network))
    need(all(_hostname(host) != HOST for service in before["services"].values() for host in _hosts(service)))
    need(all(not isinstance(attachment, dict) or attachment.get("interface_name") != INTERFACE
             for attachment in identity["networks"].values()))
    for other in before["networks"].values():
        for item in (other.get("ipam") or {}).get("config", []):
            if item.get("subnet"):
                old = ipaddress.ip_network(item["subnet"])
                need(old.version != 4 or not subnet.overlaps(old))
    bridge = after["networks"][network]
    need(set(bridge) <= {"name", "internal", "external", "attachable", "driver", "driver_opts",
                         "enable_ipv4", "enable_ipv6", "ipam"})
    need(bridge.get("name") == f"{before['name']}_{network}" and bridge.get("internal") is True and
         not bridge.get("external") and not bridge.get("attachable") and not bridge.get("driver_opts") and
         bridge.get("driver", "bridge") == "bridge" and bridge.get("enable_ipv4", True) is True and
         not bridge.get("enable_ipv6"))
    ipam = bridge["ipam"]
    need(set(ipam) <= {"driver", "config"} and ipam.get("driver", "default") == "default" and
         ipam["config"] == [{"subnet": str(subnet), "gateway": str(adapter)}])
    # Preserve the full before model (including image references, existing
    # OAuth/Stripe/data boundaries and all unrelated settings). Only the six
    # disabled/fixed mail values and one Identity attachment/mapping change.
    expected = deepcopy(before)
    expected_identity = expected["services"]["identity-service"]
    expected_identity["networks"][network] = {"interface_name": INTERFACE, "ipv4_address": str(workload)}
    expected_identity["environment"].update(SETTINGS)
    expected_hosts = _hosts(identity) + [f"{HOST}={adapter}"]
    need(sorted(_hosts(candidate)) == sorted(expected_hosts))
    expected_identity["extra_hosts"] = _hosts(candidate)  # Compose may order host mappings differently.
    expected["networks"][network] = bridge
    need(after == expected)


def validate_complete_sender(env):
    # Use the existing Identity settings only. A disabled stage may safely
    # have no sender yet, while Gmail activation requires both authentication
    # values and the other existing mandatory sender fields. The application
    # remains authoritative for sender syntax, TLS and authenticating to Gmail.
    for field in ("client-hostname", "from", "portal-origin", "username", "password"):
        keys = (f"roomscanner.identity.mail.{field}",
                f"ROOMSCANNER_IDENTITY_MAIL_{field.replace('-', '_').upper()}")
        normalized = _property_name(keys[0])
        present = {key: value for key, value in env.items() if _property_name(key) == normalized}
        need(present and set(present) <= set(keys))
        values = list(present.values())
        need(all(isinstance(value, str) and value.strip() and value == values[0]
                 for value in values))


def validate_activation_pair(base, disabled, enabled, scope, approved):
    """Prove the exact reversible mail flag selection for a later protected caller.

    The caller must supply the reviewed base and disabled configuration models
    from its existing protected state, not reconstruct approval from a current
    environment. Never persist raw model values or log them as proof. This is
    not a caller, selector, renderer, authorization or live verification.
    """
    validate_transition(base, disabled, scope, approved)
    identity = _ordinary(enabled, mail_enabled=True)
    env = identity["environment"]
    validate_complete_sender(env)
    # Change only the existing logical enable switch (both Compose aliases).
    # All approved sender settings, image references, private attachments and
    # other configuration remain identical; the caller may use the same pair
    # to verify exact restoration of the previously accepted disabled model.
    expected = deepcopy(disabled)
    settings = expected["services"]["identity-service"]["environment"]
    settings.update(dict.fromkeys(MAIL_ENABLE_KEYS, "true"))
    need(enabled == expected)

def main(args):
    try:
        need(len(args) == 1)
        payload = json.load(sys.stdin)
        need(isinstance(payload, dict) and set(payload) == {"before", "after", "approved"})
        validate_transition(payload["before"], payload["after"], args[0], payload["approved"])
    except (ValueError, KeyError, TypeError, AttributeError):
        print("staged ordinary Gmail SMTP configuration rejected", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
