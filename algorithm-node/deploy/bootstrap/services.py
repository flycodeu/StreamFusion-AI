"""Identify running services before installing binaries or registering supervisors."""

import errno
import http.client
import ipaddress
import json
import os
import re
import shutil
import socket
import ssl
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path
from xml.etree import ElementTree

import psutil


@dataclass(frozen=True)
class Endpoint:
    name: str
    host: str
    port: int
    tls: bool = False
    certificate: str | None = None

    @property
    def address(self) -> str:
        return f"[{self.host}]:{self.port}" if ":" in self.host else f"{self.host}:{self.port}"


def reuse_message(target: Endpoint) -> str:
    message = f"[已运行，复用] {target.name} {target.address}；跳过启动"
    if target.name not in {"zlm", "seaweedfs"}:
        return message
    try:
        addresses = socket.getaddrinfo(target.host, target.port, type=socket.SOCK_STREAM)
        hosts = {ipaddress.ip_address(str(addr[4][0])) for addr in addresses}
        if not hosts or not all(host.is_loopback for host in hosts):
            return message
        listeners = [
            c
            for c in psutil.net_connections(kind="tcp")
            if c.status == psutil.CONN_LISTEN and c.laddr.port == target.port
        ]
    except (OSError, psutil.Error):
        listeners = []
    if not listeners:
        return message + "；仅确认回环地址可达，请核对原服务的局域网监听"
    owners = {c.pid for c in listeners if ipaddress.ip_address(c.laddr.ip) in hosts}
    if owners and None not in owners:
        listeners = [c for c in listeners if c.pid in owners]
    if all(ipaddress.ip_address(c.laddr.ip).is_loopback for c in listeners):
        return message + "；该服务端口仅监听本机，局域网无法直连，请调整原服务的监听地址"
    return message


def identity(endpoint: Endpoint) -> bool:
    route = {"zlm": "/index/api/version", "seaweedfs": "/"}.get(endpoint.name, "/health")
    if endpoint.tls:
        context = ssl.create_default_context()
        if endpoint.certificate and endpoint.name == "node-agent":
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
            context.check_hostname = False
            context.verify_flags |= ssl.VERIFY_X509_PARTIAL_CHAIN
            context.load_verify_locations(cafile=endpoint.certificate)
        connection = http.client.HTTPSConnection(
            endpoint.host, endpoint.port, timeout=1.5, context=context
        )
    else:
        connection = http.client.HTTPConnection(endpoint.host, endpoint.port, timeout=1.5)
    try:
        connection.request("GET", route)
        response = connection.getresponse()
        server = (response.getheader("Server") or "").lower()
        body = response.read(16384)
        if endpoint.name == "seaweedfs":
            parser = ElementTree.XMLPullParser(["start"])
            parser.feed(body)
            tag = next((node.tag.rsplit("}", 1)[-1] for _, node in parser.read_events()), "")
            return (
                "seaweedfs" in server
                and tag in {"Error", "ListAllMyBucketsResult"}
                and response.status in {200, 403}
            )
        data = json.loads(body)
        if not isinstance(data, dict):
            return False
        if endpoint.name == "zlm":
            return (
                response.status == 200
                and "zlmediakit" in server
                and (
                    data.get("code") == -100
                    or (data.get("code") == 0 and isinstance(data.get("data"), dict))
                )
            )
        expected = "node-agent" if endpoint.name == "node-agent" else "algorithm-runtime"
        return (
            response.status == 200
            and data.get("status") == "UP"
            and data.get("service") == expected
        )
    except (OSError, http.client.HTTPException, ValueError, ElementTree.ParseError):
        return False
    finally:
        connection.close()


def check_free(host: str, port: int) -> None:
    with socket.socket(socket.AF_INET6 if ":" in host else socket.AF_INET) as sock:
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        else:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind((host, port))
            sock.listen(1)
        except OSError as exc:
            if exc.errno != errno.EADDRINUSE and getattr(exc, "winerror", None) != 10013:
                raise
            raise ValueError(f"端口冲突 {host}:{port}，保留原进程，未启动新实例") from exc


def container_endpoint(target: Endpoint, explicit: bool) -> Endpoint | None:
    docker = shutil.which("docker")
    if not docker or (os.name != "nt" and not Path("/var/run/docker.sock").exists()):
        return None
    daemon = "npipe:////./pipe/docker_engine" if os.name == "nt" else "unix:///var/run/docker.sock"
    result = subprocess.run(
        [docker, "--host", daemon, "ps", "--format", "{{json .}}"],
        capture_output=True,
        text=True,
        timeout=10,
    )
    if result.returncode:
        # Docker Desktop may be installed but stopped. A running inaccessible daemon
        # cannot be inspected safely when deciding whether to create a second service.
        if (
            "permission denied" in result.stderr.lower()
            or "access is denied" in result.stderr.lower()
        ):
            raise ValueError("无权读取本机容器列表，请配置已有服务地址或检查 Docker 权限")
        return None
    image_name = {"zlm": "zlmediakit", "seaweedfs": "seaweedfs"}[target.name]
    seen = []
    for line in result.stdout.splitlines():
        row = json.loads(line)
        if image_name not in row.get("Image", "").lower():
            continue
        seen.append(row.get("Names", image_name))
        for ip, port in re.findall(r"([\d.]+|\[::\]):(\d+)->\d+/tcp", row.get("Ports", "")):
            host = {"0.0.0.0": "127.0.0.1", "[::]": "::1"}.get(ip, ip)
            candidate = Endpoint(target.name, host, int(port), target.tls)
            if not explicit and identity(candidate):
                return candidate
    if seen:
        raise ValueError(f"已有 {target.name} 容器 {', '.join(seen)}，请配置已发布的服务地址")
    return None


def local_hosts() -> set[str]:
    local = {"localhost", "127.0.0.1", "::1"}
    local.update(
        addr.address
        for group in psutil.net_if_addrs().values()
        for addr in group
        if addr.family in {socket.AF_INET, socket.AF_INET6}
    )
    return local


def discover(
    target: Endpoint, explicit: bool, bind: str, *, containers: bool = True
) -> Endpoint | None:
    if identity(target):
        return target
    if target.name in {"zlm", "seaweedfs"} and target.host not in local_hosts():
        raise ValueError(f"{target.name} 已指定外部服务 {target.address}，无法确认服务类型或状态")
    if explicit:
        check_free(bind, target.port)
    program = {"zlm": "mediaserver", "seaweedfs": "weed"}.get(target.name)
    if program:
        seen: list[int] = []
        for process in psutil.process_iter(["name"]):
            if (process.info["name"] or "").lower().removesuffix(".exe") != program:
                continue
            try:
                listeners = process.net_connections(kind="tcp")
            except psutil.NoSuchProcess:
                continue
            except psutil.AccessDenied:
                raise ValueError(f"发现 {program} PID {process.pid}，请配置其服务地址") from None
            for conn in listeners:
                if conn.status != psutil.CONN_LISTEN:
                    continue
                seen.append(process.pid)
                ip, port = conn.laddr
                host = {"::": "::1", "0.0.0.0": "127.0.0.1"}.get(ip, ip)
                found = Endpoint(target.name, host, port, target.tls)
                if not explicit and identity(found):
                    return found
        if seen:
            raise ValueError(f"发现已有 {program} PID {min(seen)}，请核对配置端口；跳过新实例")
        if containers:
            found_container = container_endpoint(target, explicit)
            if found_container:
                return found_container
    if not explicit:
        check_free(bind, target.port)
    return None


def wait_ready(target: Endpoint) -> None:
    for _ in range(40):
        if identity(target):
            return
        time.sleep(1)
    raise ValueError(f"{target.name} {target.address} 未就绪，请检查服务日志")
