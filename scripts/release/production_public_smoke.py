"""Authenticated check of the public RoomScanner HTTPS portal (ADR-004)."""
import argparse
import json
import os
from pathlib import Path
import re
import stat
import sys
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import build_opener, HTTPRedirectHandler, ProxyHandler, Request
import uuid


class PublicSmokeError(RuntimeError):
    """Only fixed, non-sensitive reasons may reach the controller journal."""


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None


def need(value, reason):
    if not value:
        raise PublicSmokeError(reason)


def config(path):
    data = json.loads(path.read_text(encoding="utf-8"))
    origin = data["origin"]
    url = urlsplit(origin)
    # Only an explicitly reviewed HTTPS origin, never a URL with a path, credentials or query.
    need(origin == "https://" + url.netloc and url.scheme == "https" and url.netloc == url.hostname and not url.path and
         not url.query and not url.fragment and re.fullmatch(
             r"(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z](?:[a-z0-9-]*[a-z0-9])?", url.netloc or ""),
         "invalid reviewed HTTPS origin")
    uuid.UUID(data["customerId"])
    for field in ("email", "password"):
        need(isinstance(data[field], str) and data[field], "incomplete test account")
    access_id, access_secret = data.get("accessClientId"), data.get("accessClientSecret")
    need((access_id is None and access_secret is None) or all(
        isinstance(value, str) and re.fullmatch(r"[!-~]+", value) for value in (access_id, access_secret)),
        "incomplete access credentials")
    headers = {"CF-Access-Client-Id": access_id, "CF-Access-Client-Secret": access_secret} if access_id else {}
    return origin, data, headers


def fetch(opener, origin, path, headers, method="GET", body=None, token=None):
    # Identify this reviewed client honestly. The normal gateway/Access policies still apply.
    headers = {"User-Agent": "roomscanner-production-public-smoke/1", **headers}
    if body is not None:
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = Request(origin + "/api" + path, json.dumps(body).encode() if body is not None else None,
                      headers, method=method)
    try:
        with opener.open(request, timeout=5) as reply:
            return reply.status, reply.read(65536)
    except HTTPError as error:
        with error:
            return error.code, error.read(65536)


def customer_id(value):
    return value.get("customerId") if isinstance(value, dict) else None


def journey(path):
    """Sign in, read only the expected profile, and end that same session."""
    origin, account, headers = config(path)
    opener = build_opener(ProxyHandler({}), NoRedirect)
    status, body = fetch(opener, origin, "/auth/sessions", headers, "POST",
                         {"email": account["email"], "password": account["password"]})
    need(status == 200, f"public sign-in answered {status}")
    session = json.loads(body)
    token = session.get("accessToken") if isinstance(session, dict) else None
    need(isinstance(token, str) and re.fullmatch(r"[A-Za-z0-9_.-]+", token), "public sign-in returned no usable token")
    try:
        need(customer_id(session.get("customer")) == account["customerId"], "public sign-in returned another customer")
        status, body = fetch(opener, origin, "/customers/me", headers, token=token)
        need(status == 200 and customer_id(json.loads(body)) == account["customerId"],
             f"public profile did not match, answered {status}")
    finally:
        ended, _ = fetch(opener, origin, "/auth/sessions/current", headers, "DELETE", token=token)
        need(ended == 204, f"public sign-out answered {ended}")


def check(path):
    """Never report an exception containing URLs, credentials, response content or profile data."""
    try:
        journey(path)
    except PublicSmokeError:
        raise
    except Exception:
        raise PublicSmokeError("public authenticated check could not complete") from None


def main(arguments):
    """Independently verify the reviewed public journey, without the deployment controller."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--account", type=Path, required=True)
    args = parser.parse_args(arguments)
    try:
        file = args.account.lstat()
        need(stat.S_ISREG(file.st_mode) and file.st_uid == os.geteuid() and not file.st_mode & 0o077,
             "the test account file is not private to this user")
        check(args.account)
    except PublicSmokeError as error:
        print(str(error), file=sys.stderr)
        return 1
    except Exception:
        print("public authenticated check could not complete", file=sys.stderr)
        return 1
    print("public authenticated check passed")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
