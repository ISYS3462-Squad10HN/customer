#!/usr/bin/env python3
"""Verify the dedicated Production Stripe bridge before Commerce is replaced."""
import json
import subprocess

NETWORK = "roomscanner-prod-stripe"
PROJECT = "roomscanner-customer-deploy"


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def check_network(network, inspect_container):
    require(network.get("Name") == NETWORK and network.get("Internal") is True
            and network.get("Driver") == "bridge"
            and network.get("Options") == {"com.docker.network.bridge.name": "br-rs508-stripe"}
            and (network.get("Labels") or {}).get("io.roomscanner.scope") == "production-stripe-sandbox"
            and network.get("IPAM", {}).get("Config") == [
                {"Subnet": "172.31.252.0/29", "Gateway": "172.31.252.1"}],
            "unexpected Stripe bridge")
    members = network.get("Containers") or {}
    require(len(members) <= 1, "Stripe bridge contains additional containers")
    for container_id, endpoint in members.items():
        labels = (inspect_container(container_id)["Config"].get("Labels") or {})
        require(endpoint.get("IPv4Address") == "172.31.252.2/29"
                and labels.get("com.docker.compose.project") == PROJECT
                and labels.get("com.docker.compose.service") == "commerce-service",
                "Stripe bridge contains an unexpected container")


def inspect(kind, name):
    return json.loads(subprocess.check_output(["docker", kind, "inspect", name]))[0]


def main():
    for unit in ("rs508-prod-stripe-firewall.service", "rs508-prod-stripe.socket"):
        subprocess.run(["systemctl", "is-active", "--quiet", unit], check=True)
    check_network(inspect("network", NETWORK), lambda name: inspect("container", name))
    print("Production sandbox Stripe bridge is ready")


if __name__ == "__main__":
    main()
