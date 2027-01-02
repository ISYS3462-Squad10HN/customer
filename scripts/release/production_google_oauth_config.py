"""Validate the rendered normal Production Google-only bridge without host access."""
from copy import deepcopy
import ipaddress
import json
import sys

NETWORK = "google-oauth-production"
INTERFACE = "eth4"
HOST = "oauth2.googleapis.com"
PRIVATE = tuple(ipaddress.IPv4Network(value) for value in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))


def need(condition):
    if not condition:
        raise ValueError("Production Google OAuth configuration rejected")


def approved_bridge(subnet_value, workload_value, adapter_value):
    subnet = ipaddress.IPv4Network(subnet_value, strict=True)
    workload = ipaddress.IPv4Address(workload_value)
    adapter = ipaddress.IPv4Address(adapter_value)
    need(str(subnet) == subnet_value and str(workload) == workload_value and str(adapter) == adapter_value)
    need(subnet.prefixlen == 29 and any(subnet.subnet_of(private) for private in PRIVATE))
    need(workload != adapter and workload in subnet.hosts() and adapter in subnet.hosts())
    return subnet, workload, adapter


def validate(config, subnet_value, workload_value, adapter_value):
    subnet, workload, adapter = approved_bridge(subnet_value, workload_value, adapter_value)
    services = config["services"]
    networks = config["networks"]
    identity = services["identity-service"]
    bridge = networks[NETWORK]
    members = {name for name, service in services.items() if NETWORK in (service.get("networks") or {})}
    need(members == {"identity-service"} and set(identity["networks"]) == {"vm-link", NETWORK})
    need(not identity.get("network_mode"))
    # Keep the ordinary primary attachment unchanged; the new bridge cannot claim its interface.
    need(identity["networks"]["vm-link"] in (None, {}))
    need(bridge.get("internal") is True and not bridge.get("external") and not bridge.get("attachable"))
    # This checks the rendered model, not Docker's live inspection metadata. Do not
    # allow operator-supplied driver options merely because an engine reports defaults.
    need(bridge.get("driver", "bridge") == "bridge" and not bridge.get("driver_opts"))
    need(not bridge.get("enable_ipv6") and bridge.get("enable_ipv4", True))
    ipam = bridge["ipam"]
    need(set(ipam) <= {"driver", "config"} and ipam.get("driver", "default") == "default")
    need(ipam["config"] == [{"subnet": str(subnet), "gateway": str(adapter)}])
    need(identity["networks"][NETWORK] == {"interface_name": INTERFACE, "ipv4_address": str(workload)})
    need(identity.get("extra_hosts") == [f"{HOST}={adapter}"])
    for name, service in services.items():
        if name != "identity-service":
            hosts = service.get("extra_hosts") or []
            need(isinstance(hosts, list))
            for entry in hosts:
                # Compose normally uses '='; reject the same host in any alias spelling.
                need(isinstance(entry, str) and entry.split("=", 1)[0].split(":", 1)[0].rstrip(".").lower() != HOST)
    for name, network in networks.items():
        if name != NETWORK:
            for item in (network.get("ipam") or {}).get("config", []):
                if item.get("subnet"):
                    other = ipaddress.ip_network(item["subnet"])
                    need(other.version != 4 or not subnet.overlaps(other))



def validate_disabled_transition(before, after, approved, gmail=None):
    """Render-only Google addition; an existing Gmail stage needs its own proof."""
    # Reuse the ordinary disabled-configuration boundary of the already reviewed
    # Gmail stage. The legacy single-model Google check remains standalone.
    import gmail_smtp_config as mail

    need(isinstance(approved, dict) and set(approved) == {"subnet", "identity", "adapter"})
    subnet, workload, adapter = approved_bridge(approved["subnet"], approved["identity"], approved["adapter"])
    identity, candidate = mail._ordinary(before), mail._ordinary(after)
    for service in (identity, candidate):
        env = service["environment"]
        for key in ("roomscanner.identity.sso.enabled", "roomscanner.identity.mail.enabled"):
            need(env.get(key) == "false")
        for key, value in env.items():
            if mail._property_name(key) == "roomscanneridentityssoenabled":
                need(key in ("roomscanner.identity.sso.enabled", "ROOMSCANNER_IDENTITY_SSO_ENABLED")
                     and value == "false")

    smtp = mail.NETWORKS["production"]
    mail_roles = set(mail.NETWORKS.values())
    declared = mail_roles & set(before["networks"])
    members = {(name, role) for name, service in before["services"].items()
               for role in mail_roles & set(service.get("networks") or {})}
    mappings = [(name, host) for name, service in before["services"].items()
                for host in mail._hosts(service) if mail._hostname(host) == mail.HOST]
    allowed = {"vm-link"}
    if gmail is not None:
        need(isinstance(gmail, dict) and set(gmail) == {"before", "approved"})
        mail.validate_transition(gmail["before"], before, "production", gmail["approved"])
        need(declared == {smtp} and members == {("identity-service", smtp)}
             and mappings == [("identity-service", f"{mail.HOST}={gmail['approved']['adapter']}")])
        allowed.add(smtp)
    else:
        need(not declared and not members and not mappings and not mail._hosts(identity))
    need(set(identity["networks"]) == allowed and identity["networks"]["vm-link"] in (None, {}))
    need(NETWORK not in before["networks"] and all(
        NETWORK not in (service.get("networks") or {}) and all(mail._hostname(host) != HOST for host in mail._hosts(service))
        for service in before["services"].values()))
    need(all(not isinstance(attachment, dict) or attachment.get("interface_name") != INTERFACE
             for attachment in identity["networks"].values()))
    for network in before["networks"].values():
        for item in (network.get("ipam") or {}).get("config", []):
            if item.get("subnet"):
                old = ipaddress.ip_network(item["subnet"])
                need(old.version != 4 or not subnet.overlaps(old))

    bridge = after["networks"][NETWORK]
    need(set(bridge) <= {"name", "internal", "external", "attachable", "driver", "driver_opts",
                         "enable_ipv4", "enable_ipv6", "ipam"})
    need(bridge.get("name") == f"{before['name']}_{NETWORK}" and bridge.get("internal") is True
         and not bridge.get("external") and not bridge.get("attachable") and not bridge.get("driver_opts")
         and bridge.get("driver", "bridge") == "bridge" and bridge.get("enable_ipv4", True) is True
         and not bridge.get("enable_ipv6"))
    ipam = bridge["ipam"]
    need(set(ipam) <= {"driver", "config"} and ipam.get("driver", "default") == "default"
         and ipam["config"] == [{"subnet": str(subnet), "gateway": str(adapter)}])

    # The accepted model is not edited or installed. Compare only a local copy.
    expected = deepcopy(before)
    expected_identity = expected["services"]["identity-service"]
    expected_identity["networks"][NETWORK] = {"interface_name": INTERFACE, "ipv4_address": str(workload)}
    expected_hosts = mail._hosts(identity) + [f"{HOST}={adapter}"]
    need(sorted(mail._hosts(candidate)) == sorted(expected_hosts))
    expected_identity["extra_hosts"] = mail._hosts(candidate)
    expected["networks"][NETWORK] = bridge
    need(after == expected)


def main(args):
    try:
        if args == ["--disabled-transition"]:
            payload = json.load(sys.stdin)
            need(isinstance(payload, dict) and set(payload) == {"before", "after", "approved", "gmail"})
            validate_disabled_transition(payload["before"], payload["after"], payload["approved"], payload["gmail"])
        else:
            need(len(args) == 3)
            validate(json.load(sys.stdin), *args)
    except (ValueError, KeyError, TypeError, AttributeError):
        print("Production Google OAuth configuration rejected", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
