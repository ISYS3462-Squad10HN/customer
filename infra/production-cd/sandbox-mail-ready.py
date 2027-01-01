#!/usr/bin/env python3
"""Check the isolated Production sandbox mail path before enabling Identity mail."""
import json
import hashlib
import os
import re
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
RECIPIENTS = Path("/etc/roomscanner-production/rs508-prod-mail/recipients")
RECEIPT = Path("/etc/roomscanner-production/rs508-prod-mail/ready.json")



def safe_bridge_options(options, bridge):
    expected = {"com.docker.network.bridge.name": bridge,
                "com.docker.network.enable_ipv4": "true",
                "com.docker.network.enable_ipv6": "false"}
    return (isinstance(options, dict) and options.get("com.docker.network.bridge.name") == bridge
            and all(key in expected and value == expected[key] for key, value in options.items()))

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


def check_recipients():
    check_directory(RECIPIENTS.parent)
    require(RECIPIENTS.resolve(strict=True) == RECIPIENTS, "noncanonical account list")
    info = RECIPIENTS.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and info.st_nlink == 1
            and stat.S_IMODE(info.st_mode) == 0o600 and 0 < info.st_size <= 1024,
            "untrusted account list")
    return (info.st_ino, info.st_mtime_ns, info.st_size)


def valid_accounts(configured):
    values = configured.split(",")
    require(len(values) == 4 and len(set(values)) == 4 and all(
        re.fullmatch(r"roomscanner-508-[a-f0-9]{32}@example[.]invalid", value) for value in values),
        "invalid sandbox accounts")
    return values


def configured_accounts(identity):
    entries = [value.partition("=")[2] for value in identity["Config"].get("Env", [])
               if value.partition("=")[0] == "roomscanner.identity.sandbox-emails"]
    require(len(entries) == 1, "missing sandbox accounts")
    valid_accounts(entries[0])
    return entries[0]


def check_layout(network, identity, allow_enabled=False):
    labels = network.get("Labels") or {}
    require(network.get("Internal") is True and network.get("Driver") == "bridge"
            and safe_bridge_options(network.get("Options"), "br-rs508-mail")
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


def probe(ca, configured):
    accounts = valid_accounts(configured)
    context = ssl.create_default_context(cafile=ca)
    with smtplib.SMTP("172.31.251.1", 1587, local_hostname="production.roomscanner.invalid", timeout=5) as smtp:
        require(smtp.ehlo()[0] == 250, "SMTP greeting failed")
        require(smtp.starttls(context=context)[0] == 220, "STARTTLS failed")
        require(smtp.ehlo()[0] == 250, "TLS greeting failed")
        for address in accounts:
            require(smtp.mail("roomscanner@example.invalid")[0] == 250, "sender rejected")
            require(smtp.rcpt(address)[0] == 250, "configured recipient rejected")
            require(smtp.rset()[0] == 250, "reset failed")
        require(smtp.mail("roomscanner@example.invalid")[0] == 250, "sender rejected")
        require(smtp.rcpt("not-allowed@example.invalid")[0] == 550, "unexpected recipient accepted")
        require(smtp.rset()[0] == 250, "reset failed")


def inspect(kind, name):
    return json.loads(subprocess.check_output(["docker", kind, "inspect", name]))[0]


def active_units():
    for unit in ("rs508-prod-mail-firewall.service", "rs508-prod-mail.service"):
        subprocess.run(["systemctl", "is-active", "--quiet", unit], check=True)


def proof(network, identity):
    def digest(path):
        with open(path, "rb") as source:
            return hashlib.file_digest(source, "sha256").hexdigest()
    return {"network": network["Id"], "store": digest(STORE), "ca": digest(CA), "cert": digest(CERT),
            "recipients": list(check_recipients()),
            "accounts": hashlib.sha256(configured_accounts(identity).encode("ascii")).hexdigest()}


def preflight(desired):
    valid_accounts(desired)
    check_store(STORE)
    check_store(CA)
    check_store(CERT)
    check_store(RECEIPT)
    active_units()
    network, identity = inspect("network", NETWORK), inspect("container", IDENTITY)
    check_layout(network, identity, allow_enabled=True)
    require(desired == configured_accounts(identity), "desired mail accounts differ from running Identity")
    require(json.loads(RECEIPT.read_text()) == proof(network, identity), "mail readiness proof is stale")


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--probe":
        probe(sys.argv[2], sys.stdin.read(1025).strip())
        return
    if sys.argv[1:] == ["--store"]:
        check_store(STORE)
        return
    if sys.argv[1:] == ["--preflight"]:
        preflight(sys.stdin.read(1025).strip())
        return
    require(len(sys.argv) == 1 and os.geteuid() == 0, "run readiness check as root")
    check_store(STORE)
    check_store(CA)
    check_store(CERT)
    active_units()
    network = inspect("network", NETWORK)
    identity = inspect("container", IDENTITY)
    pid = check_layout(network, identity)
    check_recipients()
    accounts = configured_accounts(identity)
    require(RECIPIENTS.read_text(encoding="ascii").strip() == accounts, "Identity and mail accounts differ")
    subprocess.run(["nsenter", "--target", str(pid), "--net", "--",
                    "/usr/bin/python3", "-IB", str(Path(__file__).resolve()), "--probe", CA],
                   input=accounts.encode("ascii"), check=True)
    with tempfile.NamedTemporaryFile(mode="w", dir=RECEIPT.parent, delete=False) as output:
        json.dump(proof(network, identity), output, sort_keys=True)
        temp = Path(output.name)
    temp.chmod(0o644)
    temp.replace(RECEIPT)
    print("Isolated Production sandbox mail path is ready")


if __name__ == "__main__":
    main()
