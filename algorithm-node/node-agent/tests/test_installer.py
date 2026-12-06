"""Exercise bootstrap discovery with live sockets and the same package reader as init."""

import hashlib
import json
import threading
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace

import pytest
from pydantic import ValidationError

from app.config.settings import Settings


@pytest.fixture(autouse=True)
def bootstrap_path(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.syspath_prepend(str(Path(__file__).resolve().parents[2] / "deploy/bootstrap"))


@pytest.mark.parametrize("configured", [True, False])
def test_new_s3_credentials_from_profile_or_generated(
    configured: bool,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    import native_services
    from supervision import atomic

    monkeypatch.setattr(native_services, "service_file", atomic)
    profile = tmp_path / ".env.prod"
    profile.write_text(
        "SF_AGENT_S3_ACCESS_KEY=example-access\nSF_AGENT_S3_SECRET_KEY=example-secret\n"
        if configured
        else "SF_AGENT_S3_ACCESS_KEY=\nSF_AGENT_S3_SECRET_KEY=\n"
    )
    settings = Settings(_env_file=profile)
    path = native_services.weed_config(tmp_path, settings.s3_access_key, settings.s3_secret_key)
    before = path.read_bytes()
    keys = json.loads(before)["identities"][0]["credentials"][0]
    assert all(keys.values())
    if configured:
        assert keys == {"accessKey": "example-access", "secretKey": "example-secret"}
    native_services.weed_config(tmp_path, None, None)
    assert path.read_bytes() == before
    log = capsys.readouterr().out
    assert ("已使用配置的密钥" if configured else "已自动生成密钥") in log
    assert str(path) in log and all(key not in log for key in keys.values())


@pytest.mark.parametrize("field", ["s3_access_key", "s3_secret_key"])
def test_reject_incomplete_s3_key_pair(field: str) -> None:
    with pytest.raises(ValidationError, match="必须同时填写") as error:
        Settings(_env_file=None, **{field: "only-one-private-value"})
    assert "only-one-private-value" not in str(error.value)


@pytest.mark.parametrize(
    "content",
    [
        "{",
        "{}",
        '{"identities":[{"name":"node","credentials":'
        '[{"accessKey":"secret-test-value","secretKey":" "}]}]}',
        '{"identities":[{"name":"anonymous","actions":["Read"]}]}',
    ],
)
def test_invalid_persisted_credentials_are_preserved_and_block_start(
    tmp_path: Path, content: str
) -> None:
    import native_services

    path = tmp_path / "s3.json"
    path.write_text(content, encoding="utf-8")
    with pytest.raises(ValueError) as exc:
        native_services.weed_config(tmp_path, None, None)
    assert str(path) in str(exc.value) and "secret-test-value" not in str(exc.value)
    assert path.read_text(encoding="utf-8") == content


def test_missing_installed_s3_keys_are_not_replaced(tmp_path: Path) -> None:
    from native_services import weed_config

    (tmp_path / "seaweedfs.json").write_text("{}")
    with pytest.raises(ValueError, match="请恢复"):
        weed_config(tmp_path, None, None)
    assert not (tmp_path / "s3.json").exists()


def test_unattended_setup_requires_a_first_admin(monkeypatch: pytest.MonkeyPatch) -> None:
    import install

    monkeypatch.delenv("DJANGO_SUPERUSER_PASSWORD", raising=False)
    monkeypatch.setattr(install.sys.stdin, "isatty", lambda: False)
    commands = []
    monkeypatch.setattr(install.subprocess, "run", lambda cmd, **_: commands.append(cmd))
    monkeypatch.setattr(install.subprocess, "check_output", lambda *a, **kw: "False\n")
    with pytest.raises(ValueError, match="DJANGO_SUPERUSER_PASSWORD"):
        install.database({})
    assert len(commands) == 1 and "migrate" in commands[0]
    with pytest.raises(ValueError, match="管理员尚未创建"):
        install.database({"DJANGO_SUPERUSER_PASSWORD": "fixture-only"})
    assert "--noinput" in commands[-1] and "createsuperuser" in commands[-1]


@pytest.mark.parametrize(
    "s3_host,port_override", [("", {}), ("127.0.0.1", {}), ("", {"s3_port": 18335})]
)
def test_fresh_install_bind_addresses(
    s3_host: str, port_override: dict[str, int], tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    import configparser

    import install
    import native_services
    from services import Endpoint
    from supervision import atomic

    settings = Settings(_env_file=None, s3_host=s3_host, **port_override)
    monkeypatch.setattr(install, "Settings", lambda **_: settings)
    monkeypatch.setattr(
        install.subprocess, "check_output", lambda *a, **kw: '["127.0.0.1",8101,".run"]'
    )
    bindings = {}

    def discover(target: Endpoint, explicit: bool, bind: str) -> None:
        bindings[target.name] = bind
        if target.name == "seaweedfs":
            assert explicit == bool(s3_host or port_override)
            assert target.port == settings.s3_port

    monkeypatch.setattr(install, "discover", discover)
    monkeypatch.setattr(install, "check_free", lambda *_: None)
    install.run("local", check=True)
    assert bindings["zlm"] == "0.0.0.0"
    assert bindings["seaweedfs"] == (s3_host or "0.0.0.0")

    monkeypatch.setattr(native_services, "prepare_state", lambda p: p.mkdir(exist_ok=True))
    monkeypatch.setattr(native_services, "service_file", atomic)
    monkeypatch.setattr(native_services, "service_binary", lambda name: tmp_path / name)
    ini = configparser.ConfigParser()
    ini.read(native_services.zlm_config(tmp_path, 8088), encoding="utf-8")
    assert ini["general"]["listen_ip"] == bindings["zlm"]
    command, _ = native_services.native_command(
        Endpoint("seaweedfs", "127.0.0.1", 8333), bindings["seaweedfs"], tmp_path, tmp_path, False
    )
    assert f"-s3.ip.bind={bindings['seaweedfs']}" in command
    assert "-ip.bind=127.0.0.1" in command


@pytest.mark.parametrize("name", ["zlm", "seaweedfs"])
def test_reuse_reports_listener_scope(name: str, monkeypatch: pytest.MonkeyPatch) -> None:
    from services import Endpoint, psutil, reuse_message

    def listener(ip: str, pid: int) -> SimpleNamespace:
        return SimpleNamespace(
            status=psutil.CONN_LISTEN, laddr=SimpleNamespace(ip=ip, port=8088), pid=pid
        )

    target = Endpoint(name, "127.0.0.1", 8088)
    sockets = [listener("127.0.0.1", 10), listener("192.0.2.5", 20)]
    monkeypatch.setattr(psutil, "net_connections", lambda **_: sockets)
    assert "仅监听本机" in reuse_message(target)
    sockets[:] = [listener("0.0.0.0", 10)]
    assert "仅监听本机" not in reuse_message(target)
    sockets.clear()
    assert "请核对" in reuse_message(target)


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
    digest.write_text("")
    with pytest.raises(ValueError, match="SHA256"):
        packages.service_binary("zlm")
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
    from supervision import atomic

    monkeypatch.setattr(native_services, "service_file", atomic)
    native_services.weed_config(tmp_path, None, None)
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
