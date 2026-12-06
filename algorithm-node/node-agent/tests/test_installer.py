"""Exercise bootstrap discovery with live sockets and the same package reader as init."""

import hashlib
import threading
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace

import pytest


@pytest.fixture(autouse=True)
def bootstrap_path(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.syspath_prepend(str(Path(__file__).resolve().parents[2] / "deploy/bootstrap"))


@pytest.mark.parametrize(
    "name,code,body",
    [
        ("zlm", 200, b'{"code":-100}'),
        ("seaweedfs", 403, b"<Error><Code>AccessDenied</Code></Error>"),
        ("node-agent", 200, b'{"status":"UP","service":"node-agent"}'),
        ("runtime", 200, b'{"status":"UP","service":"algorithm-runtime"}'),
    ],
)
def test_reuse_requires_matching_protocol(name: str, code: int, body: bytes) -> None:
    from services import Endpoint, discover

    class Handler(BaseHTTPRequestHandler):
        server_version = {"zlm": "ZLMediaKit", "seaweedfs": "SeaweedFS"}.get(name, "uvicorn")

        def do_GET(self) -> None:
            self.send_response(code)
            self.end_headers()
            self.wfile.write(body)

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as http:
        thread = threading.Thread(target=http.serve_forever, daemon=True)
        thread.start()
        try:
            target = Endpoint(name, "127.0.0.1", http.server_port)
            assert discover(target, True, "0.0.0.0") == target
            wrong = Endpoint("zlm" if name != "zlm" else "seaweedfs", target.host, target.port)
            with pytest.raises(ValueError, match="端口冲突"):
                discover(wrong, True, "0.0.0.0")
        finally:
            http.shutdown()
            thread.join(2)


def test_other_process_port_is_discovered_without_starting(monkeypatch: pytest.MonkeyPatch) -> None:
    import services

    target = services.Endpoint("zlm", "127.0.0.1", 8088)
    live = services.Endpoint("zlm", "127.0.0.1", 18088)
    proc = SimpleNamespace(
        pid=33,
        info={"name": "MediaServer"},
        net_connections=lambda **_: [
            SimpleNamespace(status=services.psutil.CONN_LISTEN, laddr=("127.0.0.1", 18088))
        ],
    )
    monkeypatch.setattr(services.psutil, "process_iter", lambda _: [proc])
    monkeypatch.setattr(services, "identity", lambda e: e == live)
    monkeypatch.setattr(services, "check_free", lambda *_: None)
    assert services.discover(target, False, "0.0.0.0") == live
    with pytest.raises(ValueError, match="33"):
        services.discover(target, True, "0.0.0.0")


def test_offline_package_hash_and_relative_binary(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    import packages

    monkeypatch.setattr(packages, "SOFTWARE", tmp_path)
    monkeypatch.setattr(packages.platform, "machine", lambda: "AMD64")
    directory = tmp_path / "packages"
    directory.mkdir()
    package = directory / f"zlm-{'windows' if packages.WINDOWS else 'linux'}-x64.zip"
    name = "MediaServer" + packages.EXT
    with zipfile.ZipFile(package, "w") as archive:
        archive.writestr("bin/" + name, b"fixture")
    digest = Path(str(package) + ".sha256")
    digest.write_text("0" * 64)
    with pytest.raises(ValueError, match="SHA256"):
        packages.service_binary("zlm")
    assert not (tmp_path / "zlm").exists()
    digest.write_text(hashlib.sha256(package.read_bytes()).hexdigest())
    assert packages.service_binary("zlm") == tmp_path / "zlm/bin" / name
    assert packages.service_binary("zlm").read_bytes() == b"fixture"


def test_media_probe_prefers_node_software(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    from app.environment.discovery import media_tools

    monkeypatch.setattr(media_tools, "PROJECT_DIR", tmp_path / "node-agent")
    binary = "ffmpeg" + (".exe" if media_tools.os.name == "nt" else "")
    local = tmp_path / "software/ffmpeg/bin" / binary
    local.parent.mkdir(parents=True)
    local.touch()
    monkeypatch.setattr(
        media_tools.subprocess,
        "run",
        lambda *_a, **_kw: SimpleNamespace(stdout="ffmpeg version 9.1"),
    )
    result = media_tools.probe("FFmpeg", "ffmpeg", None, "-version")
    assert result.endpoint == str(local)
    assert result.source == "节点 software 目录"


def test_owned_existing_bucket_is_idempotent(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    import native_services

    config = tmp_path / "s3.json"
    config.touch()
    process = SimpleNamespace(
        info={"name": "weed"},
        cmdline=lambda: ["weed", "server", "-s3.config=" + str(config)],
        net_connections=lambda **_: [
            SimpleNamespace(status="LISTEN", laddr=SimpleNamespace(port=port))
            for port in (8333, 9333)
        ],
        exe=lambda: "weed",
    )
    monkeypatch.setattr(native_services.psutil, "process_iter", lambda _: [process])
    monkeypatch.setattr(native_services, "local_hosts", lambda: {"127.0.0.1"})
    monkeypatch.setattr(
        native_services.subprocess,
        "run",
        lambda *_a, **_kw: SimpleNamespace(
            returncode=1, stdout="", stderr="error: bucket node-evidence already exists\n"
        ),
    )
    for host, owned in [("127.0.0.1", True), ("192.0.2.1", False)]:
        endpoint = native_services.Endpoint("seaweedfs", host, 8333)
        assert native_services.ensure_owned_bucket(endpoint, tmp_path, "node-evidence") == owned
