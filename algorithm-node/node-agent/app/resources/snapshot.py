import os
import time
from collections import deque
from typing import Any

import psutil

from app.config.settings import Settings
from app.resources import collector, gpu
from app.resources.metrics import now
from app.supervision.health import read_runtime_health
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from app.tasks.capacity import node_capacity


class SnapshotCollector:
    def __init__(self, config: Settings) -> None:
        self.config = config
        self.metrics = collector.HostMetrics(config.work_dir, config.runtime_port)
        self.history: deque[dict[str, Any]] = deque(maxlen=24)
        self.previous: dict[tuple[int, str], tuple[float, float]] = {}
        self._static_data: dict[str, Any] = {}
        self._static_last = 0.0

    def collect(self) -> dict[str, Any]:
        now_mono = time.monotonic()
        if not self._static_data or now_mono - self._static_last >= 60.0:
            self._static_data = collector.collect_static()
            self._static_data["nvidiaVersions"] = gpu.nvidia_versions()
            self._static_last = now_mono

        static = dict(self._static_data)
        drm_gpus: list[dict[str, Any]] = list(static.pop("drmGpus", []))
        smi_info: dict[str, Any] = dict(static.pop("nvidiaVersions", {}))

        result: dict[str, Any] = {
            "host": static.get("host", ""),
            "system": static.get("system", ""),
            "architecture": static.get("architecture", ""),
            "cpu": static.get("cpu"),
            "physical": static.get("physical"),
            "logical": static.get("logical"),
            "network": [],
            "gpus": [],
            "processes": [],
        }

        try:
            result.update(self.metrics.read())
        except (OSError, ValueError, KeyError, psutil.Error):
            result["samplingError"] = "系统采集失败，请检查进程权限和系统工具"

        nvidia_cards = gpu.nvidia()
        runtime_ok = read_runtime_health(self.config.runtime_port).healthy
        inference_info: dict[str, Any] = {
            "runtimeOnline": runtime_ok,
            "configuredDevice": None,
            "activeDevice": None,
            "activeProvider": None,
            "cudaAvailable": None,
            "availableProviders": [],
            "onnxruntimeVersion": None,
            "runningTasks": None,
            "maxTasks": None,
            "availableSlots": None,
        }
        if runtime_ok:
            try:
                caps = RuntimeClient(self.config, timeout=0.8).capabilities()
                raw_inf = caps.get("inference")
                if isinstance(raw_inf, dict):
                    inference_info.update(
                        {
                            "configuredDevice": raw_inf.get("configuredDevice"),
                            "activeDevice": raw_inf.get("activeDevice"),
                            "activeProvider": raw_inf.get("activeProvider"),
                            "cudaAvailable": raw_inf.get("cudaAvailable"),
                            "availableProviders": list(raw_inf.get("availableProviders") or []),
                            "onnxruntimeVersion": raw_inf.get("onnxruntimeVersion"),
                        }
                    )
                if isinstance(caps.get("runningTasks"), int):
                    inference_info["runningTasks"] = caps["runningTasks"]
                inference_info.update(node_capacity(caps, self.config.max_tasks))
            except RuntimeUnavailable:
                pass

        result["agentPid"] = os.getpid()
        result["agentPort"] = self.config.port
        result["runtimePort"] = self.config.runtime_port
        result["runtimeHealthy"] = runtime_ok
        result["nodeId"] = self.config.node_id
        result["nodeName"] = self.config.node_name
        result["platformConfigured"] = bool(self.config.platform_url)
        result["environment"] = self.config.environment
        sampled_at = now()
        result["sampledAt"] = sampled_at

        measured = time.monotonic()
        previous = self.previous
        self.previous = {}
        agent_pid = os.getpid()
        for proc in result["processes"]:
            key = (int(proc["pid"]), str(proc["start"]))
            total = float(proc.pop("cpuSeconds"))
            self.previous[key] = (measured, total)
            if key in previous:
                interval = measured - previous[key][0]
                if interval > 0.05:
                    proc["cpuPercent"] = round(
                        100.0 * max(0.0, total - previous[key][1]) / interval, 2
                    )
                    proc["windowSeconds"] = round(interval, 1)
            proc_name = str(proc.get("name", ""))
            if proc["pid"] == agent_pid:
                proc["service"] = "Node Agent"
            elif runtime_ok and self.config.runtime_port in proc.get("ports", []):
                proc["service"] = "Algorithm Runtime"
            elif proc_name.lower().removesuffix(".exe") == "mediaserver":
                proc["service"] = "ZLMediaKit"
            else:
                proc["service"] = proc_name

        cards: list[dict[str, Any]] = [dict(c) for c in nvidia_cards]
        cards.extend(
            c
            for c in drm_gpus
            if not nvidia_cards
            or ("nvidia" not in str(c.get("name", "")).lower() and c.get("driver") != "nvidia")
        )
        result["gpus"] = cards
        gpu_summary = gpu.summarize(cards, smi_info=smi_info)
        result["gpuSummary"] = gpu_summary
        result["inference"] = inference_info

        net_summary = result.get("networkSummary") or {}
        point = {
            "at": sampled_at,
            "cpu": result.get("cpuPercent"),
            "mem": result.get("memoryPercent"),
            "gpu": gpu_summary.get("gpuPercent"),
            "vram": gpu_summary.get("vramPercent"),
            "rxKbps": result.get("netRxKbps"),
            "txKbps": result.get("netTxKbps"),
            "rxMbps": net_summary.get("rxMbps"),
            "txMbps": net_summary.get("txMbps"),
        }
        self.history.append(point)
        result["history"] = list(self.history)
        return result
