"""Prepare the node's media tools and private service binaries."""

import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import tarfile
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOFTWARE = ROOT / "software"
WINDOWS = os.name == "nt"
EXT = ".exe" if WINDOWS else ""


def install_offline(folder: str, name: str) -> None:
    """A site can supply a platform-specific ZIP with the complete runtime tree."""
    arch = {"amd64": "x64", "x86_64": "x64", "aarch64": "arm64"}.get(
        platform.machine().lower(), platform.machine().lower()
    )
    archive = SOFTWARE / "packages" / f"{folder}-{'windows' if WINDOWS else 'linux'}-{arch}.zip"
    if not archive.is_file():
        return
    dest = SOFTWARE / folder
    if dest.exists() and (not dest.is_dir() or any(dest.iterdir())):
        raise ValueError(f"{dest} 中没有可执行的 {name}，请修复当前安装后重试")
    checksums = Path(str(archive) + ".sha256").read_text(encoding="ascii").split()
    if not checksums or not re.fullmatch("[a-fA-F0-9]{64}", checksums[0]):
        raise ValueError(f"离线包缺少有效的 SHA256: {archive}")
    with archive.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != checksums[0].lower():
            raise ValueError(f"离线包 SHA256 不匹配: {archive}")
    with tempfile.TemporaryDirectory(dir=SOFTWARE) as tmp:
        staged = Path(tmp) / folder
        staged.mkdir()
        with zipfile.ZipFile(archive) as z:
            members = z.infolist()
            if len(members) > 40000 or sum(m.file_size for m in members) > 4 * 1024**3:
                raise ValueError(f"离线包超出安装上限: {archive}")
            for member in members:
                if not (staged / member.filename).resolve().is_relative_to(staged):
                    raise ValueError("离线包包含无效路径")
                out = Path(z.extract(member, staged))
                if not WINDOWS and out.is_file() and member.external_attr >> 16 & 0o111:
                    out.chmod(0o755)
        binary = next(
            (p for p in (staged / "bin" / (name + EXT), staged / (name + EXT)) if p.is_file()), None
        )
        if not binary:
            raise ValueError(f"离线包根目录或 bin/ 缺少 {name + EXT}")
        if not WINDOWS:
            binary.chmod(0o755)
        if dest.is_dir():
            dest.rmdir()  # allow an empty, pre-created installation directory
        staged.rename(dest)
    print(f"[离线安装] {archive.name} -> {dest}", flush=True)


def fetch(name: str) -> Path:
    entry = json.loads((SOFTWARE / "packages.json").read_text())[name]
    dest = SOFTWARE / "packages" / name
    dest.parent.mkdir(parents=True, exist_ok=True)

    def verify(path: Path) -> None:
        with path.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != entry["sha256"]:
                raise ValueError(f"SHA256 不匹配，请核对或替换安装包 {path}")

    if dest.is_file():
        verify(dest)
        return dest
    print(f"[下载] {name}", flush=True)
    staged = dest.with_name(dest.name + ".part")
    if staged.is_file():
        with staged.open("rb") as stream:
            complete = hashlib.file_digest(stream, "sha256").hexdigest() == entry["sha256"]
        if complete:
            staged.replace(dest)
            return dest
    curl = [
        "curl.exe" if WINDOWS else "curl",
        "--fail",
        "--location",
        "--proto",
        "=https",
        "--proto-redir",
        "=https",
        "--silent",
        "--show-error",
        "--connect-timeout",
        "20",
        "--max-time",
        "1800",
        "--retry",
        "2",
        "--retry-max-time",
        "1800",
        "-o",
        str(staged),
    ]
    args = [*curl, "--continue-at", "-", entry["url"]]
    result = subprocess.run(args, timeout=3700)
    if result.returncode == 33:  # server cannot resume a partial transfer
        subprocess.run([*curl, entry["url"]], timeout=3700, check=True)
    elif result.returncode:
        raise ValueError(f"下载失败({result.returncode}): {name}，再次初始化可续传")
    try:
        verify(staged)
    except ValueError:
        staged.unlink()
        raise
    staged.replace(dest)
    return dest


def executable(folder: str, name: str, override: Path | None = None) -> Path | None:
    if override:
        path = ROOT / override
        if not path.is_file():
            raise ValueError(f"指定的程序不存在: {path}")
        return path
    filename = name + EXT
    for path in (SOFTWARE / folder / "bin" / filename, SOFTWARE / folder / filename):
        if path.is_file():
            return path
    found = shutil.which(filename)
    return Path(found).resolve() if found else None


def apt(*packages: str) -> None:
    if not shutil.which("apt-get"):
        raise ValueError("请先用本机包管理器安装依赖或放入 software/: " + " ".join(packages))
    script = Path(__file__).with_name("apt-install.sh")
    subprocess.run(["sh", str(script), *packages], check=True, timeout=3600)


def media(ffmpeg: Path | None, gst: Path | None) -> tuple[Path, Path]:
    for folder, name, override in (
        ("ffmpeg", "ffmpeg", ffmpeg),
        ("gstreamer", "gst-launch-1.0", gst),
    ):
        if not override and not any(
            (base / (name + EXT)).is_file()
            for base in (SOFTWARE / folder, SOFTWARE / folder / "bin")
        ):
            install_offline(folder, name)
    ff = executable("ffmpeg", "ffmpeg", ffmpeg)
    gs = executable("gstreamer", "gst-launch-1.0", gst)
    if WINDOWS:
        if (not ff or not gs) and platform.machine().lower() not in {"amd64", "x86_64"}:
            raise ValueError("请提供与当前 Windows 架构匹配的 FFmpeg 和 GStreamer 便携包")
        if not ff:
            archive = fetch("ffmpeg-9.1-essentials_build.zip")
            with zipfile.ZipFile(archive) as z:
                # Discovery uses ffmpeg.exe; publish it only after its companion is ready.
                for name in ("ffprobe.exe", "ffmpeg.exe"):
                    member = next(n for n in z.namelist() if n.endswith("/bin/" + name))
                    target = SOFTWARE / "ffmpeg/bin" / name
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with z.open(member) as source, target.with_suffix(".part").open("wb") as out:
                        shutil.copyfileobj(source, out)
                    target.with_suffix(".part").replace(target)
        if not gs:
            setup = fetch("gstreamer-1.0-msvc-x86_64-1.28.9.exe")
            subprocess.run(
                [
                    str(setup),
                    "/CURRENTUSER",
                    "/VERYSILENT",
                    "/NORESTART",
                    "/TYPE=runtime",
                    f"/DIR={SOFTWARE / 'gstreamer'}",
                ],
                check=True,
                timeout=600,
            )
    else:
        needed = []
        if not ff:
            needed.append("ffmpeg")
        inspect = gs.with_name("gst-inspect-1.0") if gs else None
        if (
            not inspect
            or not inspect.is_file()
            or any(
                subprocess.run(
                    [str(inspect), plugin], stdout=subprocess.DEVNULL, timeout=15
                ).returncode
                for plugin in ("rtspsrc", "avdec_h264")
            )
        ):
            needed.extend(
                [
                    "gstreamer1.0-tools",
                    "gstreamer1.0-plugins-good",
                    "gstreamer1.0-libav",
                ]
            )
        if needed:
            apt(*needed)
    ff = executable("ffmpeg", "ffmpeg", ffmpeg)
    gs = executable("gstreamer", "gst-launch-1.0", gst)
    if not ff or not gs:
        raise ValueError("FFmpeg 或 GStreamer 安装不完整")
    for binary in (ff, ff.with_name("ffprobe" + EXT)):
        subprocess.run([binary, "-version"], check=True, timeout=25, stdout=subprocess.DEVNULL)
    # On a new Windows installation the first invocation scans the entire plugin tree.
    gst_env = dict(os.environ)
    if WINDOWS:
        gst_env["PATH"] = str(gs.parent) + os.pathsep + gst_env.get("PATH", "")
    for command in (
        [gs, "--version"],
        [gs.with_name("gst-inspect-1.0" + EXT), "rtspsrc"],
        [gs.with_name("gst-inspect-1.0" + EXT), "avdec_h264"],
    ):
        subprocess.run(command, check=True, timeout=180, env=gst_env, stdout=subprocess.DEVNULL)
    print(f"[工具] FFmpeg {ff}，GStreamer {gs}", flush=True)
    return ff, gs


def service_binary(service: str) -> Path:
    name = "MediaServer" if service == "zlm" else "weed"
    if not any(
        (base / (name + EXT)).is_file() for base in (SOFTWARE / service, SOFTWARE / service / "bin")
    ):
        install_offline(service, name)
    path = executable(service, name)
    if path:
        return path
    target = SOFTWARE / service
    binary = target / (name + EXT)
    with tempfile.TemporaryDirectory(dir=SOFTWARE) as tmp:
        work = Path(tmp)
        if service == "seaweedfs":
            machine = platform.machine().lower()
            arch = {"amd64": "x64", "x86_64": "x64", "aarch64": "arm64", "arm64": "arm64"}.get(
                machine
            )
            if arch is None or (WINDOWS and arch != "x64"):
                raise ValueError(f"请提供 {machine} 的 software/seaweedfs/{name}{EXT}")
            archive = fetch(
                f"weed-{'windows' if WINDOWS else 'linux'}-{arch}."
                + ("zip" if WINDOWS else "tar.gz")
            )
            if WINDOWS:
                with zipfile.ZipFile(archive) as z:
                    z.extract("weed.exe", work)
            else:
                with tarfile.open(archive) as t:
                    t.extractall(work, filter="data")
            target.mkdir(parents=True, exist_ok=True)
            next(work.rglob(name + EXT)).replace(binary)
        else:
            if not WINDOWS and not shutil.which("cmake"):
                apt("cmake", "build-essential", "libssl-dev")
            parts = {
                "zlm": "src",
                "toolkit": "src/3rdpart/ZLToolKit",
                "jsoncpp": "src/3rdpart/jsoncpp",
                "media-server": "src/3rdpart/media-server",
            }
            for part, dest in parts.items():
                unpack = work / part
                with tarfile.open(fetch(part + ".tar.gz")) as t:
                    t.extractall(unpack, filter="data")
                shutil.copytree(next(unpack.iterdir()), work / dest, dirs_exist_ok=True)
            src, build = work / "src", work / "build"
            subprocess.run(
                [
                    "cmake",
                    "-S",
                    str(src),
                    "-B",
                    str(build),
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DENABLE_TESTS=OFF",
                    "-DENABLE_PYTHON=OFF",
                    "-DENABLE_WEBRTC=OFF",
                    "-DENABLE_SRT=OFF",
                    "-DDISABLE_REPORT=ON",
                ],
                check=True,
                timeout=180,
            )
            subprocess.run(
                [
                    "cmake",
                    "--build",
                    str(build),
                    "--config",
                    "Release",
                    "--parallel",
                    str(min(4, os.cpu_count() or 1)),
                    "--target",
                    "MediaServer",
                ],
                check=True,
                timeout=1800,
            )
            built = next((src / "release").rglob(name + EXT))
            target.mkdir(parents=True, exist_ok=True)
            for dll in built.parent.glob("*.dll"):
                shutil.copyfile(dll, target / dll.name)
            built.replace(binary)
    return binary
