"""Fixed wire order; changing it requires a different proof/job schema version."""
import json
import os

UNITS = ("api-gateway", "commerce-service", "discovery-service", "event-service",
         "identity-service", "notification-service", "review-service", "service-registry", "web")


def encode(plan):
    names = [unit["name"] for unit in plan["java"]] + (["web"] if plan["web"] else [])
    if len(names) != len(set(names)) or not set(names) <= set(UNITS):
        raise ValueError("Unexpected testing component(s)")
    return sum(1 << UNITS.index(name) for name in names)


if __name__ == "__main__":
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="ascii") as out:
        print(f'mask={encode(json.loads(os.environ["CI_PLAN"]))}', file=out)
