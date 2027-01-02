"""Offline normal Production bridge validation: no daemon, host, DNS, or credentials."""
from copy import deepcopy
import io
import json
import unittest
from unittest.mock import patch

import production_google_oauth_config as guard

SUBNET, WORKLOAD, ADAPTER = "10.44.0.0/29", "10.44.0.2", "10.44.0.1"
NETWORK = guard.NETWORK
FIXTURE = {
    "services": {
        "identity-service": {
            "networks": {"vm-link": {}, NETWORK: {"interface_name": guard.INTERFACE, "ipv4_address": WORKLOAD}},
            "extra_hosts": [f"{guard.HOST}={ADAPTER}"],
        },
        "web": {"networks": {"vm-link": {}}},
    },
    "networks": {
        "vm-link": {"ipam": {"config": [{"subnet": "10.45.0.0/24"}]}},
        NETWORK: {"internal": True, "ipam": {"config": [{"subnet": SUBNET, "gateway": ADAPTER}]}},
    },
}


class ProductionGoogleConfig(unittest.TestCase):
    def valid(self, config=FIXTURE):
        guard.validate(config, SUBNET, WORKLOAD, ADAPTER)

    def test_approved_normal_model(self):
        self.valid()

    def test_rejects_noncanonical_or_nonprivate_bridge_and_peers(self):
        for values in (
            ("10.44.0.1/29", WORKLOAD, ADAPTER), ("10.44.0.0/24", WORKLOAD, ADAPTER),
            ("192.0.2.0/29", "192.0.2.2", "192.0.2.1"), (SUBNET, ADAPTER, ADAPTER),
            (SUBNET, "10.44.0.7", ADAPTER), (SUBNET, "10.44.0.8", ADAPTER),
            (SUBNET, WORKLOAD, "10.44.0.0"), (SUBNET, "010.44.0.2", ADAPTER),
        ):
            with self.subTest(values=values), self.assertRaises(ValueError):
                guard.validate(FIXTURE, *values)

    def test_rejects_missing_or_other_workload_or_unexpected_identity_network(self):
        for mutation in (
            lambda c: c["services"]["identity-service"]["networks"].pop(NETWORK),
            lambda c: c["services"]["web"]["networks"].update({NETWORK: {}}),
            lambda c: c["services"]["identity-service"]["networks"].update({"other": {}}),
            lambda c: c["services"]["identity-service"].update(network_mode="host"),
            lambda c: c["services"]["identity-service"]["networks"][NETWORK].update(ipv4_address=ADAPTER),
            lambda c: c["services"]["identity-service"]["networks"][NETWORK].pop("interface_name"),
            lambda c: c["services"]["identity-service"]["networks"][NETWORK].update(interface_name="eth0"),
            lambda c: c["services"]["identity-service"]["networks"]["vm-link"].update(interface_name=guard.INTERFACE),
        ):
            config = deepcopy(FIXTURE); mutation(config)
            with self.assertRaises(ValueError): self.valid(config)

    def test_rejects_noninternal_or_alternative_network_configuration(self):
        for key, value in (("internal", False), ("external", True), ("attachable", True), ("enable_ipv6", True),
                           ("enable_ipv4", False), ("driver", "host"), ("driver_opts", {"unexpected": "value"})):
            config = deepcopy(FIXTURE); config["networks"][NETWORK][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError): self.valid(config)

    def test_rejects_wrong_host_mappings_or_overlapping_network(self):
        for mutation in (
            lambda c: c["services"]["identity-service"].update(extra_hosts=[f"{guard.HOST}={WORKLOAD}"]),
            lambda c: c["services"]["identity-service"].update(extra_hosts=[f"{guard.HOST.upper()}={ADAPTER}"]),
            lambda c: c["services"]["web"].update(extra_hosts=[f"{guard.HOST}.={ADAPTER}"]),
            lambda c: c["networks"]["vm-link"]["ipam"]["config"][0].update(subnet="10.44.0.0/24"),
            lambda c: c["networks"][NETWORK]["ipam"]["config"][0].update(gateway=WORKLOAD),
        ):
            config = deepcopy(FIXTURE); mutation(config)
            with self.assertRaises(ValueError): self.valid(config)

    def test_cli_is_sanitized_on_rejected_configuration(self):
        with patch("sys.stdin", io.StringIO(json.dumps(FIXTURE))), patch("sys.stderr", new_callable=io.StringIO) as errors:
            self.assertEqual(0, guard.main([SUBNET, WORKLOAD, ADAPTER]))
            self.assertEqual("", errors.getvalue())
        with patch("sys.stdin", io.StringIO("{invalid private fixture}")), patch("sys.stderr", new_callable=io.StringIO) as errors:
            self.assertEqual(1, guard.main([SUBNET, WORKLOAD, ADAPTER]))
            self.assertEqual("Production Google OAuth configuration rejected\n", errors.getvalue())


class ProductionGoogleDisabledTransition(unittest.TestCase):
    APPROVED = {"subnet": SUBNET, "identity": WORKLOAD, "adapter": ADAPTER}
    NAME = "roomscanner-fixture"

    @staticmethod
    def base():
        model = deepcopy(FIXTURE)
        model["name"] = ProductionGoogleDisabledTransition.NAME
        identity = model["services"]["identity-service"]
        identity["networks"].pop(NETWORK)
        identity.pop("extra_hosts")
        identity["environment"] = {
            "roomscanner.identity.sso.enabled": "false", "roomscanner.identity.mail.enabled": "false",
            "SPRING_CLOUD_INETUTILS_IGNOREDINTERFACES": "eth[1-9][0-9]*", "JAVA_TOOL_OPTIONS": "-Xmx256m",
        }
        identity["image"] = "synthetic-identity"
        model["networks"].pop(NETWORK)
        return model

    @staticmethod
    def add_google(before):
        after = deepcopy(before)
        identity = after["services"]["identity-service"]
        identity["networks"][NETWORK] = {"interface_name": guard.INTERFACE, "ipv4_address": WORKLOAD}
        identity["extra_hosts"] = identity.get("extra_hosts", []) + [f"{guard.HOST}={ADAPTER}"]
        after["networks"][NETWORK] = deepcopy(FIXTURE["networks"][NETWORK]) | {"name": f"{before['name']}_{NETWORK}"}
        return after

    @staticmethod
    def add_gmail(before):
        import gmail_smtp_config as mail
        after = deepcopy(before)
        approved = {"subnet": "10.47.0.0/29", "identity": "10.47.0.2", "adapter": "10.47.0.1"}
        network = mail.NETWORKS["production"]
        identity = after["services"]["identity-service"]
        identity["networks"][network] = {"interface_name": mail.INTERFACE, "ipv4_address": approved["identity"]}
        identity["environment"].update(mail.SETTINGS)
        identity["extra_hosts"] = [f"{mail.HOST}={approved['adapter']}"]
        after["networks"][network] = {"name": f"{before['name']}_{network}", "internal": True,
            "ipam": {"config": [{"subnet": approved["subnet"], "gateway": approved["adapter"]}]}}
        return after, {"before": before, "approved": approved}

    def test_disabled_google_and_independently_proved_gmail_are_exact_deltas(self):
        before = self.base()
        after = self.add_google(before)
        guard.validate_disabled_transition(before, after, self.APPROVED)
        mixed, proof = self.add_gmail(before)
        guard.validate_disabled_transition(mixed, self.add_google(mixed), self.APPROVED, proof)
        self.assertEqual(before, self.base())
        self.assertNotIn(NETWORK, mixed["networks"])
        with self.assertRaises(ValueError):
            guard.validate_disabled_transition(mixed, self.add_google(mixed), self.APPROVED)

    def test_rejects_unrelated_drift_even_if_google_itself_looks_correct(self):
        before, proof = self.add_gmail(self.base())
        for mutation in (
            lambda c: c["services"]["web"].update(image="unrelated"),
            lambda c: c["services"]["identity-service"].update(image="unrelated"),
            lambda c: c["services"]["identity-service"].update(ports=["synthetic"]),
            lambda c: c["services"]["identity-service"]["environment"].update({"roomscanner.identity.sso.enabled": "true"}),
            lambda c: c["services"]["identity-service"]["environment"].update({"ROOMSCANNER_IDENTITY_SSO_ENABLED": "true"}),
            lambda c: c["services"]["identity-service"]["environment"].update({"roomscanner_identity_sso_enabled": "false"}),
            lambda c: c["services"]["identity-service"]["environment"].update({"SPRING_APPLICATION_JSON": "{}"}),
            lambda c: c["services"]["identity-service"]["environment"].update({"roomscanner.identity.mail.enabled": "true"}),
            lambda c: c["services"]["identity-service"].update(extra_hosts=[f"{guard.HOST}={ADAPTER}"]),
            lambda c: c["services"]["web"].update(extra_hosts=[f"{guard.HOST}={ADAPTER}"]),
            lambda c: c["networks"][NETWORK].update(attachable=True),
            lambda c: c["networks"][NETWORK].update(name="unreviewed"),
            lambda c: c["networks"][NETWORK].update(labels={"unexpected": "value"}),
            lambda c: c["networks"]["gmail-smtp-production"].update(internal=False),
        ):
            after = self.add_google(before)
            mutation(after)
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                guard.validate_disabled_transition(before, after, self.APPROVED, proof)

    def test_existing_model_requires_its_own_proof_and_no_opaque_overrides(self):
        before, proof = self.add_gmail(self.base())
        before["services"]["web"]["image"] = "unreviewed"
        with self.assertRaises(ValueError):
            guard.validate_disabled_transition(before, self.add_google(before), self.APPROVED, proof)
        for key, value in (("ROOMSCANNER_IDENTITY_SSO_ENABLED", "true"),
                           ("roomscanner.identity.sso.Enabled", "false"),
                           ("SPRING_APPLICATION_JSON", "{}"), ("JAVA_TOOL_OPTIONS", "-Dfixture=unknown")):
            prior = self.base()
            prior["services"]["identity-service"]["environment"][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                guard.validate_disabled_transition(prior, self.add_google(prior), self.APPROVED)

    def test_unproved_gmail_roles_or_mappings_never_carry_through(self):
        for mutation in (
            lambda c: c["services"]["web"].update(extra_hosts=["SMTP.GMAIL.COM.=10.47.0.1"]),
            lambda c: c["services"]["web"]["networks"].update({"gmail-smtp-production": {}}),
            lambda c: c["networks"].update({"gmail-smtp": {"internal": True}}),
            lambda c: c["services"]["web"]["networks"].update({"gmail-smtp": {}}),
        ):
            before = self.base()
            mutation(before)
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                guard.validate_disabled_transition(before, self.add_google(before), self.APPROVED)

    def test_gmail_proof_cannot_include_other_service_or_testing_role_membership(self):
        for role in ("gmail-smtp", "gmail-smtp-production"):
            prior = self.base()
            prior["services"]["web"]["networks"][role] = {}
            before, proof = self.add_gmail(prior)
            with self.subTest(role=role), self.assertRaises(ValueError):
                guard.validate_disabled_transition(before, self.add_google(before), self.APPROVED, proof)

    def test_disabled_transition_cli_remains_sanitized(self):
        before = self.base()
        payload = {"before": before, "after": self.add_google(before), "approved": self.APPROVED, "gmail": None}
        with patch("sys.stdin", io.StringIO(json.dumps(payload))), patch("sys.stderr", new_callable=io.StringIO) as errors:
            self.assertEqual(0, guard.main(["--disabled-transition"]))
            self.assertEqual("", errors.getvalue())
        payload["after"]["services"]["web"]["environment"] = {"fixture": "synthetic-value"}
        with patch("sys.stdin", io.StringIO(json.dumps(payload))), patch("sys.stderr", new_callable=io.StringIO) as errors:
            self.assertEqual(1, guard.main(["--disabled-transition"]))
            self.assertEqual("Production Google OAuth configuration rejected\n", errors.getvalue())


if __name__ == "__main__":
    unittest.main()
