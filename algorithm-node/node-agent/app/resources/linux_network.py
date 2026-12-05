import ipaddress
import socket
import struct
import sys
from pathlib import Path


def kernel_addresses() -> dict[str, list[str]]:
    if sys.platform != "linux":
        return {}
    import fcntl

    result: dict[str, list[str]] = {}
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        for _, name in socket.if_nameindex():
            result[name] = []
            try:
                reply = fcntl.ioctl(sock.fileno(), 0x8915, struct.pack("256s", name.encode()[:15]))
                result[name].append(socket.inet_ntoa(reply[20:24]))
            except OSError:
                continue
    path = Path("/proc/net/if_inet6")
    if path.exists():
        for line in path.read_text().splitlines():
            addr, _, _, _, _, name = line.split()
            result.setdefault(name, []).append(str(ipaddress.IPv6Address(int(addr, 16))))
    return result
