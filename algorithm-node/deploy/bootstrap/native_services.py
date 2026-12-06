"""Persistent configuration and commands for node-owned ZLM and SeaweedFS instances."""

import json
import re
import secrets
import subprocess
from pathlib import Path

import psutil
from packages import WINDOWS, service_binary
from pydantic import SecretStr
from services import Endpoint, local_hosts
from supervision import prepare_state, service_file


def zlm_config(directory: Path, port: int) -> Path:
    ini = directory / "zlm.ini"
    if not ini.exists():
        web = directory / "www"
        prepare_state(web)
        config = {
            "general": {"listen_ip": "0.0.0.0"},
            "api": {"secret": secrets.token_hex(24), "apiDebug": 0},
            "http": {"port": port, "sslport": 0, "rootPath": web.as_posix()},
            "rtsp": {"port": 8554, "sslport": 0},
            "rtmp": {"port": 0, "sslport": 0},
            "rtp_proxy": {"port": 0},
            "rtc": {
                "port": 0,
                "tcpPort": 0,
                "icePort": 0,
                "iceTcpPort": 0,
                "signalingPort": 0,
                "signalingSslPort": 0,
            },
            "srt": {"port": 0},
            "shell": {"port": 0},
            "onvif": {"port": 0},
        }
        service_file(
            ini,
            "".join(
                f"[{section}]\n" + "".join(f"{k}={v}\n" for k, v in values.items())
                for section, values in config.items()
            ),
        )
    return ini


def validate_weed_config(path: Path) -> None:
    """Check the private node identity before starting a LAN-facing managed gateway."""
    try:
        config = json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError) as exc:
        raise ValueError(f"SeaweedFS 凭据文件无法读取或解析，请修复 {path}") from exc
    identities = config.get("identities") if isinstance(config, dict) else None
    if not isinstance(identities, list) or not all(isinstance(row, dict) for row in identities):
        raise ValueError(f"SeaweedFS 凭据文件缺少 identities 列表：{path}")
    for row in identities:
        if row.get("name") == "anonymous" and row.get("actions"):
            raise ValueError(f"节点私有图床的配置包含匿名授权，请检查 {path}")
    node = next((row for row in identities if row.get("name") == "node"), {})
    keys = node.get("credentials")
    error = f"SeaweedFS 配置缺少有效的 node 密钥对，请检查 {path}"
    if not isinstance(keys, list) or not keys:
        raise ValueError(error)
    for pair in keys:
        if not isinstance(pair, dict):
            raise ValueError(error)
        for field in ("accessKey", "secretKey"):
            value = pair.get(field)
            if not isinstance(value, str) or not value.strip():
                raise ValueError(error)


def weed_config(
    directory: Path, access_key: SecretStr | None, secret_key: SecretStr | None
) -> Path:
    path = directory / "s3.json"
    if path.exists():
        validate_weed_config(path)
        print(f"[凭据] 沿用 SeaweedFS 已保存的密钥：{path}", flush=True)
        return path
    if (directory / "seaweedfs.json").is_file() and not (access_key and secret_key):
        raise ValueError(f"此节点已安装过 SeaweedFS，请恢复 {path} 或在环境文件中填写原密钥对")
    if access_key and secret_key:
        credentials = {
            "accessKey": access_key.get_secret_value(),
            "secretKey": secret_key.get_secret_value(),
        }
        source = "已使用配置的密钥"
    else:
        credentials = {"accessKey": secrets.token_hex(12), "secretKey": secrets.token_urlsafe(32)}
        source = "已自动生成密钥"
    identity = {
        "name": "node",
        "credentials": [credentials],
        "actions": ["Admin", "Read", "Write", "List", "Tagging"],
    }
    service_file(path, json.dumps({"identities": [identity]}))
    print(f"[凭据] SeaweedFS {source}，保存位置：{path}", flush=True)
    return path


def extra_ports(target: Endpoint, bind: str) -> list[tuple[str, int]]:
    if target.name == "zlm":
        return [(bind, 8554)]
    if target.name == "seaweedfs":
        internal = [("127.0.0.1", p) for p in (9333, 19333, 9340, 19340, 8888, 18888)]
        return [*internal, (bind, target.port + 10000)]
    return []


def native_command(
    target: Endpoint,
    bind: str,
    root: Path,
    state: Path,
    explicit_zlm_config: bool,
    *,
    s3_access_key: SecretStr | None = None,
    s3_secret_key: SecretStr | None = None,
) -> tuple[list[str], Path]:
    name = target.name
    cwd = state
    if name == "zlm":
        if explicit_zlm_config:
            raise ValueError("指定的 ZLM 配置或 HTTPS 端点未运行，请启动既有服务")
        ini_path = zlm_config(state, target.port)
        command = [
            str(service_binary(name)),
            "-c",
            str(ini_path),
            "--log-dir",
            str(state / "zlm-logs"),
            "--log-size",
            "10",
            "--log-slice",
            "5",
        ]
    elif name == "seaweedfs":
        cwd = root / "seaweedfs"
        prepare_state(cwd)
        command = [
            str(service_binary(name)),
            "server",
            "-dir=" + str(cwd),
            "-ip=127.0.0.1",
            "-ip.bind=127.0.0.1",
            "-volume.port=9340",
            "-s3",
            f"-s3.ip.bind={bind}",
            f"-s3.port={target.port}",
            "-s3.port.iceberg=0",
            "-s3.port.lance=0",
            "-s3.config=" + str(weed_config(state, s3_access_key, s3_secret_key)),
            "-master.volumeSizeLimitMB=1024",
        ]
    else:
        raise ValueError(f"未知的基础服务: {name}")
    return command, cwd


def ensure_owned_bucket(target: Endpoint, state: Path, bucket: str) -> bool:
    """Only administer the local weed process using this installation's credential file."""
    config_arg = "-s3.config=" + str(state / "s3.json")
    if target.host not in local_hosts():
        return False
    for proc in psutil.process_iter(["name"]):
        if (proc.info["name"] or "").lower().removesuffix(".exe") != "weed":
            continue
        try:
            if config_arg not in proc.cmdline():
                continue
            ports = {
                c.laddr.port
                for c in proc.net_connections(kind="tcp")
                if c.status == psutil.CONN_LISTEN
            }
            if not {9333, target.port} <= ports:
                continue
            binary = proc.exe()
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            continue
        validate_weed_config(state / "s3.json")
        if not re.fullmatch("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]", bucket):
            raise ValueError("请配置有效的 SF_AGENT_S3_BUCKET")
        command = [binary, "shell", "-master=127.0.0.1:9333", "-filer=127.0.0.1:8888"]
        if not WINDOWS:
            command = ["runuser", "-u", "streamfusion", "--", *command]
        result = subprocess.run(
            command,
            input=f"s3.bucket.create -name {bucket} -owner node\n",
            capture_output=True,
            text=True,
            errors="replace",
            cwd=state,
            timeout=30,
        )
        output = result.stdout + result.stderr
        created = result.returncode == 0 and f"created bucket {bucket}" in output
        exists = f"error: bucket {bucket} already exists" in output.splitlines()
        if not (created or exists):
            raise ValueError(f"本机 SeaweedFS 已启动，未能确认桶 {bucket}，请检查 filer 日志")
        print(f"[存储] 本机桶 {bucket} 已就绪，凭据文件：{state / 's3.json'}", flush=True)
        return True
    return False
