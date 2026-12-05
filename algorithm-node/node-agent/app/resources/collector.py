import os
import platform
import shutil
import sys
import time
from pathlib import Path
from threading import local
from typing import Any

import psutil

from app.resources.metrics import mib
from app.resources.network import NetCounters, read_interfaces, read_linux_snmp
from app.resources.processes import ProcessInventory

_cpu_baseline = local()


def _linux_os_name() -> str | None:
    os_release = Path("/etc/os-release")
    if not os_release.is_file():
        return None
    try:
        for line in os_release.read_text(encoding="utf-8", errors="replace").splitlines():
            if line.startswith("PRETTY_NAME="):
                return line.split("=", 1)[1].strip().strip('"').strip("'")
    except OSError:
        return None
    return None


def _cpu_model() -> str:
    if sys.platform.startswith("linux"):
        cpuinfo = Path("/proc/cpuinfo")
        if cpuinfo.is_file():
            try:
                for line in cpuinfo.read_text(encoding="utf-8", errors="replace").splitlines():
                    if ":" in line:
                        key, val = line.split(":", 1)
                        if key.strip() in {"model name", "Hardware"} and val.strip():
                            return val.strip()
            except OSError:
                pass
    elif sys.platform == "win32":
        try:
            import winreg

            with winreg.OpenKey(
                winreg.HKEY_LOCAL_MACHINE,
                r"HARDWARE\DESCRIPTION\System\CentralProcessor\0",
            ) as key:
                value, _ = winreg.QueryValueEx(key, "ProcessorNameString")
                if isinstance(value, str) and value.strip():
                    return value.strip()
        except OSError:
            pass
    return platform.processor() or platform.machine()


def _drm_gpus() -> list[dict[str, Any]]:
    if not sys.platform.startswith("linux"):
        return []
    cards: list[dict[str, Any]] = []
    drm_root = Path("/sys/class/drm")
    if not drm_root.is_dir():
        return cards
    for device in drm_root.glob("card[0-9]*/device"):
        if not device.parent.name[4:].isdecimal():
            continue
        try:
            cards.append(
                {
                    "name": device.parent.name,
                    "device": device.resolve().name,
                    "driver": (device / "driver").resolve().name,
                    "source": "Linux DRM",
                }
            )
        except OSError:
            continue
    return cards


def collect_static() -> dict[str, Any]:
    os_name = _linux_os_name() if sys.platform.startswith("linux") else None
    system_name = os_name or platform.platform()
    return {
        "host": platform.node(),
        "system": system_name,
        "architecture": platform.machine(),
        "cpu": _cpu_model(),
        "physical": psutil.cpu_count(logical=False),
        "logical": psutil.cpu_count(logical=True),
        "drmGpus": _drm_gpus(),
    }


def _collect_disk_io(
    prev_disk: tuple[int, int] | None,
    prev_disk_ts: float | None,
) -> tuple[float | None, float | None, tuple[int, int] | None, float]:
    now_ts = time.monotonic()
    dt = (now_ts - prev_disk_ts) if (prev_disk is not None and prev_disk_ts is not None) else 0.0
    try:
        io = psutil.disk_io_counters()
    except (OSError, RuntimeError):
        return None, None, None, now_ts
    if io is None:
        return None, None, None, now_ts
    current = (int(io.read_bytes), int(io.write_bytes))
    if prev_disk is not None and dt > 0.2:
        read_kbps = round(max(0, current[0] - prev_disk[0]) / 1024.0 / dt, 1)
        write_kbps = round(max(0, current[1] - prev_disk[1]) / 1024.0 / dt, 1)
        return read_kbps, write_kbps, current, now_ts
    return None, None, current, now_ts


def _cpu_frequency_mhz() -> float | None:
    try:
        freq = psutil.cpu_freq()
    except (OSError, NotImplementedError, AttributeError):
        return None
    if freq is None or not freq.current or freq.current <= 0:
        return None
    return float(round(float(freq.current), 0))


def _host_uptime_seconds() -> int | None:
    try:
        return int(max(0.0, time.time() - float(psutil.boot_time())))
    except OSError:
        return None


class HostMetrics:
    def __init__(self, work_dir: Path, runtime_port: int) -> None:
        self.work_dir = work_dir
        self.runtime_port = runtime_port
        self.inventory = ProcessInventory()
        self.net: NetCounters | None = None
        self.net_ts: float | None = None
        self.disk: tuple[int, int] | None = None
        self.disk_ts: float | None = None
        self.snmp: dict[str, int] | None = None

    def read(self) -> dict[str, Any]:
        per_core = [round(float(v), 1) for v in psutil.cpu_percent(interval=None, percpu=True)]
        if not getattr(_cpu_baseline, "ready", False):
            per_core = []
            _cpu_baseline.ready = True
        cpu_active = sum(1 for v in per_core if v >= 20.0) if per_core else None
        cpu_busy = sum(1 for v in per_core if v >= 70.0) if per_core else None
        cpu_percent = round(sum(per_core) / len(per_core), 1) if per_core else None
        load_avg: list[float] | None = None
        if hasattr(os, "getloadavg"):
            try:
                load_avg = [round(val, 2) for val in os.getloadavg()]
            except OSError:
                load_avg = None

        vm = psutil.virtual_memory()
        mem_total = mib(vm.total)
        mem_avail = mib(vm.available)
        mem_used = round(max(0.0, mem_total - mem_avail), 1)

        dynamic: dict[str, Any] = {
            "cpuPercent": cpu_percent,
            "cpuPerCore": per_core,
            "cpuActiveCores": cpu_active,
            "cpuBusyCores": cpu_busy,
            "cpuFreqMhz": _cpu_frequency_mhz(),
            "hostUptimeSeconds": _host_uptime_seconds(),
            "loadAvg": load_avg,
            "memoryTotalMiB": mem_total,
            "memoryAvailableMiB": mem_avail,
            "memoryUsedMiB": mem_used,
            "memoryPercent": round(float(vm.percent), 1),
        }

        try:
            disk = shutil.disk_usage(self.work_dir)
            disk_total = mib(disk.total)
            disk_used = mib(disk.used)
            disk_free = mib(disk.free)
            dynamic.update(
                {
                    "diskTotalMiB": disk_total,
                    "diskUsedMiB": disk_used,
                    "diskFreeMiB": disk_free,
                    "diskPercent": round(100.0 * disk.used / disk.total, 1)
                    if disk.total > 0
                    else None,
                }
            )
        except OSError:
            pass

        disk_read_kbps, disk_write_kbps, disk_counters, disk_ts = _collect_disk_io(
            self.disk, self.disk_ts
        )
        dynamic["diskReadKbps"] = disk_read_kbps
        dynamic["diskWriteKbps"] = disk_write_kbps

        nics, current_counters, net_ts, rx_kbps, tx_kbps, net_summary = read_interfaces(
            self.net, self.net_ts
        )
        dynamic["processes"] = self.inventory.sample(self.runtime_port)
        net_summary["sockets"] = self.inventory.sockets
        net_summary["socketsSampledAt"] = self.inventory.sampled_at
        linux_snmp, snmp_counters = read_linux_snmp(self.snmp)
        net_summary["linuxSnmp"] = linux_snmp

        dynamic["network"] = nics
        dynamic["netRxKbps"] = rx_kbps
        dynamic["netTxKbps"] = tx_kbps
        dynamic["networkSummary"] = net_summary
        self.disk, self.disk_ts = disk_counters, disk_ts
        self.net, self.net_ts = current_counters, net_ts
        self.snmp = snmp_counters
        return dynamic
