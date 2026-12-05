import socket
import ssl
import time
from typing import BinaryIO

from app.config.settings import Settings
from app.environment.discovery.records import Observation


def command(sock: socket.socket, reader: BinaryIO, *args: str) -> bytes:
    parts = [s.encode() for s in args]
    data = b"*" + str(len(parts)).encode() + b"\r\n"
    for item in parts:
        data += b"$" + str(len(item)).encode() + b"\r\n" + item + b"\r\n"
    sock.sendall(data)
    return reader.readline(1024).rstrip(b"\r\n")


def probe(config: Settings) -> Observation:
    started = time.perf_counter()
    endpoint = f"{config.redis_host}:{config.redis_port}"
    row = Observation(
        "Redis",
        "不可达",
        "Agent 配置",
        dict(host=config.redis_host, port=config.redis_port, tls=config.redis_tls),
        key="redis",
        category="storage",
        level="warn",
        impact="",
        advice="可选组件，未启用不影响基础运行",
        endpoint=endpoint,
        envKeys=[
            "SF_AGENT_REDIS_HOST",
            "SF_AGENT_REDIS_PORT",
            "SF_AGENT_REDIS_PASSWORD",
            "SF_AGENT_REDIS_TLS",
        ],
        envTemplate=(
            f"SF_AGENT_REDIS_HOST={config.redis_host}\n"
            f"SF_AGENT_REDIS_PORT={config.redis_port}\n"
            f"SF_AGENT_REDIS_TLS={'true' if config.redis_tls else 'false'}\n"
            "SF_AGENT_REDIS_PASSWORD=<optional-password>"
        ),
    )
    try:
        with socket.create_connection((config.redis_host, config.redis_port), timeout=1.5) as raw:
            if (
                config.redis_password
                and not config.redis_tls
                and config.redis_host not in {"127.0.0.1", "::1", "localhost"}
            ):
                row.state = "远端认证需要 TLS"
                row.advice = "远端 Redis 启用密码认证需开启 SF_AGENT_REDIS_TLS=true"
                row.latencyMs = int(round((time.perf_counter() - started) * 1000))
                return row
            with (
                (
                    ssl.create_default_context().wrap_socket(raw, server_hostname=config.redis_host)
                    if config.redis_tls
                    else raw
                ) as conn,
                conn.makefile("rb") as reader,
            ):
                if config.redis_password:
                    args = [config.redis_user] if config.redis_user else []
                    if (
                        command(
                            conn, reader, "AUTH", *args, config.redis_password.get_secret_value()
                        )
                        != b"+OK"
                    ):
                        row.state = "认证失败"
                        row.level = "error"
                        row.advice = "核对 SF_AGENT_REDIS_USER / PASSWORD"
                        row.latencyMs = int(round((time.perf_counter() - started) * 1000))
                        return row
                if command(conn, reader, "PING") != b"+PONG":
                    row.state = "PING 被拒绝"
                    row.latencyMs = int(round((time.perf_counter() - started) * 1000))
                    return row
                row.state = "PING 成功"
                row.level = "ok"
                row.advice = ""
                head = command(conn, reader, "INFO", "server")
                if head.startswith(b"$") and 0 < int(head[1:]) <= 32768:
                    for line in reader.read(int(head[1:])).splitlines():
                        if line.startswith(b"redis_version:"):
                            ver = line.partition(b":")[2].decode("ascii", "replace")[:64]
                            row.details["version"] = ver
                            row.versionShort = ver
    except (OSError, ValueError):
        pass
    row.latencyMs = int(round((time.perf_counter() - started) * 1000))
    return row
