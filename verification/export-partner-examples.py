"""Maintainer-only export. CI reads only the pinned test resources."""
import base64
import hashlib
import json
from pathlib import Path
import re
import subprocess
from urllib.parse import quote

import yaml

ROOT = Path(__file__).resolve().parents[1] / "services"


def source(repo, revision, path, blob):
    result = json.loads(subprocess.check_output([
        "gh", "api", f"repos/{repo}/contents/{quote(path)}?ref={revision}"
    ]))
    if result["sha"] != blob:
        raise ValueError(f"Unexpected source blob for {path}")
    return base64.b64decode(result["content"]).decode("utf-8")


def export(module, name, examples):
    path = ROOT / module / "src/test/resources" / name
    path.parent.mkdir(parents=True, exist_ok=True)
    data = (json.dumps(examples, indent=2, sort_keys=True) + "\n").encode()
    path.write_bytes(data)
    print(name, hashlib.sha256(data).hexdigest())


def main():
    api = source("ISYS3462-Squad10HN/api-contract",
                 "c00d75cceb22726cd63342dfa939ef5b5a34ce52",
                 "API contracts/customer-provider.asyncapi.yaml",
                 "6615f63b85b48013369433ca785334f320aae4c6")
    messages = yaml.safe_load(api)["components"]["messages"]
    export("review-service", "provider-ratings.json", {
        example["name"]: example
        for kind in ("Request", "Reply")
        for example in messages["RatingStatistics" + kind]["examples"]
    })

    doc = source("RMIT-Squad-9-System-Architecture/pms-master",
                 "bba79e5560a10367069068782602bcc52c8e6fba",
                 "technical-documents/pms-contract/01-search-operations.md",
                 "215500ca97bd0b792df3119c78c9ee051267ac27")
    section = doc.split("## 6. PMS-API-01")[1].split("## 7.")[0]
    request, reply = [json.loads(s) for s in re.findall(r"```json\s+(.*?)```", section, re.S)]
    export("discovery-service", "pms-cities.json", {"request": request, "reply": reply})


if __name__ == "__main__":
    main()
