import json
import socket
from pathlib import Path

import pytest
from pydantic import SecretStr

from app.config.settings import Settings
from app.environment.service import Environment


def test_discovery_snapshot(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    from unittest.mock import Mock

    from django.db import OperationalError

    from app.environment.discovery import mysql

    offline = Mock()
    offline.cursor.side_effect = OperationalError(2003, "test database offline")
    monkeypatch.setattr(mysql, "connection", offline)
    # Reserve a closed TCP endpoint for this isolated configuration.
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        ini = tmp_path / "config.ini"
        ini.write_text(f"[api]\nsecret=hidden-zlm-value\n[http]\nport={port}\n[rtsp]\nport=9554\n")
        config = Settings(
            _env_file=None,
            work_dir=tmp_path,
            mysql_port=port,
            redis_port=port,
            redis_password=SecretStr("hidden-redis-value"),
            zlm_ini=ini,
            s3_host="127.0.0.1",
            s3_port=port,
        )
        report = Environment(config).sample()
    snapshot = (tmp_path / "environment.json").read_text(encoding="utf-8")
    assert json.loads(snapshot) == report
    assert "hidden-" not in snapshot
    rows = {row["name"]: row for row in report["services"]}
    assert rows["ZLMediaKit"]["details"]["configuredPorts"] == {"http": port, "rtsp": 9554}
    assert rows["ZLMediaKit"]["details"]["tcpReachable"] is False
    assert rows["SeaweedFS S3"]["state"] == "TCP 不可达"
    assert rows["Redis"]["state"] == "不可达"
    assert rows["MySQL"]["state"] == "不可用"
    assert rows["MySQL"]["category"] == "storage"
    assert rows["MySQL"]["level"] == "error"
    assert rows["ZLMediaKit"]["category"] == "media"
    assert rows["Node Agent 本地环境"]["category"] == "runtime"
    assert report["summary"]["total"] == len(report["services"])
    assert any(item["key"] == "SF_AGENT_REDIS_PASSWORD" for item in report["effectiveConfig"])
    assert "hidden-" not in json.dumps(report, ensure_ascii=False)
    assert "SF_AGENT_MYSQL_HOST" in rows["MySQL"]["envKeys"]
    assert "SF_AGENT_FFMPEG_BIN" in rows["FFmpeg"]["envKeys"]


@pytest.mark.django_db
def test_environment_probe_api_and_single_service(client, tmp_path: Path, monkeypatch) -> None:
    from django.db import OperationalError
    from django.urls import reverse

    from app.accounts.models import NodeUser
    from app.environment import views as env_views
    from app.environment.discovery import mysql

    offline = pytest.importorskip("unittest.mock").Mock()
    offline.cursor.side_effect = OperationalError(2003, "db offline")
    monkeypatch.setattr(mysql, "connection", offline)

    isolated = Environment(Settings(_env_file=None, work_dir=tmp_path, s3_host=""))
    monkeypatch.setattr(env_views, "discovery", isolated)

    probe_url = reverse("api_environment_probe")
    assert client.get(probe_url).status_code == 401

    NodeUser.objects.create_superuser("admin", password="nodePass123")
    assert client.login(username="admin", password="nodePass123")

    first = client.get(f"{probe_url}?force=1")
    assert first.status_code == 200
    assert "no-store" in first["Cache-Control"]
    payload = first.json()
    assert payload["summary"]["total"] >= 8
    assert any(s["key"] == "redis" for s in payload["services"])

    assert client.get(f"{probe_url}?service=unknown").status_code == 400
    single = client.get(f"{probe_url}?service=redis")
    assert single.status_code == 200
    assert single.json()["summary"]["total"] == payload["summary"]["total"]

    page = client.get("/node/environment")
    assert page.status_code == 200
    body = page.content.decode("utf-8")
    assert '<div id="app">' in body
    assert "/node/static/webui/assets/" in body


def test_resources_sampler_fast_cache_and_throughput(tmp_path: Path, monkeypatch) -> None:
    from app.resources import gpu, snapshot
    from app.resources.service import Resources
    from app.supervision.health import RuntimeHealth

    monkeypatch.setattr(gpu, "nvidia", lambda: [])
    monkeypatch.setattr(snapshot, "read_runtime_health", lambda port: RuntimeHealth(None, None))
    config = Settings(_env_file=None, work_dir=tmp_path)
    res_sampler = Resources(config, interval_seconds=0.5)
    assert res_sampler.latest_runtime_healthy() is None

    first = res_sampler.sample()
    assert first["host"]
    assert isinstance(first["history"], list) and len(first["history"]) == 1
    assert "gpuSummary" in first
    assert res_sampler.latest_runtime_healthy() is False

    second = res_sampler.sample(force=True)
    assert len(second["history"]) == 2
    assert {"rxMbps", "txMbps"} <= second["history"][1].keys()
    assert isinstance(second["cpuPerCore"], list)
    assert "cpuActiveCores" in second
    assert "diskReadKbps" in second
    assert "diskWriteKbps" in second
    assert {
        "rxMbps",
        "txMbps",
        "dropDelta",
        "errDelta",
        "dropTotal",
        "errTotal",
        "sockets",
        "linuxSnmp",
    } <= second["networkSummary"].keys()
    assert isinstance(second["network"], list)
    if second["network"]:
        assert {
            "name",
            "isUp",
            "isVirtual",
            "rxKbps",
            "txKbps",
            "rxMbps",
            "txMbps",
            "mtu",
            "duplex",
            "dropTotal",
            "errTotal",
        } <= second["network"][0].keys()

    from app.resources import network

    assert network._is_virtual_nic("Meta", ["198.18.0.1"], []) is True
    assert network._is_virtual_nic("VMware Network Adapter VMnet1", ["192.168.1.1"], []) is True


def test_parse_linux_snmp_counters() -> None:
    from app.resources import network

    sample_proc = (
        "Tcp: RtoAlgorithm RtoMin RtoMax MaxConn ActiveOpens PassiveOpens AttemptFails "
        "EstabResets CurrEstab InSegs OutSegs RetransSegs InErrs OutRsts InCsumErrors\n"
        "Tcp: 1 200 120000 -1 4021 153 19 88 24 912345 845123 47 0 112 0\n"
        "Udp: InDatagrams NoPorts InErrors OutDatagrams RcvbufErrors SndbufErrors InCsumErrors\n"
        "Udp: 50000 12 3 48000 15 0 0\n"
    )
    parsed = network._parse_linux_snmp(sample_proc)
    assert parsed == {
        "Tcp.RetransSegs": 47,
        "Udp.RcvbufErrors": 15,
        "Udp.InErrors": 3,
    }


def test_seaweedfs_local_auto_discovery(monkeypatch: pytest.MonkeyPatch) -> None:
    from app.environment.discovery import seaweedfs

    config = Settings(_env_file=None, s3_host="")
    monkeypatch.setattr(
        seaweedfs, "reachable", lambda host, port: (host, port) == ("127.0.0.1", 8333)
    )
    detected = seaweedfs.probe(config)
    assert detected.state == "本机端口已监听（待确认服务）"
    assert detected.level == "warn"
    assert detected.endpoint == "127.0.0.1:8333"

    monkeypatch.setattr(seaweedfs, "reachable", lambda host, port: False)
    unconfigured = seaweedfs.probe(config)
    assert unconfigured.state == "未配置"
    assert unconfigured.level == "muted"


def test_seaweedfs_probe_detects_403_and_200_auth(monkeypatch: pytest.MonkeyPatch) -> None:
    from app.environment.discovery import seaweedfs

    config = Settings(_env_file=None, s3_host="127.0.0.1", s3_port=8333, s3_bucket="node-evidence")
    monkeypatch.setattr(seaweedfs, "reachable", lambda _h, _p: True)

    class _FakeClient:
        def __init__(self, *_args: object, **_kwargs: object) -> None:
            self.status = status_box["code"]

        def check_bucket_access(self) -> int:
            return self.status

    status_box = {"code": 403}
    monkeypatch.setattr(seaweedfs, "SeaweedFsClient", _FakeClient)
    denied = seaweedfs.probe(config)
    assert denied.level == "error"
    assert "403" in denied.state
    assert "SF_AGENT_S3_SECRET_KEY" in denied.advice

    status_box["code"] = 200
    ok = seaweedfs.probe(config)
    assert ok.level == "ok"
    assert ok.state == "服务正常"


def test_tls_pair_validation(tmp_path: Path) -> None:
    from pydantic import ValidationError

    with pytest.raises(ValidationError):
        Settings(_env_file=None, tls_cert=tmp_path / "only-cert.pem")
    env_file = tmp_path / ".env"
    env_file.write_text("SF_AGENT_TLS_CERT=\nSF_AGENT_TLS_KEY=\n")
    config = Settings(_env_file=env_file)
    assert config.tls_cert is None and config.tls_key is None
