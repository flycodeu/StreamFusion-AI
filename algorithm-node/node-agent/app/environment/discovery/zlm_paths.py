import os
import shutil
from pathlib import Path

import psutil

from app.config.profile import PROJECT_DIR


def linux_instances() -> list[Path]:
    files: list[Path] = []
    for entry in Path("/proc").glob("[0-9]*/comm"):
        try:
            if entry.read_text().strip() != "MediaServer":
                continue
            cwd = (entry.parent / "cwd").resolve(strict=True)
            args = (entry.parent / "cmdline").read_bytes().decode(errors="replace").split("\0")
            overrides = [
                cwd / args[i + 1] for i, arg in enumerate(args[:-1]) if arg in {"-c", "--config"}
            ]
            files.extend(
                overrides or [(entry.parent / "exe").resolve(strict=True).parent / "config.ini"]
            )
        except OSError:
            continue
    return files


def _extract_config_arg(args: list[str] | None) -> Path | None:
    if not args:
        return None
    for idx, arg in enumerate(args[:-1]):
        if arg in {"-c", "--config"} and args[idx + 1]:
            return Path(args[idx + 1])
    return None


def windows_instances() -> list[Path]:
    files: list[Path] = []
    for proc in psutil.process_iter(["name"]):
        try:
            name = str(proc.info.get("name") or "")
            if name.lower().removesuffix(".exe") != "mediaserver":
                continue
            try:
                config_arg = _extract_config_arg(proc.cmdline())
            except psutil.AccessDenied:
                config_arg = None
            if config_arg is not None:
                files.append(
                    config_arg if config_arg.is_absolute() else Path(proc.cwd()) / config_arg
                )
                continue
            exe = proc.exe()
            if isinstance(exe, str) and exe:
                files.append(Path(exe).parent / "config.ini")
        except (psutil.NoSuchProcess, psutil.AccessDenied, OSError):
            continue
    return files


def candidates(root: Path | None) -> list[Path]:
    if root:
        paths = [root / "config.ini", root / "conf/config.ini", root / "runtime-local/config.ini"]
    else:
        paths = windows_instances() if os.name == "nt" else linux_instances()
        if not paths:
            paths = [
                PROJECT_DIR.parent / "software/zlm/config.ini",
                PROJECT_DIR.parent / "software/zlm/bin/config.ini",
                Path("/opt/zlmediakit/config.ini"),
                Path("/opt/media/config.ini"),
                Path("/etc/zlmediakit/config.ini"),
                Path("/config/config.ini"),
            ]
            binary = shutil.which("MediaServer")
            if binary:
                paths.append(Path(binary).parent / "config.ini")
    return list(dict.fromkeys(p.resolve() for p in paths if p.is_file()))
