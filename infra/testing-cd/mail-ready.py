#!/usr/bin/env python3
"""Check the isolated Testing mail path before enabling Identity mail."""
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import smtplib
import ssl
import stat
import subprocess
import sys

PROJECT = "roomscanner-feature-testing"
NETWORK = PROJECT + "_rs508-mail"
IDENTITY = PROJECT + "-identity-service-1"
STORE = "/srv/roomscanner-feature-test/data/rs508-mail-ca.p12"
MOUNTED_STORE = "/etc/roomscanner/mail/ca.p12"
CA = "/etc/roomscanner-testing/rs508-mail/ca.crt"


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


# Keytool reads the Java truststore using the same parser and public password as Identity.
# The PEM compared below must be a trusted certificate entry, not just part of a key chain.
PEM_CERTIFICATE = re.compile(r"-----BEGIN CERTIFICATE-----\r?\n"
                             r"(?:[A-Za-z0-9+/=]+\r?\n)+-----END CERTIFICATE-----")
TRUSTED_CERTIFICATE = re.compile(r"(?m)^Entry type: trustedCertEntry\r?\n\r?\n("
                                 + PEM_CERTIFICATE.pattern + r")")


def digest(path):
    with open(path, "rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def truststore_command(identity, *args):
    # Read the exact mounted store as the image's non-root application user. The
    # commands neither change the store nor expose their output to logs.
    result = subprocess.run(["docker", "exec", "--user", "10001:10001", identity["Id"], *args],
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=20, check=False)
    require(result.returncode == 0, "mail truststore cannot be read by Identity")
    return result.stdout


def check_truststore(identity):
    try:
        ca_bytes = Path(CA).read_bytes()
        ca = ca_bytes.decode("ascii").strip()
        require(PEM_CERTIFICATE.fullmatch(ca), "mail truststore CA must be one PEM certificate")
        expected = ssl.PEM_cert_to_DER_cert(ca)
        store_hash = digest(STORE)
        mounted = truststore_command(identity, "sha256sum", MOUNTED_STORE).decode("ascii").split()
        require(mounted == [store_hash, MOUNTED_STORE], "mail truststore mount differs from the host file")
        output = truststore_command(identity, "keytool", "-J-Duser.language=en", "-J-Duser.country=US",
                                    "-list", "-rfc", "-storetype", "PKCS12",
                                    "-keystore", MOUNTED_STORE, "-storepass", "changeit")
        certificates = TRUSTED_CERTIFICATE.findall(output.decode("utf-8"))
        require(any(ssl.PEM_cert_to_DER_cert(certificate) == expected for certificate in certificates),
                "mail truststore is missing the exact trusted SMTP CA")
        return {"store": store_hash, "ca": hashlib.sha256(ca_bytes).hexdigest()}
    except (OSError, ValueError, subprocess.SubprocessError):
        raise RuntimeError("mail truststore verification failed") from None


def check_probed_truststore(current, validated):
    require(all(current[key] == value for key, value in validated.items()),
            "mail truststore or CA changed during verification")


def check_jvm_truststore(env):
    message = "unexpected Identity JVM mail truststore configuration"
    options = [entry.partition("=")[2] for entry in env
               if entry.partition("=")[0] == "JAVA_TOOL_OPTIONS"]
    require(len(options) == 1, message)
    # The signed image uses JAVA_TOOL_OPTIONS; other JVM environment sources could override it.
    for name in ("JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
        alternatives = [entry.partition("=")[2] for entry in env if entry.partition("=")[0] == name]
        require(len(alternatives) <= 1 and not any(alternatives), message)
    expected = {"-Djavax.net.ssl.trustStore": MOUNTED_STORE,
                "-Djavax.net.ssl.trustStorePassword": "changeit",
                "-Djavax.net.ssl.trustStoreType": "PKCS12"}
    try:
        configured = [option for option in shlex.split(options[0])
                      if option.startswith("-Djavax.net.ssl.trustStore")]
    except ValueError:
        raise RuntimeError(message) from None
    require(sorted(configured) == sorted(key + "=" + value for key, value in expected.items()), message)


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
    # Both service Dockerfiles launch the non-root Java process directly.
    # Inspect the effective launcher as well as its environment so an overridden
    # entrypoint or command cannot make the truststore options irrelevant.
    config = identity["Config"]
    launcher = ["java", "-jar", "/app/app.jar"]
    require(config.get("Entrypoint") == launcher
            and "Cmd" in config and config["Cmd"] in (None, [])
            and config.get("User") == "10001:10001"
            and identity.get("Path") == launcher[0] and identity.get("Args") == launcher[1:],
            "unexpected Identity JVM launcher")
    mounts = [m for m in identity["Mounts"] if m["Destination"] == MOUNTED_STORE]
    require(len(mounts) == 1 and mounts[0]["Type"] == "bind"
            and mounts[0]["Source"] == STORE and mounts[0]["RW"] is False,
            "missing read-only mail truststore")
    env = identity["Config"].get("Env") or []
    check_jvm_truststore(env)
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
    check_store(STORE)
    check_store(CA)
    identity = inspect("container", IDENTITY)
    pid = check_layout(inspect("network", NETWORK), identity)
    validated = check_truststore(identity)
    subprocess.run(["nsenter", "--target", str(pid), "--net", "--",
                    "/usr/bin/python3", "-IB", str(Path(__file__).resolve()), "--probe", CA], check=True)
    check_store(STORE)
    check_store(CA)
    check_probed_truststore({"store": digest(STORE), "ca": digest(CA)}, validated)
    print("Isolated Testing mail path is ready")


if __name__ == "__main__":
    main()
