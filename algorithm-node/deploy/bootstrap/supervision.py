import json
import os
import subprocess
import sys
import tempfile
from dataclasses import asdict
from pathlib import Path

from packages import ROOT, WINDOWS
from services import Endpoint

MARKER = f"StreamFusion node installer {ROOT}"


def atomic(path: Path, content: str) -> None:
    with tempfile.NamedTemporaryFile(
        dir=path.parent, delete=False, mode="w", encoding="utf-8", newline="\n"
    ) as tmp:
        tmp.write(content)
    Path(tmp.name).replace(path)


def unit_value(value: str) -> str:
    if any(ord(ch) < 32 for ch in value):
        raise ValueError("路径包含控制字符")
    return value.replace("%", "%%")


def prepare_state(path: Path) -> None:
    path.mkdir(parents=True, exist_ok=True)
    if not WINDOWS:
        import shutil

        shutil.chown(path, user="streamfusion", group="streamfusion")
        path.chmod(0o750)


def service_file(path: Path, content: str) -> None:
    atomic(path, content)
    if not WINDOWS:
        import shutil

        shutil.chown(path, user="streamfusion", group="streamfusion")


def supervise(
    target: Endpoint,
    bind: str,
    command: list[str],
    cwd: Path,
    env: dict[str, str],
    extra_ports: list[tuple[str, int]],
    directory: Path,
) -> None:
    runner = Path(__file__).with_name("runner.py")
    spec = directory / (target.name + ".json")
    name = "streamfusion-node@" + target.name
    content = json.dumps(
        dict(
            endpoint=asdict(target),
            bind=bind,
            command=command,
            cwd=str(cwd),
            env=env,
            extra_ports=extra_ports,
        ),
        indent=2,
    )
    if WINDOWS:
        env_args = dict(
            os.environ,
            SF_TASK_NAME=name,
            SF_TASK_OWNER=MARKER,
            SF_TASK_EXE=sys.executable,
            SF_TASK_ARGS=subprocess.list2cmdline([str(runner), str(spec)]),
        )
        script = Path(__file__).with_name("scheduled-task.ps1")
        service_file(spec, content)
        subprocess.run(
            [
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
                str(script),
            ],
            env=env_args,
            check=True,
            timeout=45,
            creationflags=subprocess.CREATE_NO_WINDOW,
        )
        return
    unit = Path("/etc/systemd/system") / (name + ".service")
    if unit.is_symlink() or (
        unit.exists() and not unit.read_text().startswith("# " + MARKER + "\n")
    ):
        raise ValueError(f"{unit} 已由其他安装管理，保留原服务")
    args = " ".join(
        '"' + unit_value(p).replace("\\", "\\\\").replace('"', '\\"') + '"'
        for p in (sys.executable, str(runner), str(spec))
    )
    body = f"""# {MARKER}
[Unit]
Description=StreamFusion {target.name}
Wants=network-online.target
After=network-online.target
StartLimitIntervalSec=90
StartLimitBurst=4
[Service]
User=streamfusion
Group=streamfusion
ExecStart=:{args}
Restart=on-failure
RestartSec=5
TimeoutStopSec=60
UMask=0077
[Install]
WantedBy=multi-user.target
"""
    service_file(spec, content)
    atomic(unit, body)
    unit.chmod(0o644)
    for args_list in (["daemon-reload"], ["enable", "--now", unit.name]):
        subprocess.run(["systemctl", *args_list], check=True, timeout=90)
