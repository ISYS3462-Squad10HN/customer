"""Compare the documented HTTP inventory with an OpenAPI file and Spring source.

Run from the Customer root with Python 3 and PyYAML:
python verification/check-http-inventory.py "../api-contract/API contracts/customer-portal.openapi.yaml"

This checks the literal method annotations currently used by Customer. It does
not start Spring, check deployment flags or claim that a gateway route works.
"""
import argparse
import re
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
AUDIT = ROOT / "docs/api/M2-Feature-Audit.md"
METHODS = {"get", "post", "put", "delete", "patch", "head", "options", "trace"}


def literal_paths(args, file):
    # A positional value, path= or value= can be a string or array of literals.
    match = re.match(r'\s*(?:(?:path|value)\s*=\s*)?("[^"]*"|\{\s*"[^"]*"(?:\s*,\s*"[^"]*")*\s*\})', args)
    if match:
        return re.findall(r'"([^"]*)"', match[1])
    if not args.strip() or args.lstrip().startswith(("consumes", "produces")):
        return [""]
    raise ValueError(f"Review non-literal mapping in {file}: {args}")


def controllers(root, *, demo=False):
    for file in root.glob("services/*/src/main/**/*.java"):
        source = file.read_text(encoding="utf-8")
        if not re.search(r"@(?:Rest)?Controller\b", source):
            continue
        demo_only = bool(re.search(r'@Profile\(\s*"commerce-demo"\s*\)', source))
        if demo_only != demo:
            continue
        base = re.search(r"@RequestMapping\(([^)]*)\)", source)
        prefixes = literal_paths(base[1], file) if base else [""]
        if source.count("@RequestMapping") > 1:
            raise ValueError(f"Review mixed class and method mappings in {file}")
        for method, args in re.findall(
            r"@(Get|Post|Put|Patch|Delete)Mapping\b(?:\(([^)]*)\))?", source
        ):
            for prefix in prefixes:
                for path in literal_paths(args, file):
                    yield method.upper() + " /" + "/".join(
                        p.strip("/") for p in (prefix, path) if p.strip("/")
                    )


def canonical(operation):
    return re.sub(r"\{[^}/]+\}", "{}", operation)


def check(spec, audit, mappings, demo=()):
    expected = {
        f"{verb.upper()} {path}"
        for path, operations in spec["paths"].items()
        for verb in operations if verb in METHODS
    }
    entries = re.findall(r"^\| `([A-Z]+ /[^`]+)` \| ([^|]+) \|", audit, re.M)
    rows = dict(entries)
    if not rows or len(rows) != len(entries):
        raise ValueError("Inventory is empty or contains duplicate operations")
    def routes(operations):
        return {canonical(op) for op in operations}

    documented = routes(key for key, state in rows.items() if state not in {"Missing", "Demo only"})
    fixtures = routes(key for key, state in rows.items() if state == "Demo only")
    mappings = routes(mappings)
    demo = routes(op for op in demo if not op.split(" ", 1)[1].startswith("/demo/"))
    differences = {
        "Add to inventory": expected - rows.keys(),
        "Absent from OpenAPI": rows.keys() - expected,
        "No demo mapping": fixtures - demo,
        "New demo mapping": demo - fixtures,
        "No source mapping": documented - mappings,
        "New source mapping": mappings - documented,
    }
    errors = [f"{label}: {op}" for label, ops in differences.items() for op in sorted(ops)]
    if errors:
        raise ValueError("\n".join(errors))
    return len(expected), len(documented), len(fixtures)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("openapi", type=Path)
    args = parser.parse_args()
    try:
        total, mapped, demo = check(
            yaml.safe_load(args.openapi.read_text(encoding="utf-8")),
            AUDIT.read_text(encoding="utf-8"),
            controllers(ROOT), controllers(ROOT, demo=True),
        )
    except ValueError as exc:
        raise SystemExit(str(exc)) from exc
    print(f"{total} operations, {mapped} non-demo, {demo} demo only, {total - mapped - demo} missing")
