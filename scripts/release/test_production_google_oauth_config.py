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


if __name__ == "__main__":
    unittest.main()
