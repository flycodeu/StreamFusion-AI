import os
import platform
import time
from typing import Any

from app.config.settings import Settings
from app.environment.discovery.records import Observation
from app.resources import gpu
from app.supervision.health import read_runtime_health
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable


def _format_device_label(active: object) -> str:
    if active == "cuda":
        return "GPU (CUDA)"
    if active == "cpu":
        return "CPU"
    if active == "unavailable":
        return "GPU 不可用"
    return "未知"


def probe_runtime(config: Settings) -> Observation:
    started = time.perf_counter()
    endpoint = f"127.0.0.1:{config.runtime_port}"
    health = read_runtime_health(config.runtime_port, timeout=0.8)
    details: dict[str, Any] = {
        "host": "127.0.0.1",
        "port": config.runtime_port,
        "runtimeMode": health.mode,
        "httpStatus": health.http_status,
    }
    device_tag = ""
    if health.healthy:
        state = "运行正常"
        try:
            caps = RuntimeClient(config, timeout=0.8).capabilities()
            inf = caps.get("inference")
            if isinstance(inf, dict):
                device_tag = _format_device_label(inf.get("activeDevice"))
                details["inferenceDevice"] = device_tag
                details["configuredDevice"] = inf.get("configuredDevice")
                details["activeProvider"] = inf.get("activeProvider")
                details["onnxruntimeVersion"] = inf.get("onnxruntimeVersion")
        except RuntimeUnavailable:
            pass
    elif health.http_status == 200:
        state = "响应格式异常"
    elif health.http_status is None:
        state = "未连接"
    else:
        state = f"HTTP {health.http_status}"
    latency_ms = int(round((time.perf_counter() - started) * 1000))
    version_parts = [p for p in (health.mode or "", device_tag) if p]
    return Observation(
        name="Algorithm Runtime",
        state=state,
        source="本机健康检查",
        details=details,
        key="runtime",
        category="runtime",
        level="ok" if health.healthy else "warn",
        latencyMs=latency_ms,
        impact="",
        advice="" if health.healthy else f"请确认 runtime 服务监听 {endpoint}",
        versionShort=" · ".join(version_parts),
        endpoint=endpoint,
        envKeys=["SF_AGENT_RUNTIME_PORT"],
        envTemplate=f"SF_AGENT_RUNTIME_PORT={config.runtime_port}",
    )


def probe_node_runtime(config: Settings) -> Observation:
    started = time.perf_counter()
    work_dir = config.work_dir
    writable = (
        os.access(work_dir, os.W_OK) if work_dir.exists() else os.access(work_dir.parent, os.W_OK)
    )
    gpus = gpu.nvidia()
    smi = gpu.nvidia_versions()
    py_ver = platform.python_version()
    details: dict[str, Any] = {
        "pythonVersion": py_ver,
        "environment": config.environment,
        "workDir": str(work_dir),
        "writable": writable,
        "tlsEnabled": bool(config.tls_cert and config.tls_key),
        "platformMode": "平台同步" if config.platform_url else "单机模式",
        "nodeId": config.node_id or "未绑定",
        "gpuDetected": len(gpus),
        "gpuModel": gpus[0].get("name") if gpus else "未检测到",
        "nvidiaDriver": smi.get("driverVersion") or (gpus[0].get("driver") if gpus else "未安装"),
        "cudaVersion": smi.get("cudaVersion") or "—",
    }
    level = "ok" if writable else "error"
    state = "就绪" if writable else "工作目录不可写"
    advice = "" if writable else f"检查 {work_dir} 的目录权限"
    latency_ms = int(round((time.perf_counter() - started) * 1000))

    return Observation(
        name="Node Agent 本地环境",
        state=state,
        source="进程引导配置",
        details=details,
        key="node",
        category="runtime",
        level=level,
        latencyMs=latency_ms,
        impact="",
        advice=advice,
        versionShort=f"Python {py_ver}",
        endpoint=str(work_dir),
        envKeys=["SF_NODE_ENV", "SF_AGENT_HOST", "SF_AGENT_PORT", "SF_AGENT_WORK_DIR"],
        envTemplate=(
            f"SF_AGENT_HOST={config.host}\n"
            f"SF_AGENT_PORT={config.port}\n"
            f"SF_AGENT_WORK_DIR={work_dir}"
        ),
    )
