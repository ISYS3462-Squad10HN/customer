#!/usr/bin/env python3
"""Production sandbox-only STARTTLS sink for one synthetic RoomScanner account."""
import asyncio
import email
from email import policy
import os
from pathlib import Path
import re
import ssl
import tempfile
import time

RECIPIENT = "roomscanner-508-production@example.invalid"
SENDER = "roomscanner@example.invalid"
SUBJECT = "Activate your RoomScanner account"
OUTPUT = Path("/run/rs508-prod-mail/activation")
RETENTION = 15 * 60
MAX_MESSAGE = 16384
LINK = re.compile(
    rb"https://roomscanner\.itsb1n\.id\.vn/activate#token="
    rb"([AB]\.[A-Za-z0-9_-]{43})(?![A-Za-z0-9_-])"
)


def activation_token(body):
    message = email.message_from_bytes(body, policy=policy.default)
    if (message.defects or message.get_content_type() != "text/plain"
            or message.get_all("From") != [SENDER]
            or message.get_all("To") != [RECIPIENT]
            or message.get_all("Subject") != [SUBJECT]):
        return None
    matches = LINK.findall(message.get_payload(decode=True) or b"")
    return matches[0] if len(matches) == 1 else None


def stage_token(output, token):
    with tempfile.NamedTemporaryFile(dir=output.parent, prefix=".activation-",
                                     delete=False) as candidate:
        path = Path(candidate.name)
        try:
            candidate.write(token)
            candidate.flush()
            os.fsync(candidate.fileno())
        except BaseException:
            path.unlink(missing_ok=True)
            raise
    return path


def expire_records(output, now=None):
    now = time.time() if now is None else now
    for path in (output, *output.parent.glob(".activation-*")):
        try:
            if now - path.lstat().st_mtime >= RETENTION:
                path.unlink(missing_ok=True)
        except FileNotFoundError:
            pass


async def session(reader, writer, context, output=OUTPUT):
    tls = greeted = sender = recipient = False

    async def reply(line):
        writer.write((line + "\r\n").encode("ascii"))
        await writer.drain()

    try:
        async with asyncio.timeout(30):
            await reply("220 production.roomscanner.invalid ESMTP")
            while line := await reader.readline():
                command = line.decode("ascii", "strict").strip()
                upper = command.upper()
                if upper.startswith("EHLO "):
                    greeted = True
                    await reply("250-production.roomscanner.invalid")
                    await reply("250 STARTTLS" if not tls else "250 OK")
                elif upper == "STARTTLS" and greeted and not tls:
                    await reply("220 Ready for TLS")
                    await writer.start_tls(context)
                    tls = True
                    greeted = sender = recipient = False
                elif upper.startswith("MAIL FROM:") and tls and greeted:
                    sender = command.split(":", 1)[1].strip().lower() == f"<{SENDER}>"
                    recipient = False
                    await reply("250 OK" if sender else "550 Sender rejected")
                elif upper.startswith("RCPT TO:") and tls and sender:
                    recipient = command.split(":", 1)[1].strip().lower() == f"<{RECIPIENT}>"
                    await reply("250 OK" if recipient else "550 Recipient rejected")
                elif upper == "DATA" and tls and sender and recipient:
                    await reply("354 End with <CRLF>.<CRLF>")
                    body = bytearray()
                    while True:
                        part = await reader.readline()
                        if not part:
                            raise ValueError("Incomplete DATA")
                        if part == b".\r\n":
                            break
                        body.extend(part[1:] if part.startswith(b"..") else part)
                        if len(body) > MAX_MESSAGE:
                            raise ValueError("Message too large")
                    token = activation_token(bytes(body))
                    sender = recipient = False
                    if token is None:
                        await reply("550 Message rejected")
                        continue
                    candidate = None
                    try:
                        candidate = stage_token(output, token)
                        candidate.replace(output)
                    except OSError:
                        await reply("451 Temporary storage failure")
                        continue
                    finally:
                        if candidate is not None:
                            candidate.unlink(missing_ok=True)
                    # A lost reply after the commit is safe to retry.
                    await reply("250 Accepted")
                elif upper == "RSET":
                    sender = recipient = False
                    await reply("250 OK")
                elif upper == "QUIT":
                    await reply("221 Bye")
                    break
                else:
                    await reply("550 Command rejected")
    except (ValueError, UnicodeError, TimeoutError, OSError, asyncio.IncompleteReadError):
        pass
    finally:
        writer.close()


async def cleanup():
    while True:
        expire_records(OUTPUT)
        await asyncio.sleep(30)


async def main():
    credentials = Path(os.environ["CREDENTIALS_DIRECTORY"])
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(credentials / "server.crt", credentials / "server.key")
    server = await asyncio.start_server(
        lambda reader, writer: session(reader, writer, context),
        "172.31.251.1", 1587, limit=MAX_MESSAGE)
    async with server, asyncio.TaskGroup() as tasks:
        tasks.create_task(cleanup())
        tasks.create_task(server.serve_forever())


if __name__ == "__main__":
    asyncio.run(main())
