"""Render-only validation of a staged, disabled ordinary Identity SMTP transition.

No host access, state mutation, signatures, activation or deployment decisions.
Models and approved synthetic/private inputs arrive over stdin, never logged.
"""
from copy import deepcopy
import ipaddress
import json
import sys

HOST = "smtp.gmail.com"
PORT = "587"
INTERFACE = "eth5"
NETWORKS = {"testing": "gmail-smtp", "production": "gmail-smtp-production"}
SYNTHETIC_NETWORKS = {"rs508-mail", "rs508-prod-mail"}
SYNTHETIC_TRUSTSTORE = "/etc/roomscanner/mail/ca.p12"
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


def _ordinary(config):
    identity = config["services"]["identity-service"]
    env = identity["environment"]
    need(isinstance(env, dict) and not identity.get("network_mode"))
    need(not (set(config["networks"]) & SYNTHETIC_NETWORKS) and
         not (set(identity["networks"]) & SYNTHETIC_NETWORKS))
    for key in ("roomscanner.identity.sandbox-only", "ROOMSCANNER_IDENTITY_SANDBOX_ONLY",
                "roomscanner.identity.mail.enabled", "ROOMSCANNER_IDENTITY_MAIL_ENABLED"):
        need(str(env.get(key, "false")).lower() == "false")
    need(not env.get("SPRING_APPLICATION_JSON"))
    # Keep the reviewed primary discovery interface. Neither command nor JVM
    # options may override the disabled mail or ordinary/synthetic selection.
    need(env.get("SPRING_CLOUD_INETUTILS_IGNOREDINTERFACES") == "eth[1-9][0-9]*")
    for value in (identity.get("command"), identity.get("entrypoint"), env.get("JAVA_TOOL_OPTIONS"),
                  env.get("JDK_JAVA_OPTIONS"), env.get("_JAVA_OPTIONS")):
        rendered = str(value).lower()
        need(not any(fragment in rendered for fragment in ("roomscanner.identity.mail",
                 "roomscanner_identity_mail", "roomscanner.identity.sandbox-only",
                 "roomscanner_identity_sandbox_only", SYNTHETIC_TRUSTSTORE)))
    need(not any(volume.get("target") == SYNTHETIC_TRUSTSTORE for volume in identity.get("volumes", [])))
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
