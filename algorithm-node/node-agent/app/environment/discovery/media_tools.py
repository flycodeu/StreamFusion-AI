import os
import re
import shutil
import subprocess
import time
from pathlib import Path

from app.config.profile import PROJECT_DIR
from app.environment.discovery.records import Observation

_VERSION_RE = re.compile(r"\b(\d+\.\d+(?:\.\d+)?(?:-[A-Za-z0-9._]+)?)")


def probe(name: str, binary: str, configured: Path | None, flag: str) -> Observation:
    started = time.perf_counter()
    key = binary.split("-")[0].lower()
    env_var = "SF_AGENT_GST_BIN" if key == "gst" else f"SF_AGENT_{key.upper()}_BIN"
    if key == "gst":
        key = "gstreamer"
        env_var = "SF_AGENT_GSTREAMER_BIN"
    software = PROJECT_DIR.parent / "software"
    suffix = ".exe" if os.name == "nt" else ""
    candidates = (base / (binary + suffix) for base in (software / key / "bin", software / key))
    bundled = next((candidate for candidate in candidates if candidate.is_file()), None)
    path = (
        str(PROJECT_DIR.parent / configured)
        if configured
        else (str(bundled) if bundled else shutil.which(binary))
    )
    result = Observation(
        name,
        "未发现",
        "指定路径" if configured else ("节点 software 目录" if bundled else "Agent 进程 PATH"),
        key=key,
        category="media",
        level="warn",
        impact="",
        advice=f"未在 PATH 中找到 {binary}，可配置 {env_var}",
        endpoint=path or "",
        envKeys=[env_var],
        envTemplate=f"{env_var}=/usr/bin/{binary}",
    )
    if path:
        result.details["path"] = path
        result.endpoint = path
        try:
            output = subprocess.run(
                [path, flag],
                capture_output=True,
                timeout=3,
                check=True,
                encoding="utf-8",
                errors="replace",
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            ).stdout
            first_line = next((line[:220] for line in output.splitlines() if line.strip()), None)
            result.details["version"] = first_line
            if first_line:
                match = _VERSION_RE.search(first_line)
                result.versionShort = match.group(1) if match else first_line[:24]
            result.state = "工具可执行"
            result.level = "ok"
            result.advice = ""
        except (OSError, subprocess.SubprocessError):
            result.state = "执行失败"
            result.level = "error"
            result.advice = f"检查 {path} 执行权限与依赖库"
    result.latencyMs = int(round((time.perf_counter() - started) * 1000))
    return result
