#!/usr/bin/env python3
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    "ready", Path(__file__).with_name("sandbox-stripe-ready.py"))
ready = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ready)


class StripeBridgeTest(unittest.TestCase):
    def network(self):
        return {"Name": ready.NETWORK, "Internal": True, "Driver": "bridge",
                "Options": {"com.docker.network.bridge.name": "br-rs508-stripe"},
                "Labels": {"io.roomscanner.scope": "production-stripe-sandbox"},
                "IPAM": {"Config": [{"Subnet": "172.31.252.0/29", "Gateway": "172.31.252.1"}]},
                "Containers": {"commerce": {"IPv4Address": "172.31.252.2/29"}}}

    @staticmethod
    def container(name):
        return {"Config": {"Labels": {"com.docker.compose.project": ready.PROJECT,
                                      "com.docker.compose.service": "commerce-service"}}}

    def test_only_the_private_commerce_bridge_is_accepted(self):
        ready.check_network(self.network(), self.container)
        for key, value in (("Internal", False), ("Options", {}), ("Labels", {}),
                           ("Containers", {"one": {}, "two": {}})):
            network = self.network()
            network[key] = value
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                ready.check_network(network, self.container)

    def test_docker_default_options_are_allowed_but_other_values_are_not(self):
        network = self.network()
        network["Options"].update({"com.docker.network.enable_ipv4": "true",
                                   "com.docker.network.enable_ipv6": "false"})
        ready.check_network(network, self.container)
        for key, value in (("com.docker.network.enable_ipv4", "false"),
                           ("com.docker.network.enable_ipv6", "true"), ("other", "true")):
            changed = self.network()
            changed["Options"][key] = value
            with self.assertRaises(RuntimeError):
                ready.check_network(changed, self.container)

    def test_rejects_a_foreign_container_or_address(self):
        network = self.network()
        with self.assertRaises(RuntimeError):
            ready.check_network(network, lambda _: {"Config": {"Labels": {}}})
        network["Containers"]["commerce"]["IPv4Address"] = "172.31.252.3/29"
        with self.assertRaises(RuntimeError):
            ready.check_network(network, self.container)


if __name__ == "__main__":
    unittest.main()
