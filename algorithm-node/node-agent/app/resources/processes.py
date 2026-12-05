"""Discover node processes and listening sockets, then sample only those processes."""

import os
import socket
import time
from datetime import UTC, datetime
from typing import Any

import psutil

from app.resources.metrics import mib, now

type Targets = list[tuple[psutil.Process, list[int]]]


def _socket_inventory() -> tuple[dict[str, int] | None, dict[int, list[int]] | None]:
    try:
        conns = psutil.net_connections(kind="inet")
    except (psutil.AccessDenied, OSError, RuntimeError):
        return None, None
    ports: dict[int, set[int]] = {}
    established = 0
    time_wait = 0
    listen = 0
    udp = 0
    for conn in conns:
        if conn.type == socket.SOCK_DGRAM:
            udp += 1
        elif conn.status == psutil.CONN_ESTABLISHED:
            established += 1
        elif conn.status == psutil.CONN_TIME_WAIT:
            time_wait += 1
        elif conn.status == psutil.CONN_LISTEN:
            listen += 1
            if conn.pid and conn.laddr:
                ports.setdefault(conn.pid, set()).add(conn.laddr.port)
    return {
        "established": established,
        "timeWait": time_wait,
        "listen": listen,
        "udp": udp,
    }, {pid: sorted(values) for pid, values in ports.items()}


def _per_proc_listening_ports(proc: psutil.Process) -> list[int]:
    try:
        conns = proc.net_connections(kind="inet")
    except (psutil.AccessDenied, psutil.NoSuchProcess, OSError, RuntimeError):
        return []
    return sorted({int(c.laddr.port) for c in conns if c.status == psutil.CONN_LISTEN and c.laddr})


def _discover(runtime_port: int, port_map: dict[int, list[int]] | None) -> Targets:
    agent_pid = os.getpid()
    runtime_pids = {pid for pid, ports in (port_map or {}).items() if runtime_port in ports}

    candidates: dict[int, psutil.Process] = {}
    fallback: dict[int, list[int]] = {}
    for proc in psutil.process_iter(["pid", "name"]):
        try:
            pid = int(proc.info["pid"])
            raw_name = str(proc.info.get("name") or "")
        except (psutil.NoSuchProcess, psutil.AccessDenied, TypeError, ValueError):
            continue
        base_name = raw_name.lower().removesuffix(".exe")
        if pid == agent_pid or pid in runtime_pids or base_name == "mediaserver":
            candidates[pid] = proc
        elif port_map is None and base_name.startswith(("python", "uvicorn")):
            ports = _per_proc_listening_ports(proc)
            fallback[pid] = ports
            if runtime_port in ports:
                candidates[pid] = proc

    if agent_pid not in candidates:
        try:
            candidates[agent_pid] = psutil.Process(agent_pid)
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            pass

    targets = []
    for pid, proc in candidates.items():
        known = port_map.get(pid, []) if port_map is not None else fallback.get(pid)
        targets.append((proc, known if known is not None else _per_proc_listening_ports(proc)))
    return targets


def _read_processes(targets: Targets) -> list[dict[str, Any]]:
    now_wall = time.time()
    rows: list[dict[str, Any]] = []
    for proc, ports in targets:
        pid = proc.pid
        try:
            if not proc.is_running():
                continue
            with proc.oneshot():
                name = proc.name()
                mem = proc.memory_info()
                cpu_times = proc.cpu_times()
                create_time = float(proc.create_time())
                threads = int(proc.num_threads())
        except (psutil.NoSuchProcess, psutil.AccessDenied, OSError):
            continue
        start_iso = datetime.fromtimestamp(create_time, tz=UTC).isoformat(timespec="seconds")
        rows.append(
            {
                "pid": pid,
                "name": name,
                "rssMiB": mib(mem.rss),
                "cpuSeconds": float(cpu_times.user + cpu_times.system),
                "start": start_iso,
                "threads": threads,
                "uptimeSeconds": int(max(0.0, now_wall - create_time)),
                "ports": ports,
            }
        )
    rows.sort(key=lambda r: (r["pid"] != os.getpid(), int(r["pid"])))
    return rows


class ProcessInventory:
    def __init__(self) -> None:
        self.targets: Targets = []
        self.sockets: dict[str, int] | None = None
        self.sampled_at = ""
        self.refresh_after = 0.0

    def sample(self, runtime_port: int) -> list[dict[str, Any]]:
        if time.monotonic() >= self.refresh_after:
            self.sockets, ports = _socket_inventory()
            self.targets = _discover(runtime_port, ports)
            self.sampled_at = now()
            self.refresh_after = time.monotonic() + 30.0
        return _read_processes(self.targets)
