"""Customer-facing check: a test account signs in through the portal's public address, as a customer does.

Install this reviewed copy next to production_poll.py. It reads the account's own profile, ends the session and changes
nothing else. It does not prove that a customer can search or book.
"""
import json
import re
import time
import urllib.error
import urllib.request
import uuid

from testing_poll import Refused, insist

# A replaced service can take a moment until the gateway finds it. Identity locks an account after five wrong
# passwords within a minute, and the gateway allows ten requests a minute to /api/auth, so the tries are far apart.
ATTEMPTS = 4
PAUSE_SECONDS = 30


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """A redirect must not carry the password or the access token to another address."""

    def redirect_request(self, *_):
        return None


def fetch(url, method="GET", body=None, headers=None):
    """Return the status and body of any answer, also of an error page."""
    # Cloudflare can refuse the name that Python sends by default.
    headers = {"User-Agent": "roomscanner-production-cd", "Content-Type": "application/json", **(headers or {})}
    request = urllib.request.Request(url, json.dumps(body).encode() if body else None, headers, method=method)
    try:
        with urllib.request.build_opener(NoRedirect).open(request, timeout=15) as reply:
            return reply.status, reply.read(65536)
    except urllib.error.HTTPError as error:
        return error.code, error.read(65536)


def check(account_file):
    """Refuse when a customer cannot sign in. The reason never quotes an answer or the account."""
    for attempt in range(ATTEMPTS):
        if attempt:
            time.sleep(PAUSE_SECONDS)
        try:
            return sign_in(read_account(account_file))
        except Refused as error:
            reason = str(error)
        except Exception as error:
            reason = type(error).__name__
    raise Refused(reason)


def read_account(file):
    account = json.loads(file.read_text())
    insist(isinstance(account, dict) and all(isinstance(account.get(key), str)
                                             for key in ("url", "email", "password", "customerId")),
           "the portal account file is incomplete")
    insist(account["url"].startswith("https://"), "the portal address does not use https")
    insist(("accessClientId" in account) == ("accessClientSecret" in account), "the portal account file is incomplete")
    uuid.UUID(account["customerId"])
    return account


def sign_in(account):
    api = account["url"].rstrip("/") + "/api"
    headers = {}
    if "accessClientId" in account:  # Only while the portal is behind Cloudflare Access.
        headers = {"CF-Access-Client-Id": account["accessClientId"],
                   "CF-Access-Client-Secret": account["accessClientSecret"]}
    status, body = fetch(api + "/auth/sessions", "POST",
                         {"email": account["email"], "password": account["password"]}, headers)
    insist(status == 200, f"sign-in answered {status}")
    session = json.loads(body)
    token = session.get("accessToken")
    insist(isinstance(token, str) and re.fullmatch(r"[A-Za-z0-9_.-]+", token), "sign-in gave no usable access token")
    headers = {**headers, "Authorization": f"Bearer {token}"}
    try:
        insist(customer_id(session.get("customer")) == account["customerId"], "sign-in answered for another customer")
        status, body = fetch(api + "/customers/me", headers=headers)
        insist(status == 200, f"the profile answered {status}")
        insist(customer_id(json.loads(body)) == account["customerId"], "the profile is not the test account's")
    finally:
        ended, _ = fetch(api + "/auth/sessions/current", "DELETE", headers=headers)
    insist(ended == 204, f"sign-out answered {ended}")


def customer_id(body):
    return body.get("customerId") if isinstance(body, dict) else None
