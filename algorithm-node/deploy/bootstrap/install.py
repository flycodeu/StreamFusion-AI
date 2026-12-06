"""Node installation entry point, run with the Agent's locked interpreter."""

import argparse
import configparser
import getpass
import json
import os
import socket
import subprocess
import sys
from pathlib import Path

import psutil
from native_services import ensure_owned_bucket, extra_ports, native_command
from packages import ROOT, WINDOWS, media
from services import Endpoint, check_free, discover, identity, reuse_message, wait_ready
from supervision import prepare_state, service_file, supervise

AGENT = ROOT / "node-agent"
RUNTIME = ROOT / "runtime"
sys.path.insert(0, str(AGENT))
from app.config.profile import ENVIRONMENTS  # noqa: E402
from app.config.settings import Settings  # noqa: E402


def python(project: Path) -> Path:
    return project / (".venv/Scripts/python.exe" if WINDOWS else ".venv/bin/python")


def local_host(host: str) -> str:
    return {"0.0.0.0": "127.0.0.1", "::": "::1"}.get(host, host)


def ensure_profile(project: Path, environment: str) -> None:
    path = project / (".env" if environment == "local" else ".env." + environment)
    if path.exists():
        return
    text = (project / ".env.example").read_text(encoding="utf-8")
    if project == AGENT:
        text = text.replace("SF_AGENT_HOST=127.0.0.1", "SF_AGENT_HOST=0.0.0.0")
        if environment != "local" or not (project / ".env.local").is_file():
            lines = text.splitlines()
            for index, line in enumerate(lines):
                key, _, default = line.removeprefix("# ").partition("=")
                if key not in {
                    "SF_AGENT_MYSQL_HOST",
                    "SF_AGENT_MYSQL_PORT",
                    "SF_AGENT_MYSQL_DATABASE",
                    "SF_AGENT_MYSQL_USER",
                    "SF_AGENT_MYSQL_PASSWORD",
                }:
                    continue
                value = os.environ.get(key)
                if value is None and sys.stdin.isatty():
                    value = (
                        getpass.getpass("MySQL 密码: ")
                        if key.endswith("PASSWORD")
                        else input(f"{key} [{default}]: ") or default
                    )
                if value is not None:
                    if any(c in value for c in "\r\n\0"):
                        raise ValueError(f"{key} 必须为单行")
                    quoted = value.replace("\\", "\\\\").replace("'", "\\'")
                    lines[index] = f"{key}='{quoted}'"
            text = "\n".join(lines) + "\n"
    service_file(path, text)
    print(f"[配置] 已创建 {path}", flush=True)


def database(environment: dict[str, str]) -> None:
    cmd = [str(python(AGENT)), "manage.py"]
    if not WINDOWS:
        cmd = ["runuser", "-u", "streamfusion", "--", *cmd]
    env = dict(os.environ, **environment)
    subprocess.run([*cmd, "migrate", "--noinput"], cwd=AGENT, env=env, check=True, timeout=180)

    def has_admin() -> bool:
        result = subprocess.check_output(
            [
                *cmd,
                "shell",
                "--verbosity",
                "0",
                "-c",
                "from django.contrib.auth import get_user_model; "
                "print(get_user_model().objects.filter(is_superuser=True).exists())",
            ],
            cwd=AGENT,
            env=env,
            text=True,
            timeout=30,
        ).strip()
        if result not in {"True", "False"}:
            raise ValueError("未能确认节点管理员状态")
        return result == "True"

    if not has_admin():
        args = ["createsuperuser", "--username", env.get("DJANGO_SUPERUSER_USERNAME", "admin")]
        if env.get("DJANGO_SUPERUSER_PASSWORD"):
            args.append("--noinput")
        elif not sys.stdin.isatty():
            raise ValueError(
                "首次创建管理员请使用交互终端，或设置 DJANGO_SUPERUSER_PASSWORD 后重试"
            )
        subprocess.run([*cmd, *args], cwd=AGENT, env=env, check=True, timeout=300)
        if not has_admin():
            raise ValueError("管理员尚未创建，请重新初始化")


def run(environment: str, check: bool) -> None:
    common = {"SF_NODE_ENV": environment}
    if not check:
        ensure_profile(AGENT, environment)
        ensure_profile(RUNTIME, environment)
    cfg = Settings(_environment=environment)
    rt = json.loads(
        subprocess.check_output(
            [
                str(python(RUNTIME)),
                "-c",
                "import json; from app.config.settings import Settings; "
                "s=Settings(); print(json.dumps([s.host,s.port,str(s.work_dir)]))",
            ],
            cwd=RUNTIME,
            env=dict(os.environ, **common),
            text=True,
            timeout=20,
        )
    )
    zport = cfg.zlm_http_port
    if cfg.zlm_ini and not zport:
        ini = configparser.ConfigParser(interpolation=None, strict=False)
        with (ROOT / cfg.zlm_ini).open(encoding="utf-8-sig") as stream:
            ini.read_file(stream)
        zport = ini.getint("http", "sslport" if cfg.zlm_https else "port")
    targets = [
        (Endpoint("zlm", cfg.zlm_host, zport or 8088, cfg.zlm_https), bool(zport), "0.0.0.0"),
        (
            Endpoint("seaweedfs", local_host(cfg.s3_host or "0.0.0.0"), cfg.s3_port),
            bool(cfg.s3_host) or "s3_port" in cfg.model_fields_set,
            cfg.s3_host or "0.0.0.0",
        ),
        (Endpoint("runtime", local_host(rt[0]), rt[1]), True, rt[0]),
        (
            Endpoint(
                "node-agent",
                local_host(cfg.host),
                cfg.port,
                bool(cfg.tls_cert),
                str(cfg.tls_cert) if cfg.tls_cert else None,
            ),
            True,
            cfg.host,
        ),
    ]
    pending = []
    endpoints = {}
    conflicts = []
    for target, explicit, bind in targets:
        try:
            found = discover(target, explicit, bind)
        except ValueError as exc:
            conflicts.append(f"{target.name}: {exc}")
            print(f"[冲突，跳过] {conflicts[-1]}", flush=True)
            continue
        endpoints[target.name] = found or target
        if found:
            print(reuse_message(found), flush=True)
        else:
            print(f"[待启动] {target.name} {target.address}", flush=True)
            pending.append(target.name)
    if conflicts:
        raise ValueError("请处理上述冲突后重新初始化")
    reserved: set[int] = set()
    for target, _, bind in targets:
        if target.name not in pending:
            continue
        for host, port in [(bind, target.port), *extra_ports(target, bind)]:
            if not 0 < port <= 65535 or port in reserved:
                raise ValueError(f"节点配置重复或无效的端口 {port}")
            reserved.add(port)
            check_free(host, port)
    if check:
        return
    root = ROOT / ".run" / "services" if WINDOWS else Path("/var/lib/streamfusion")
    state = root / "bootstrap"
    prepare_state(state)
    ff, gst = media(cfg.ffmpeg_bin, cfg.gstreamer_bin)
    runtime_work = Path(rt[2])
    if not WINDOWS and runtime_work == RUNTIME / ".run":
        if "runtime" in pending or (root / "runtime" / "logs").is_dir():
            runtime_work = root / "runtime"
    agent_env = dict(
        common,
        SF_AGENT_HOST=cfg.host,
        SF_AGENT_PORT=str(cfg.port),
        SF_AGENT_FFMPEG_BIN=str(ff),
        SF_AGENT_GSTREAMER_BIN=str(gst),
        SF_AGENT_ZLM_HOST=endpoints["zlm"].host,
        SF_AGENT_ZLM_HTTP_PORT=str(endpoints["zlm"].port),
        SF_AGENT_S3_HOST=endpoints["seaweedfs"].host,
        SF_AGENT_S3_PORT=str(endpoints["seaweedfs"].port),
        SF_AGENT_RUNTIME_PORT=str(rt[1]),
        SF_AGENT_RUNTIME_LOG_DIR=str(cfg.runtime_log_dir or runtime_work / "logs"),
    )
    if not WINDOWS:
        for name in ("node-agent", "runtime"):
            prepare_state(root / name)
        agent_env["SF_AGENT_WORK_DIR"] = str(
            root / "node-agent" if cfg.work_dir == AGENT / ".run" else cfg.work_dir
        )
    bucket = cfg.s3_bucket or "node-evidence"
    if "seaweedfs" in pending or ensure_owned_bucket(endpoints["seaweedfs"], state, bucket):
        agent_env["SF_AGENT_S3_BUCKET"] = bucket
    if "node-agent" in pending:
        database(agent_env)
    plans = []
    for target, _, bind in targets:
        name = target.name
        if name not in pending:
            continue
        env = dict(common)
        extra = extra_ports(target, bind)
        cwd = state
        if name in {"zlm", "seaweedfs"}:
            command, cwd = native_command(
                target,
                bind,
                root,
                state,
                bool(cfg.zlm_ini or cfg.zlm_https),
                s3_access_key=cfg.s3_access_key,
                s3_secret_key=cfg.s3_secret_key,
            )
            if name == "zlm":
                agent_env["SF_AGENT_ZLM_INI"] = str(state / "zlm.ini")
        else:
            cwd = AGENT if name == "node-agent" else RUNTIME
            if name == "node-agent":
                env = agent_env
            else:
                env.update(SF_RUNTIME_HOST=rt[0], SF_RUNTIME_PORT=str(rt[1]))
                if not WINDOWS:
                    env["SF_RUNTIME_WORK_DIR"] = str(runtime_work)
            command = [str(python(cwd)), "-m", "app"]
        plans.append((target, bind, command, cwd, env, extra, state))
    for target, bind, command, cwd, env, extra, directory in plans:
        supervise(target, bind, command, cwd, env, extra, directory)
        wait_ready(target)
        if target.name == "seaweedfs" and not ensure_owned_bucket(target, state, bucket):
            raise ValueError("S3 已监听，但不能确认属于本节点；保留已有服务及其存储桶")
        print(f"[就绪] {target.name} {target.address}（监听 {bind}）", flush=True)
    host = local_host(cfg.host)
    if cfg.host in {"0.0.0.0", "::"}:
        for group in psutil.net_if_addrs().values():
            for addr in group:
                if addr.family == socket.AF_INET and not addr.address.startswith("127."):
                    public = Endpoint(
                        "node-agent",
                        addr.address,
                        cfg.port,
                        bool(cfg.tls_cert),
                        str(cfg.tls_cert) if cfg.tls_cert else None,
                    )
                    if identity(public):
                        host = addr.address
                        break
            if host != local_host(cfg.host):
                break
    if host in {"127.0.0.1", "::1"}:
        print("[监听] 当前管理服务仅确认回环可用，局域网访问请核对 SF_AGENT_HOST 和实际监听地址")
    address = Endpoint("node-agent", host, cfg.port).address
    scheme = "https" if cfg.tls_cert else "http"
    print(f"[管理入口] {scheme}://{address}/node/")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--env", choices=ENVIRONMENTS, required=True)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    try:
        run(args.env, args.check)
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        print(f"[初始化失败] {exc}", file=sys.stderr)
        sys.exit(1)
