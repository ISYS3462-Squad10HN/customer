#!/usr/bin/env python3
"""Check the isolated Testing mail path before enabling Identity mail."""
import json
import os
from pathlib import Path
import smtplib
import ssl
import subprocess
import sys

PROJECT = "roomscanner-feature-testing"
NETWORK = PROJECT + "_rs508-mail"
IDENTITY = PROJECT + "-identity-service-1"
STORE = "/srv/roomscanner-feature-test/data/rs508-mail-ca.p12"
CA = "/etc/roomscanner-testing/rs508-mail/ca.crt"


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def check_layout(network, identity):
    labels = network.get("Labels") or {}
    options = network.get("Options")
    # Newer Docker engines report these ordinary defaults instead of an empty map.
    defaults = {"com.docker.network.enable_ipv4": "true",
                "com.docker.network.enable_ipv6": "false"}
    safe_options = options is None or (
        isinstance(options, dict)
        and all(key in defaults and value == defaults[key] for key, value in options.items()))
    require(network.get("Internal") is True and network.get("Driver") == "bridge"
            and safe_options and labels.get("com.docker.compose.project") == PROJECT
            and labels.get("com.docker.compose.network") == "rs508-mail"
            and network.get("IPAM", {}).get("Config") == [{"Subnet": "172.31.250.0/29",
                                                          "Gateway": "172.31.250.1"}],
            "unexpected mail network")
    members = network.get("Containers") or {}
    require(len(members) == 1 and identity["Id"] in members
            and members[identity["Id"]]["IPv4Address"] == "172.31.250.2/29",
            "mail network must contain only Identity")
    labels = identity["Config"].get("Labels") or {}
    require(identity["State"]["Running"] and identity["State"]["Pid"] > 0
            and labels.get("com.docker.compose.project") == PROJECT
            and labels.get("com.docker.compose.service") == "identity-service",
            "unexpected Identity container")
    mounts = [m for m in identity["Mounts"] if m["Destination"] == "/etc/roomscanner/mail/ca.p12"]
    require(len(mounts) == 1 and mounts[0]["Type"] == "bind"
            and mounts[0]["Source"] == STORE and mounts[0]["RW"] is False,
            "missing read-only mail truststore")
    env = identity["Config"].get("Env") or []
    for entry in env:
        key, _, value = entry.partition("=")
        if key.lower().replace("_", ".") == "roomscanner.identity.mail.enabled":
            require(value.lower() != "true", "disable Identity mail before checking readiness")
    return identity["State"]["Pid"]


def probe(ca):
    context = ssl.create_default_context(cafile=ca)
    with smtplib.SMTP("172.31.250.1", 1587, local_hostname="testing.roomscanner.invalid", timeout=5) as smtp:
        require(smtp.ehlo()[0] == 250, "SMTP greeting failed")
        require(smtp.starttls(context=context)[0] == 220, "STARTTLS failed")
        require(smtp.ehlo()[0] == 250, "TLS greeting failed")
        require(smtp.mail("roomscanner@example.invalid")[0] == 250, "sender rejected")
        require(smtp.rcpt("not-allowed@example.invalid")[0] == 550, "unexpected recipient accepted")
        require(smtp.rset()[0] == 250, "reset failed")


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--probe":
        probe(sys.argv[2])
        return
    require(len(sys.argv) == 1 and os.geteuid() == 0, "run readiness check as root")
    for unit in ("rs508-mail-firewall.service", "rs508-mail.service"):
        subprocess.run(["systemctl", "is-active", "--quiet", unit], check=True)
    def inspect(kind, name):
        return json.loads(subprocess.check_output(["docker", kind, "inspect", name]))[0]
    pid = check_layout(inspect("network", NETWORK), inspect("container", IDENTITY))
    subprocess.run(["nsenter", "--target", str(pid), "--net", "--",
                    "/usr/bin/python3", "-IB", str(Path(__file__).resolve()), "--probe", CA], check=True)
    print("Isolated Testing mail path is ready")


if __name__ == "__main__":
    main()
