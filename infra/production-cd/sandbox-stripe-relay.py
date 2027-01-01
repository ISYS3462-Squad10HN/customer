#!/usr/bin/env python3
"""TLS pass-through for the one Production Commerce container."""
import asyncio
import socket
import sys

PEER = "172.31.252.2"
active = 0


async def pump(reader, writer):
    while data := await reader.read(16384):
        writer.write(data)
        await writer.drain()
    writer.write_eof()


async def handle(reader, writer, interface, source, target):
    global active
    upstream = None
    if writer.get_extra_info("peername")[0] != PEER or active >= 16:
        writer.close()
        return
    active += 1
    try:
        async with asyncio.timeout(90):
            index = socket.if_nametoindex(interface)
            sock = socket.socket(socket.AF_INET6, socket.SOCK_STREAM)
            sock.setblocking(False)
            try:
                sock.bind((source, 0, 0, index))
                await asyncio.get_running_loop().sock_connect(sock, (target, 8443, 0, index))
                remote, upstream = await asyncio.open_connection(sock=sock)
            except BaseException:
                sock.close()
                raise
            async with asyncio.TaskGroup() as tasks:
                tasks.create_task(pump(reader, upstream))
                tasks.create_task(pump(remote, writer))
    except (OSError, TimeoutError, ExceptionGroup):
        pass
    finally:
        active -= 1
        writer.close()
        if upstream:
            upstream.close()


async def main():
    interface, source, target = sys.argv[1:]
    listener = socket.socket(fileno=3)
    listener.setblocking(False)
    server = await asyncio.start_server(
        lambda reader, writer: handle(reader, writer, interface, source, target), sock=listener)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
