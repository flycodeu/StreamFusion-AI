from __future__ import annotations

import json
import sys
import threading
import time
from io import BytesIO
from pathlib import Path
from uuid import uuid4

import av
import numpy as np
from fastapi.testclient import TestClient

from app.inference.types import BoundingBox, DrawPrimitive
from app.main import create_app
from app.preview import PreviewPublisher
from app.settings import Settings
from app.sources.media import PyAvMediaSource


def _sample_run_payload(
    *,
    run_id: str | None = None,
    mode: str = "ON_DEMAND",
    raw_enabled: bool = False,
) -> dict[str, object]:
    rid = run_id or str(uuid4())
    return {
        "runId": rid,
        "agentInstanceId": "local-1",
        "assignmentId": "local-10",
        "taskId": "local-10",
        "taskVersion": 1,
        "assignmentEpoch": 1,
        "sha256": "b" * 64,
        "spec": {
            "taskId": "local-10",
            "scenarios": [{"scenarioCode": "fire_detect"}],
            "runtime": {
                "preview": {
                    "rawEnabled": raw_enabled,
                    "annotatedMode": mode,
                    "width": 640,
                    "height": 360,
                    "outputFps": 10.0,
                }
            },
        },
        "windows": [],
    }


def test_preview_publisher_ffmpeg_args_raw_and_teardown() -> None:
    spawned: list[tuple[list[str], _FakeProcess]] = []

    class _FakeStdin(BytesIO):
        def __init__(self) -> None:
            super().__init__()
            self.was_closed = False

        def close(self) -> None:
            self.was_closed = True
            super().close()

    class _FakeProcess:
        def __init__(self, cmd: list[str]) -> None:
            self.cmd = cmd
            self.stdin = _FakeStdin()
            self.terminated = False
            self.killed = False
            self._rc: int | None = None

        def poll(self) -> int | None:
            return self._rc

        def terminate(self) -> None:
            self.terminated = True
            self._rc = 0

        def wait(self, timeout: float | None = None) -> int:
            self._rc = 0
            return 0

        def kill(self) -> None:
            self.killed = True
            self._rc = -9

    def _fake_spawn(cmd: list[str]) -> _FakeProcess:
        proc = _FakeProcess(cmd)
        spawned.append((cmd, proc))
        return proc

    run_id = str(uuid4())
    frame = np.zeros((1080, 1920, 3), dtype=np.uint8)

    pub_off = PreviewPublisher(run_id=run_id, mode="OFF", process_factory=_fake_spawn)
    assert not pub_off.submit(frame)
    assert spawned == []
    pub_off.close()

    pub = PreviewPublisher(
        run_id=run_id,
        mode="ON_DEMAND",
        width=641,
        height=361,
        output_fps=15.0,
        raw_enabled=True,
        ffmpeg_bin="C:/tools/ffmpeg.exe",
        process_factory=_fake_spawn,
    )
    try:
        assert pub.output_size == (640, 360)
        assert not pub.is_enabled
        assert not pub.submit(frame)

        pub.set_enabled(True, push_base_url="rtsp://127.0.0.1:8554/algo-preview")
        assert pub.is_enabled
        prim = DrawPrimitive(
            kind="bbox",
            label="火焰 0.91",
            color_rgb=(239, 68, 68),
            bbox=BoundingBox(x1=120.0, y1=140.0, x2=420.0, y2=540.0),
        )
        assert pub.submit(frame, [prim], [{"shape": "RECT", "points": [[0.1, 0.1], [0.8, 0.8]]}])

        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline and len(spawned) < 2:
            time.sleep(0.02)

        assert len(spawned) == 2
        ann_cmd, ann_proc = spawned[0]
        raw_cmd, raw_proc = spawned[1]
        assert ann_cmd[0] == "C:/tools/ffmpeg.exe"
        assert "-bf" in ann_cmd and ann_cmd[ann_cmd.index("-bf") + 1] == "0"
        assert "-rtsp_transport" in ann_cmd
        assert ann_cmd[-1] == f"rtsp://127.0.0.1:8554/algo-preview/{run_id}"
        assert raw_cmd[-1] == f"rtsp://127.0.0.1:8554/algo-preview/{run_id}_raw"

        expected_frame_bytes = 640 * 360 * 3
        deadline = time.monotonic() + 2.0
        while time.monotonic() < deadline:
            if (
                len(ann_proc.stdin.getvalue()) >= expected_frame_bytes
                and len(raw_proc.stdin.getvalue()) >= expected_frame_bytes
            ):
                break
            time.sleep(0.02)
        assert len(ann_proc.stdin.getvalue()) >= expected_frame_bytes
        assert len(raw_proc.stdin.getvalue()) >= expected_frame_bytes

        pub.set_enabled(False)
        deadline = time.monotonic() + 2.0
        while time.monotonic() < deadline and not (ann_proc.terminated and raw_proc.terminated):
            time.sleep(0.02)
        assert ann_proc.terminated and raw_proc.terminated
    finally:
        pub.close()


def test_realtime_pacing_enforces_pts_interval_for_files(tmp_path: Path) -> None:
    clip = tmp_path / "paced.mp4"
    with av.open(str(clip), mode="w") as container:
        stream = container.add_stream("mpeg4", rate=5)
        stream.width = 160
        stream.height = 120
        stream.pix_fmt = "yuv420p"
        for i in range(4):
            arr = np.full((120, 160, 3), i * 20, dtype=np.uint8)
            frame = av.VideoFrame.from_ndarray(arr, format="rgb24")
            for pkt in stream.encode(frame):
                container.mux(pkt)
        for pkt in stream.encode():
            container.mux(pkt)

    stop_ev = threading.Event()
    src = PyAvMediaSource(str(clip))
    src.enable_realtime_pacing(stop_ev)
    started = time.monotonic()
    frames = list(src.open_session())
    elapsed = time.monotonic() - started
    src.close()
    assert len(frames) == 4
    # 4 frames @ 5 FPS span ~0.6s PTS between frame 0 and frame 3.
    assert elapsed >= 0.45


def test_preview_leases_propagate_zlm_target_and_handle_completed(tmp_path: Path) -> None:
    cmd_log = tmp_path / "cmds.jsonl"
    worker = tmp_path / "preview_worker.py"
    worker.write_text(
        "import json, sys\n"
        f"LOG = {str(cmd_log)!r}\n"
        "boot = json.loads(sys.stdin.readline())\n"
        "print(json.dumps({'type':'status','state':'RUNNING','phase':'OBSERVING',"
        "'at':'2026-12-07T00:00:00Z'}), flush=True)\n"
        "while True:\n"
        "    line = sys.stdin.readline()\n"
        "    if not line:\n"
        "        break\n"
        "    with open(LOG, 'a', encoding='utf-8') as f:\n"
        "        f.write(line)\n"
        "    obj = json.loads(line)\n"
        "    if obj.get('type') == 'stop':\n"
        "        break\n",
        encoding="utf-8",
    )
    settings = Settings(_env_file=None, work_dir=tmp_path, max_workers=4)
    app = create_app(settings, worker_command_factory=lambda _req: [sys.executable, str(worker)])

    def _wait_running(client: TestClient, rid: str) -> None:
        deadline = time.monotonic() + 5.0
        while time.monotonic() < deadline:
            if client.get(f"/internal/runtime/v1/runs/{rid}").json()["actualState"] == "RUNNING":
                return
            time.sleep(0.03)
        raise AssertionError(f"run {rid} did not reach RUNNING")

    with TestClient(app) as client:
        # 1. OFF mode -> 403
        off_payload = _sample_run_payload(mode="OFF")
        off_id = str(off_payload["runId"])
        assert client.post("/internal/runtime/v1/runs", json=off_payload).status_code == 201
        _wait_running(client, off_id)
        assert (
            client.post(f"/internal/runtime/v1/runs/{off_id}/preview/lease", json={}).status_code
            == 403
        )
        assert client.delete(f"/internal/runtime/v1/runs/{off_id}").status_code == 200

        always_payload = _sample_run_payload(mode="ALWAYS")
        always_id = str(always_payload["runId"])
        always_payload["previewTarget"] = {
            "pushBaseUrl": "rtsp://127.0.0.1:9554/startup-output",
            "ffmpegBin": "ffmpeg",
        }
        assert client.post("/internal/runtime/v1/runs", json=always_payload).status_code == 201
        _wait_running(client, always_id)
        always = client.post(
            f"/internal/runtime/v1/runs/{always_id}/preview/lease",
            json={"viewerId": "viewer-always", "pushBaseUrl": "rtsp://127.0.0.1:8554/ignored"},
        ).json()
        assert always["publishBaseUrl"] == "rtsp://127.0.0.1:9554/startup-output"
        assert always["app"] == "startup-output"
        assert (
            client.delete(
                f"/internal/runtime/v1/runs/{always_id}/preview/lease/viewer-always"
            ).status_code
            == 200
        )
        assert client.delete(f"/internal/runtime/v1/runs/{always_id}").status_code == 200
        if cmd_log.exists():
            assert all(
                json.loads(line).get("type") != "preview"
                for line in cmd_log.read_text(encoding="utf8").splitlines()
            )

        # 2. ON_DEMAND mode -> passes pushBaseUrl + ffmpegBin and returns ZLM app/stream ids
        od_payload = _sample_run_payload(mode="ON_DEMAND", raw_enabled=True)
        od_id = str(od_payload["runId"])
        assert client.post("/internal/runtime/v1/runs", json=od_payload).status_code == 201
        _wait_running(client, od_id)

        l1 = client.post(
            f"/internal/runtime/v1/runs/{od_id}/preview/lease",
            json={
                "viewerId": "viewer-a",
                "ttlSeconds": 20,
                "pushBaseUrl": "rtsp://127.0.0.1:8554/algo-preview",
                "ffmpegBin": "ffmpeg",
            },
        )
        assert l1.status_code == 200
        body = l1.json()
        assert body["activeViewers"] == 1
        assert body["rawEnabled"] is True
        assert body["app"] == "algo-preview"
        assert body["streamId"] == od_id
        assert body["rawStreamId"] == f"{od_id}_raw"
        assert body["publishBaseUrl"] == "rtsp://127.0.0.1:8554/algo-preview"

        l2 = client.post(
            f"/internal/runtime/v1/runs/{od_id}/preview/lease",
            json={"viewerId": "viewer-b", "pushBaseUrl": "rtsp://127.0.0.1:9554/ignored"},
        )
        assert l2.status_code == 200
        assert l2.json()["publishBaseUrl"] == body["publishBaseUrl"]

        r1 = client.delete(f"/internal/runtime/v1/runs/{od_id}/preview/lease/viewer-a")
        assert r1.status_code == 200 and r1.json()["activeViewers"] == 1
        r2 = client.delete(f"/internal/runtime/v1/runs/{od_id}/preview/lease/viewer-b")
        assert r2.status_code == 200 and r2.json()["activeViewers"] == 0

        deadline = time.monotonic() + 3.0
        preview_cmds: list[dict[str, object]] = []
        while time.monotonic() < deadline:
            if cmd_log.exists():
                preview_cmds = [
                    json.loads(line)
                    for line in cmd_log.read_text(encoding="utf-8").splitlines()
                    if line.strip() and json.loads(line).get("type") == "preview"
                ]
                if len(preview_cmds) >= 2:
                    break
            time.sleep(0.03)
        assert preview_cmds[0]["enabled"] is True
        assert preview_cmds[0]["pushBaseUrl"] == "rtsp://127.0.0.1:8554/algo-preview"
        assert preview_cmds[0]["ffmpegBin"] == "ffmpeg"
        assert preview_cmds[-1]["enabled"] is False
        assert len(preview_cmds) == 2
        next_view = client.post(
            f"/internal/runtime/v1/runs/{od_id}/preview/lease",
            json={"viewerId": "viewer-next", "pushBaseUrl": "rtsp://127.0.0.1:9554/next-output"},
        ).json()
        assert next_view["publishBaseUrl"] == "rtsp://127.0.0.1:9554/next-output"
        assert next_view["app"] == "next-output"
        assert (
            client.delete(
                f"/internal/runtime/v1/runs/{od_id}/preview/lease/viewer-next"
            ).status_code
            == 200
        )
        assert client.delete(f"/internal/runtime/v1/runs/{od_id}").status_code == 200
