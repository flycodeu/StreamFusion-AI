import json
from pathlib import Path

import pytest
from asgiref.sync import async_to_sync, sync_to_async
from django.test import AsyncClient
from django.urls import reverse

from app.accounts.models import NodeUser
from app.logs.reader import LogFile, list_files, read_page


@pytest.fixture
def archive(settings, tmp_path):
    settings.NODE = settings.NODE.model_copy(
        update={"work_dir": tmp_path / "agent", "runtime_log_dir": tmp_path / "runtime/logs"}
    )
    agent = tmp_path / "agent/logs/2026/12/06/node-agent.log"
    runtime = tmp_path / "runtime/logs/2026/12/06/algorithm-runtime.log"
    for path in (agent, runtime):
        path.parent.mkdir(parents=True)
        with path.open("w", encoding="utf-8") as stream:
            for i in range(70):
                row = {
                    "level": "ERROR" if i == 1 else "INFO",
                    "message": f"{path.stem} 消息{i:03}",
                    "traceId": "trace01" if i == 1 else "-",
                    "exception": "<private>" if i == 1 else "",
                }
                stream.write(json.dumps(row, ensure_ascii=False) + "\n")
    return agent, runtime


@pytest.mark.django_db
def test_console_read_filter_download_and_legacy(client, archive):
    agent, runtime = archive
    reader = reverse("api_logs")
    download = reverse("api_log_download")
    params = {"service": "algorithm-runtime", "day": "2026-12-06", "file": runtime.name}
    for url in (reader, download):
        assert client.get(url, params).status_code == 401
    NodeUser.objects.create_user("view", password="reader123")
    assert client.login(username="view", password="reader123")
    response = client.get(reader, params)
    assert response.status_code == 200
    payload = response.json()
    assert any("algorithm-runtime 消息069" in row["message"] for row in payload["rows"])
    assert all("node-agent 消息" not in row["message"] for row in payload["rows"])
    cursor = payload["cursor"]
    older = client.get(reader, {**params, "before": cursor}).json()["rows"]
    assert older[0]["message"].endswith("019") and older[-1]["message"].endswith("000")
    filtered = client.get(reader, {**params, "q": "TRACE01", "level": "ERROR"}).json()["rows"]
    assert len(filtered) == 1
    assert "<private>" in filtered[0]["exception"]
    agent_rows = client.get(reader, {"day": "2026-12-06"}).json()["rows"]
    assert any("node-agent 消息069" in row["message"] for row in agent_rows)
    response = client.get(download, params)
    expected = runtime.read_bytes()
    with runtime.open("ab") as stream:
        stream.write(b"more log data\n")
    assert int(response["Content-Length"]) == len(expected)
    assert "2026-12-06_algorithm-runtime.log" in response["Content-Disposition"]
    assert b"".join(response.streaming_content) == expected
    legacy = agent.parents[3] / "node-agent.log.1"
    legacy.write_text("old record", encoding="utf-8")
    legacy_rows = client.get(reader, {"day": "legacy"}).json()["rows"]
    assert any("old record" in row["message"] for row in legacy_rows)
    assert client.get(download, {"day": "legacy", "file": legacy.name}).status_code == 200
    assert client.get(download, {**params, "file": "../.env"}).status_code == 404
    assert client.get(download, {**params, "service": "../runtime"}).status_code == 400
    assert client.get(download, {**params, "day": "../.."}).status_code == 400
    assert client.get(reader, {**params, "day": "2026-07-01"}).json()["files"] == []


@pytest.mark.django_db(transaction=True)
def test_asgi_download_is_streamed(archive):
    user = NodeUser.objects.create_user("viewer", password="reader123")
    client = AsyncClient()
    client.force_login(user)
    async_to_sync(_check_stream)(client, archive[1])


async def _check_stream(client, runtime):
    response = await client.get(
        reverse("api_log_download"),
        {"service": "algorithm-runtime", "day": "2026-12-06", "file": runtime.name},
    )
    assert response.status_code == 200 and response.is_async
    assert b"".join([chunk async for chunk in response.streaming_content]) == runtime.read_bytes()
    await sync_to_async(response.close)()


def test_reader_block_boundary(tmp_path: Path):
    directory = tmp_path / "2026/12/06"
    directory.mkdir(parents=True)
    path = directory / "node-agent.log"
    sizes = [100, 66000, 65000, 20]
    records = [json.dumps({"message": "x" * size}) for size in sizes]
    path.write_bytes(("\r\n".join(records) + "\r\n").encode())
    file = LogFile(path, path.stat().st_size)
    rows, _ = read_page(file, None, "", "")
    assert [len(row["message"]) for row in rows] == list(reversed(sizes))


def test_reader_formats_iso_timestamp(tmp_path: Path):
    directory = tmp_path / "2026/12/06"
    directory.mkdir(parents=True)
    path = directory / "node-agent.log"
    path.write_text(
        "\n".join(
            [
                json.dumps(
                    {
                        "timestamp": "2026-12-06T13:30:47.727877+08:00",
                        "level": "INFO",
                        "message": "formatted check",
                    }
                ),
                json.dumps(
                    {
                        "timestamp": "2026-12-06 15:49:52",
                        "level": "INFO",
                        "message": "already formatted check",
                    }
                ),
            ]
        )
        + "\n",
        encoding="utf-8",
    )
    rows, _ = read_page(LogFile(path, path.stat().st_size), None, "", "")
    assert [row["timestamp"] for row in rows] == [
        "2026-12-06 15:49:52",
        "2026-12-06 13:30:47",
    ]


def test_symlinks_excluded(tmp_path):
    directory = tmp_path / "2026/12/06"
    directory.mkdir(parents=True)
    secret = tmp_path / "unrelated"
    secret.write_text("private")
    try:
        (directory / "node-agent.1.log").symlink_to(secret)
        (directory.parent / "07").symlink_to(directory, target_is_directory=True)
    except OSError:
        pytest.skip("Windows symlink privilege unavailable")
    assert list_files(tmp_path, "node-agent", "2026-12-06") == []
    assert list_files(tmp_path, "node-agent", "2026-12-07") == []
