#!/usr/bin/env python3
"""Testing-only STARTTLS sink for one synthetic RoomScanner account."""
import asyncio
import email
import os
from pathlib import Path
import re
import ssl

RECIPIENT = "roomscanner-508-checkout@example.invalid"
OUTPUT = Path("/run/rs508-mail/activation")
CREDENTIALS = Path(os.environ["CREDENTIALS_DIRECTORY"])


async def session(reader, writer):
    tls = False
    recipient = False

    async def reply(line):
        writer.write((line + "\r\n").encode())
        await writer.drain()

    try:
        async with asyncio.timeout(30):
            await reply("220 testing.roomscanner.invalid ESMTP")
            while line := await reader.readline():
                command = line.decode("ascii", "strict").strip()
                upper = command.upper()
                if upper.startswith("EHLO "):
                    await reply("250-testing.roomscanner.invalid")
                    await reply("250 STARTTLS" if not tls else "250 OK")
                elif upper == "STARTTLS" and not tls:
                    await reply("220 Ready for TLS")
                    await writer.start_tls(context)
                    tls = True
                elif upper.startswith("MAIL FROM:") and tls:
                    recipient = False
                    await reply("250 OK")
                elif upper.startswith("RCPT TO:") and tls:
                    address = command.split(":", 1)[1].strip().strip("<>").lower()
                    recipient = address == RECIPIENT
                    await reply("250 OK" if recipient else "550 Recipient rejected")
                elif upper == "DATA" and tls and recipient:
                    await reply("354 End with <CRLF>.<CRLF>")
                    body = bytearray()
                    while True:
                        part = await reader.readline()
                        if not part or part == b".\r\n":
                            break
                        body.extend(part)
                        if len(body) > 16384:
                            raise ValueError("Message too large")
                    message = email.message_from_bytes(bytes(body))
                    if message["To"] != RECIPIENT or message["Subject"] != "Activate your RoomScanner account":
                        await reply("550 Message rejected")
                        continue
                    match = re.search(rb"/activate#token=([AB]\.[A-Za-z0-9_-]{43})", bytes(body))
                    if not match:
                        # Jakarta Mail may encode the body as quoted-printable or base64.
                        decoded = message.get_payload(decode=True) or b""
                        match = re.search(rb"/activate#token=([AB]\.[A-Za-z0-9_-]{43})", decoded)
                    if not match:
                        await reply("550 Activation link missing")
                        continue
                    fd = os.open(OUTPUT, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
                    with os.fdopen(fd, "wb") as out:
                        out.write(match.group(1))
                    recipient = False
                    await reply("250 Stored in isolated Testing sink")
                elif upper == "QUIT":
                    await reply("221 Bye")
                    break
                else:
                    await reply("550 Command rejected")
    except (ValueError, UnicodeError, TimeoutError, OSError, asyncio.IncompleteReadError):
        pass
    finally:
        writer.close()


async def main():
    global context
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(CREDENTIALS / "server.crt", CREDENTIALS / "server.key")
    server = await asyncio.start_server(session, "172.31.250.1", 1587, limit=16384)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
