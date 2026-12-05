import socket
import sys
import time
from pathlib import Path
from typing import Any

import psutil

_VIRTUAL_PREFIXES = (
    "lo",
    "veth",
    "docker",
    "br-",
    "virbr",
    "vethernet",
    "wsl",
    "loopback",
    "bluetooth",
    "teredo",
    "isatap",
    "local area connection*",
    "tailscale",
    "zerotier",
    "utun",
    "tun",
    "tap",
)

_VIRTUAL_KEYWORDS = (
    "vmware",
    "vmnet",
    "virtualbox",
    "vbox",
    "hyper-v",
    "vethernet",
    "wintun",
    "wireguard",
    "tailscale",
    "zerotier",
    "npcap",
    "clash",
    "mihomo",
    "sing-box",
)

_VIRTUAL_EXACT_NAMES = frozenset({"meta", "utun", "lo"})


def _is_virtual_nic(name: str, ipv4: list[str], ipv6: list[str]) -> bool:
    lowered = name.strip().lower()
    if lowered in _VIRTUAL_EXACT_NAMES:
        return True
    if any(lowered.startswith(prefix) for prefix in _VIRTUAL_PREFIXES):
        return True
    if any(keyword in lowered for keyword in _VIRTUAL_KEYWORDS):
        return True
    if ipv4 and all(addr.startswith("127.") for addr in ipv4):
        return True
    if not ipv4 and ipv6 and all(addr == "::1" for addr in ipv6):
        return True
    return False


NetCounters = dict[str, tuple[int, int, int, int, int, int]]


def _duplex_label(duplex: int) -> str | None:
    if duplex == psutil.NIC_DUPLEX_FULL:
        return "Full"
    if duplex == psutil.NIC_DUPLEX_HALF:
        return "Half"
    return None


def _parse_linux_snmp(text: str) -> dict[str, int]:
    """Parse Tcp.RetransSegs and Udp.RcvbufErrors/InErrors from /proc/net/snmp."""
    sections: dict[str, tuple[list[str], list[str]]] = {}
    pending_headers: dict[str, list[str]] = {}
    for raw_line in text.splitlines():
        if ":" not in raw_line:
            continue
        proto, rest = raw_line.split(":", 1)
        proto_key = proto.strip()
        tokens = rest.strip().split()
        if not tokens:
            continue
        if proto_key not in pending_headers:
            pending_headers[proto_key] = tokens
        else:
            sections[proto_key] = (pending_headers.pop(proto_key), tokens)

    result: dict[str, int] = {}
    wanted = {
        "Tcp": ("RetransSegs",),
        "Udp": ("RcvbufErrors", "InErrors"),
    }
    for proto_key, fields in wanted.items():
        pair = sections.get(proto_key)
        if not pair:
            continue
        headers, values = pair
        mapping = dict(zip(headers, values, strict=False))
        for field in fields:
            raw_val = mapping.get(field)
            if raw_val is not None and raw_val.lstrip("-").isdigit():
                result[f"{proto_key}.{field}"] = int(raw_val)
    return result


def read_linux_snmp(
    prev_snmp: dict[str, int] | None,
) -> tuple[dict[str, int] | None, dict[str, int] | None]:
    if not sys.platform.startswith("linux"):
        return None, prev_snmp
    snmp_path = Path("/proc/net/snmp")
    try:
        parsed = _parse_linux_snmp(snmp_path.read_text(encoding="utf-8", errors="replace"))
    except OSError:
        return None, prev_snmp
    if not parsed:
        return None, prev_snmp

    def _delta(key: str) -> int | None:
        if prev_snmp is None or key not in prev_snmp or key not in parsed:
            return None
        return max(0, parsed[key] - prev_snmp[key])

    summary: dict[str, int] = {}
    if "Tcp.RetransSegs" in parsed:
        summary["tcpRetransTotal"] = parsed["Tcp.RetransSegs"]
        d = _delta("Tcp.RetransSegs")
        if d is not None:
            summary["tcpRetransDelta"] = d
    if "Udp.RcvbufErrors" in parsed:
        summary["udpRcvbufErrTotal"] = parsed["Udp.RcvbufErrors"]
        d = _delta("Udp.RcvbufErrors")
        if d is not None:
            summary["udpRcvbufErrDelta"] = d
    if "Udp.InErrors" in parsed:
        summary["udpInErrTotal"] = parsed["Udp.InErrors"]
        d = _delta("Udp.InErrors")
        if d is not None:
            summary["udpInErrDelta"] = d
    return summary, parsed


def read_interfaces(
    prev_net: NetCounters | None,
    prev_net_ts: float | None,
) -> tuple[
    list[dict[str, Any]],
    NetCounters,
    float,
    float | None,
    float | None,
    dict[str, Any],
]:
    now_ts = time.monotonic()
    dt = (now_ts - prev_net_ts) if (prev_net is not None and prev_net_ts is not None) else 0.0
    has_delta = prev_net is not None and dt > 0.2

    addrs = psutil.net_if_addrs()
    stats = psutil.net_if_stats()
    try:
        counters = psutil.net_io_counters(pernic=True)
    except OSError:
        counters = {}

    current_counters: NetCounters = {}
    rows: list[dict[str, Any]] = []
    measured_nic = False
    observed_nic = False
    total_rx_kbps = 0.0
    total_tx_kbps = 0.0
    total_rx_mbps = 0.0
    total_tx_mbps = 0.0
    total_rx_pps = 0.0
    total_tx_pps = 0.0
    total_drop_delta = 0
    total_err_delta = 0
    total_drop_all = 0
    total_err_all = 0

    for name, addr_list in addrs.items():
        ipv4: list[str] = []
        ipv6: list[str] = []
        for snic in addr_list:
            if snic.family == socket.AF_INET and snic.address:
                ipv4.append(snic.address)
            elif snic.family == socket.AF_INET6 and snic.address:
                addr = snic.address.split("%", 1)[0]
                if not addr.startswith("fe80:"):
                    ipv6.append(addr)

        st = stats.get(name)
        is_up = bool(st.isup) if st else False
        speed_mbps = int(st.speed) if st and st.speed > 0 else None
        mtu = int(st.mtu) if st and st.mtu > 0 else None
        duplex = _duplex_label(st.duplex) if st else None
        is_virtual = _is_virtual_nic(name, ipv4, ipv6)

        rx_kbps: float | None = None
        tx_kbps: float | None = None
        rx_mbps: float | None = None
        tx_mbps: float | None = None
        link_util: float | None = None
        rx_pps: float | None = None
        tx_pps: float | None = None
        err_total: int | None = None
        drop_total: int | None = None
        err_delta: int | None = None
        drop_delta: int | None = None
        bytes_recv_gib: float | None = None
        bytes_sent_gib: float | None = None

        io = counters.get(name)
        if io is not None:
            err_total = int(io.errin + io.errout)
            drop_total = int(io.dropin + io.dropout)
            bytes_recv_gib = round(io.bytes_recv / (1024**3), 2)
            bytes_sent_gib = round(io.bytes_sent / (1024**3), 2)
            current_counters[name] = (
                int(io.bytes_recv),
                int(io.bytes_sent),
                int(io.packets_recv),
                int(io.packets_sent),
                err_total,
                drop_total,
            )
            if is_up and not is_virtual:
                observed_nic = True
                total_err_all += err_total
                total_drop_all += drop_total
            if has_delta and prev_net is not None and name in prev_net:
                prev_rx, prev_tx, prev_prx, prev_ptx, prev_err, prev_drop = prev_net[name]
                rx_kbps = round(max(0, io.bytes_recv - prev_rx) / 1024.0 / dt, 1)
                tx_kbps = round(max(0, io.bytes_sent - prev_tx) / 1024.0 / dt, 1)
                rx_mbps = round(max(0, io.bytes_recv - prev_rx) * 8.0 / 1_000_000.0 / dt, 2)
                tx_mbps = round(max(0, io.bytes_sent - prev_tx) * 8.0 / 1_000_000.0 / dt, 2)
                rx_pps = round(max(0, io.packets_recv - prev_prx) / dt, 1)
                tx_pps = round(max(0, io.packets_sent - prev_ptx) / dt, 1)
                err_delta = max(0, err_total - prev_err)
                drop_delta = max(0, drop_total - prev_drop)
                if speed_mbps:
                    link_util = round(min(100.0, max(rx_mbps, tx_mbps) * 100.0 / speed_mbps), 1)
                if is_up and not is_virtual:
                    measured_nic = True
                    total_rx_kbps += rx_kbps
                    total_tx_kbps += tx_kbps
                    total_rx_mbps += rx_mbps
                    total_tx_mbps += tx_mbps
                    total_rx_pps += rx_pps
                    total_tx_pps += tx_pps
                    total_drop_delta += drop_delta
                    total_err_delta += err_delta

        combined = ipv4 + ipv6
        rows.append(
            {
                "name": name,
                "ipv4": ipv4,
                "ipv6": ipv6,
                "addresses": " ".join(combined) if combined else "无已分配地址",
                "isUp": is_up,
                "isVirtual": is_virtual,
                "speedMbps": speed_mbps,
                "speed": f"{speed_mbps} Mbps" if speed_mbps else "",
                "mtu": mtu,
                "duplex": duplex,
                "rxKbps": rx_kbps,
                "txKbps": tx_kbps,
                "rxMbps": rx_mbps,
                "txMbps": tx_mbps,
                "linkUtilPercent": link_util,
                "rxPps": rx_pps,
                "txPps": tx_pps,
                "errTotal": err_total,
                "dropTotal": drop_total,
                "errDelta": err_delta,
                "dropDelta": drop_delta,
                "bytesRecvGiB": bytes_recv_gib,
                "bytesSentGiB": bytes_sent_gib,
            }
        )

    rows.sort(
        key=lambda r: (not r["isUp"], r["isVirtual"], not bool(r["ipv4"]), str(r["name"]).lower())
    )
    agg_rx = round(total_rx_kbps, 1) if measured_nic else None
    agg_tx = round(total_tx_kbps, 1) if measured_nic else None
    summary: dict[str, Any] = {
        "rxMbps": round(total_rx_mbps, 2) if measured_nic else None,
        "txMbps": round(total_tx_mbps, 2) if measured_nic else None,
        "rxPps": round(total_rx_pps, 1) if measured_nic else None,
        "txPps": round(total_tx_pps, 1) if measured_nic else None,
        "dropDelta": total_drop_delta if measured_nic else None,
        "errDelta": total_err_delta if measured_nic else None,
        "dropTotal": total_drop_all if observed_nic else None,
        "errTotal": total_err_all if observed_nic else None,
    }
    return rows, current_counters, now_ts, agg_rx, agg_tx, summary
