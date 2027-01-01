"""Validate the rendered normal Production Google-only bridge without host access."""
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


def main(args):
    try:
        need(len(args) == 3)
        validate(json.load(sys.stdin), *args)
    except (ValueError, KeyError, TypeError, AttributeError):
        print("Production Google OAuth configuration rejected", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
