"""Check Markdown file links in the Customer Portal's maintained documentation."""

import posixpath
import re
import subprocess
from pathlib import Path, PurePosixPath
from urllib.parse import unquote, urlsplit


ROOT = Path(__file__).resolve().parents[1]
EXAMPLES = re.compile(r"<!--.*?-->|^[ ]{0,3}(`{3,}|~{3,}).*?^[ ]{0,3}\1[ \t]*$", re.M | re.S)
DESTINATION = r"<([^>\r\n]+)>|((?:[^\s()\\]+|\\.|[(][^()\s]*[)])+)"
LINK = re.compile(r"\]\([ \t]*(?:" + DESTINATION + ")")
REFERENCE = re.compile(r"^[ ]{0,3}\[[^\]\r\n]+\]:[ \t]*(?:" + DESTINATION + ")", re.M)


def main():
    tracked = set(
        subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT)
        .decode("utf-8").split("\0")
    ) - {""}
    directories = {str(parent) for file in tracked for parent in PurePosixPath(file).parents}
    documents = sorted(
        file for file in tracked
        if file in {"README.md", "CONTRIBUTING.md"}
        or (file.startswith(("docs/", "verification/")) and file.endswith(".md"))
    )
    errors = []
    checked = 0
    for file in documents:
        body = (ROOT / file).read_text(encoding="utf-8")
        body = EXAMPLES.sub(lambda match: "\n" * match[0].count("\n"), body)
        for pattern in (LINK, REFERENCE):
            for link in pattern.finditer(body):
                target = link[1] or link[2]
                url = urlsplit(target)
                if url.scheme or url.netloc or not url.path or url.path.startswith("/"):
                    continue
                path = posixpath.normpath(posixpath.join(posixpath.dirname(file), unquote(url.path)))
                checked += 1
                if path not in tracked and path not in directories:
                    line = body.count("\n", 0, link.start()) + 1
                    errors.append(f"{file}:{line}: missing local link target {target}")
    for error in errors:
        print(error)
    if errors:
        return 1
    print(f"Checked {checked} local links across {len(documents)} Markdown files.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
