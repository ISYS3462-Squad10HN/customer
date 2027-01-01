#!/usr/bin/env python3
"""Check the isolated Production sandbox mail path before enabling Identity mail."""
import json
import hashlib
import os
from pathlib import Path
import smtplib
import ssl
import stat
import subprocess
import sys
import tempfile

PROJECT = "roomscanner-customer-deploy"
NETWORK = PROJECT + "_rs508-prod-mail"
IDENTITY = PROJECT + "-identity-service-1"
STORE = "/etc/roomscanner-production/rs508-prod-mail/ca.p12"
CA = "/etc/roomscanner-production/rs508-prod-mail/ca.crt"
CERT = "/etc/roomscanner-production/rs508-prod-mail/server.crt"
RECEIPT = Path("/etc/roomscanner-production/rs508-prod-mail/ready.json")


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def check_directory(path):
    for directory in (path, *path.parents):
        info = directory.lstat()
        require(stat.S_ISDIR(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
                "mail truststore directory is not root-controlled")


def check_store(path):
    path = Path(path)
    check_directory(path.parent)
    require(path.resolve(strict=True) == path, "mail truststore is not canonical")
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and info.st_nlink == 1
            and stat.S_IMODE(info.st_mode) in (0o444, 0o644) and 0 < info.st_size <= 1024 * 1024,
            "untrusted mail truststore")


def check_layout(network, identity, allow_enabled=False):
    labels = network.get("Labels") or {}
    require(network.get("Internal") is True and network.get("Driver") == "bridge"
            and network.get("Options") == {"com.docker.network.bridge.name": "br-rs508-mail"}
            and labels.get("com.docker.compose.project") == PROJECT
            and labels.get("com.docker.compose.network") == "rs508-prod-mail"
            and network.get("IPAM", {}).get("Config") == [{"Subnet": "172.31.251.0/29",
                                                          "Gateway": "172.31.251.1"}],
            "unexpected mail network")
    members = network.get("Containers") or {}
    require(len(members) == 1 and identity["Id"] in members
            and members[identity["Id"]]["IPv4Address"] == "172.31.251.2/29",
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
    sandbox_only = False
    for entry in env:
        key, _, value = entry.partition("=")
        key = key.lower().replace("_", ".")
        if key == "roomscanner.identity.sandbox-only":
            sandbox_only = value.lower() == "true"
        if key == "roomscanner.identity.mail.enabled" and not allow_enabled:
            require(value.lower() != "true", "disable Identity mail before checking readiness")
    require(sandbox_only, "Identity must restrict registration to the synthetic account")
    return identity["State"]["Pid"]


def probe(ca):
    context = ssl.create_default_context(cafile=ca)
    with smtplib.SMTP("172.31.251.1", 1587, local_hostname="production.roomscanner.invalid", timeout=5) as smtp:
        require(smtp.ehlo()[0] == 250, "SMTP greeting failed")
        require(smtp.starttls(context=context)[0] == 220, "STARTTLS failed")
        require(smtp.ehlo()[0] == 250, "TLS greeting failed")
        require(smtp.mail("roomscanner@example.invalid")[0] == 250, "sender rejected")
        require(smtp.rcpt("not-allowed@example.invalid")[0] == 550, "unexpected recipient accepted")
        require(smtp.rset()[0] == 250, "reset failed")


def inspect(kind, name):
    return json.loads(subprocess.check_output(["docker", kind, "inspect", name]))[0]


def active_units():
    for unit in ("rs508-prod-mail-firewall.service", "rs508-prod-mail.service"):
        subprocess.run(["systemctl", "is-active", "--quiet", unit], check=True)


def proof(network):
    def digest(path):
        with open(path, "rb") as source:
            return hashlib.file_digest(source, "sha256").hexdigest()
    return {"network": network["Id"], "store": digest(STORE), "ca": digest(CA), "cert": digest(CERT)}


def preflight():
    check_store(STORE)
    check_store(CA)
    check_store(CERT)
    check_store(RECEIPT)
    active_units()
    network, identity = inspect("network", NETWORK), inspect("container", IDENTITY)
    check_layout(network, identity, allow_enabled=True)
    require(json.loads(RECEIPT.read_text()) == proof(network), "mail readiness proof is stale")


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--probe":
        probe(sys.argv[2])
        return
    if sys.argv[1:] == ["--store"]:
        check_store(STORE)
        return
    if sys.argv[1:] == ["--preflight"]:
        preflight()
        return
    require(len(sys.argv) == 1 and os.geteuid() == 0, "run readiness check as root")
    check_store(STORE)
    check_store(CA)
    check_store(CERT)
    active_units()
    network = inspect("network", NETWORK)
    pid = check_layout(network, inspect("container", IDENTITY))
    subprocess.run(["nsenter", "--target", str(pid), "--net", "--",
                    "/usr/bin/python3", "-IB", str(Path(__file__).resolve()), "--probe", CA], check=True)
    with tempfile.NamedTemporaryFile(mode="w", dir=RECEIPT.parent, delete=False) as output:
        json.dump(proof(network), output, sort_keys=True)
        temp = Path(output.name)
    temp.chmod(0o644)
    temp.replace(RECEIPT)
    print("Isolated Production sandbox mail path is ready")


if __name__ == "__main__":
    main()
