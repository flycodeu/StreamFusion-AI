"""Regression tests for ALGO-DEV-01 / ARCH-HARDENING-07 node-agent fixes."""

from __future__ import annotations

import hashlib
import os
import time
from datetime import UTC, datetime, timedelta
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import uuid4

import pytest

from app.archive.uploader import enforce_staging_quota, process_pending_images
from app.config.settings import Settings
from app.core.enums import EventPlatformState, EventSourceType, ImageKind, ImageStorageState
from app.event_records.models import NodeEventImage, NodeEventRecord
from app.nodes.sources import source_key
from app.platform.reporting.sender import process_pending_reports
from app.platform.task_sync.models import Assignment
from app.platform.task_sync.run_actions import start_new_run
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.storage.seaweedfs import SeaweedFsClient, StorageError
from app.supervision.runtime_client import RuntimeClient
from app.tasks.runs.repository import RunRepository


@pytest.mark.django_db
def test_concurrent_uploader_lock_and_conditional_update_never_clobber_verified(
    tmp_path: Path,
) -> None:
    cfg = Settings(_env_file=None, work_dir=tmp_path, platform_url="", s3_host="127.0.0.1")
    data = b"img-bytes"
    sha = hashlib.sha256(data).hexdigest()
    ev = NodeEventRecord.objects.create(
        event_id=str(uuid4()),
        source_type=EventSourceType.LOCAL.value,
        assignment_id="local-1",
        task_version=1,
        run_id="r1",
        binding_id="b1",
        scenario_code="fire_detect",
        subject_key="label:fire",
        observed_at=datetime(2026, 12, 8, 10, 0, 0, tzinfo=UTC),
        model_digest="a" * 64,
        confidence=0.9,
        reason_code="FIRE_DETECTED",
        save_raw_image=False,
        save_annotated_image=True,
        platform_state=EventPlatformState.LOCAL_ONLY.value,
    )
    img_path = tmp_path / "agent-evidence-staging" / ev.event_id / "img1.jpg"
    img_path.parent.mkdir(parents=True, exist_ok=True)
    img_path.write_bytes(data)
    img = NodeEventImage.objects.create(
        image_id=str(uuid4()),
        event=ev,
        kind=ImageKind.ANNOTATED_IMAGE.value,
        staging_path=str(img_path),
        bucket="node-evidence",
        object_key="annotated/img1.jpg",
        size_bytes=len(data),
        sha256=sha,
        storage_state=ImageStorageState.STAGED.value,
    )

    reentrant_result: list[int] = []

    class _FailS3(SeaweedFsClient):
        def __init__(self) -> None:
            super().__init__(host="127.0.0.1", port=8333, bucket="node-evidence")

        def put_object(self, key: str, payload: bytes, content_type: str = "image/jpeg") -> None:
            raise StorageError("simulated s3 failure")

    # 1. Verify _UPLOAD_LOCK blocks concurrent background scans while an upload is active.
    class _LockTestingS3(SeaweedFsClient):
        def __init__(self) -> None:
            super().__init__(host="127.0.0.1", port=8333, bucket="node-evidence")

        def put_object(self, key: str, payload: bytes, content_type: str = "image/jpeg") -> None:
            reentrant_result.append(process_pending_images(cfg, client=_FailS3()))

        def get_object(self, key: str) -> bytes:
            return data

    assert process_pending_images(cfg, client=_LockTestingS3()) == 1
    assert reentrant_result == [0]
    img.refresh_from_db()
    assert img.storage_state == ImageStorageState.VERIFIED.value

    # 2. Verify conditional STAGED update never clobbers a row already marked VERIFIED mid-flight.
    ev2 = NodeEventRecord.objects.create(
        event_id=str(uuid4()),
        source_type=EventSourceType.LOCAL.value,
        assignment_id="local-1",
        task_version=1,
        run_id="r1",
        binding_id="b1",
        scenario_code="fire_detect",
        subject_key="label:fire2",
        observed_at=datetime(2026, 12, 8, 10, 0, 1, tzinfo=UTC),
        model_digest="a" * 64,
        confidence=0.9,
        reason_code="FIRE_DETECTED",
        save_raw_image=False,
        save_annotated_image=True,
        platform_state=EventPlatformState.LOCAL_ONLY.value,
    )
    img_path2 = tmp_path / "agent-evidence-staging" / ev2.event_id / "img2.jpg"
    img_path2.parent.mkdir(parents=True, exist_ok=True)
    img_path2.write_bytes(data)
    img2 = NodeEventImage.objects.create(
        image_id=str(uuid4()),
        event=ev2,
        kind=ImageKind.ANNOTATED_IMAGE.value,
        staging_path=str(img_path2),
        bucket="node-evidence",
        object_key="annotated/img2.jpg",
        size_bytes=len(data),
        sha256=sha,
        storage_state=ImageStorageState.STAGED.value,
        retry_count=4,
    )

    class _RaceS3(SeaweedFsClient):
        def __init__(self) -> None:
            super().__init__(host="127.0.0.1", port=8333, bucket="node-evidence")

        def put_object(self, key: str, payload: bytes, content_type: str = "image/jpeg") -> None:
            # Simulate another worker marking VERIFIED & deleting file right before failure.
            NodeEventImage.objects.filter(image_id=img2.image_id).update(
                storage_state=ImageStorageState.VERIFIED.value
            )
            raise StorageError("concurrent race failure")

    assert process_pending_images(cfg, client=_RaceS3()) == 0
    img2.refresh_from_db()
    assert img2.storage_state == ImageStorageState.VERIFIED.value
    assert img2.retry_count == 4


@pytest.mark.django_db
def test_enforce_staging_quota_evicts_failed_then_oldest_staged(tmp_path: Path) -> None:
    # Default quota is 2 GiB; override to 1 MiB for bounded test eviction.
    default_cfg = Settings(_env_file=None, work_dir=tmp_path, platform_url="", s3_host="")
    assert default_cfg.evidence_staging_max_bytes == 2 * 1024 * 1024 * 1024

    cfg = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="",
        s3_host="",
        evidence_staging_max_bytes=1024 * 1024,
    )
    staging = tmp_path / "agent-evidence-staging"
    staging.mkdir(parents=True, exist_ok=True)

    def _mk_img(name: str, size: int, state: str, age_sec: float) -> tuple[NodeEventImage, Path]:
        eid = str(uuid4())
        ev = NodeEventRecord.objects.create(
            event_id=eid,
            source_type=EventSourceType.LOCAL.value,
            assignment_id="local-2",
            task_version=1,
            run_id="r2",
            binding_id="b1",
            scenario_code="fire_detect",
            subject_key=f"label:{name}",
            observed_at=datetime(2026, 12, 8, 10, 0, 0, tzinfo=UTC),
            model_digest="a" * 64,
            confidence=0.9,
            reason_code="FIRE_DETECTED",
            save_raw_image=False,
            save_annotated_image=True,
            platform_state=EventPlatformState.LOCAL_ONLY.value,
        )
        p = staging / eid / name
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(b"x" * size)
        ts = time.time() - age_sec
        os.utime(p, (ts, ts))
        row = NodeEventImage.objects.create(
            image_id=str(uuid4()),
            event=ev,
            kind=ImageKind.ANNOTATED_IMAGE.value,
            staging_path=str(p),
            bucket="node-evidence",
            object_key=f"annotated/{name}",
            size_bytes=size,
            sha256="a" * 64,
            storage_state=state,
        )
        return row, p

    # Total = 500 KiB FAILED + 400 KiB STAGED (old) + 400 KiB STAGED (new) = 1300 KiB > 1024 KiB.
    failed_row, failed_path = _mk_img("failed.jpg", 500 * 1024, ImageStorageState.FAILED.value, 10)
    old_row, old_path = _mk_img("old_staged.jpg", 400 * 1024, ImageStorageState.STAGED.value, 500)
    new_row, new_path = _mk_img("new_staged.jpg", 400 * 1024, ImageStorageState.STAGED.value, 5)

    evicted = enforce_staging_quota(cfg)
    assert evicted == 1
    assert not failed_path.exists()
    assert old_path.is_file()
    assert new_path.is_file()

    failed_row.refresh_from_db()
    assert failed_row.storage_state == ImageStorageState.MISSING.value
    assert failed_row.last_error == "AGENT_STAGING_QUOTA_EVICTED"

    # Push further with another 400 KiB STAGED file -> oldest STAGED (old_path) gets evicted too.
    _mk_img("newest_staged.jpg", 400 * 1024, ImageStorageState.STAGED.value, 1)
    evicted2 = enforce_staging_quota(cfg)
    assert evicted2 == 1
    assert not old_path.exists()
    assert new_path.is_file()
    old_row.refresh_from_db()
    assert old_row.storage_state == ImageStorageState.MISSING.value


def test_runtime_client_paginates_pending_and_allows_over_1mb(tmp_path: Path) -> None:
    cfg = Settings(_env_file=None, work_dir=tmp_path, platform_url="", s3_host="")
    rt = RuntimeClient(cfg)
    seen_paths: list[str] = []
    large_desc = "x" * 1024
    big_payload = ('{"items":[{"eventId":"e1","pad":"' + (large_desc * 1100) + '"}]}').encode(
        "utf-8"
    )
    assert len(big_payload) > 1024 * 1024

    class _Resp:
        status = 200

        def read(self, n: int) -> bytes:
            assert n >= 4 * 1024 * 1024
            return big_payload

        def __enter__(self) -> _Resp:
            return self

        def __exit__(self, *_args: object) -> None:
            return None

    class _Conn:
        def request(self, _m: str, path: str, _b: object, _h: object) -> None:
            seen_paths.append(path)

        def getresponse(self) -> _Resp:
            return _Resp()

        def close(self) -> None:
            pass

    import http.client

    orig_conn = http.client.HTTPConnection
    http.client.HTTPConnection = lambda *_a, **_k: _Conn()  # type: ignore[misc,assignment]
    try:
        items = rt.list_pending_events(limit=50)
    finally:
        http.client.HTTPConnection = orig_conn  # type: ignore[misc]

    assert seen_paths == ["/internal/runtime/v1/events/pending?limit=50&includeIntents=true"]
    assert len(items) == 1
    assert items[0]["eventId"] == "e1"


@pytest.mark.django_db
def test_platform_start_new_run_injects_preview_target(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    cfg = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        zlm_host="127.0.0.1",
        zlm_http_port=8080,
        zlm_rtsp_port=1554,
        ffmpeg_bin=Path(__file__),
        scenarios={"fire_detect": "standard-2"},
    )
    client = Mock(spec=PlatformClient)
    client.settings = cfg
    client.instance = "inst-1"
    client.fetch_stream.return_value = "rtsp://cam/stream"
    client.report.return_value = {}

    runtime = Mock(spec=RuntimeClient)
    runtime.start_run.return_value = {"actualState": "PREPARING", "phase": "STARTING", "pid": 100}

    runs = RunRepository()
    item = Assignment.model_validate(
        {
            "assignmentId": "501",
            "taskId": "50",
            "taskVersion": 1,
            "assignmentEpoch": 1,
            "desiredState": "RUNNING",
            "state": "ACCEPTED",
            "sha256": "a" * 64,
            "schemaVersion": "2.2",
        }
    )

    monkeypatch.setattr(
        "app.platform.task_sync.run_actions.resolve_local_media_runtime",
        lambda _s: SimpleNamespace(
            push_base_url="rtsp://127.0.0.1:1554/algo-preview",
            ffmpeg_bin=str(Path(__file__)),
        ),
    )
    start_new_run(
        client=client,
        runs=runs,
        runtime=runtime,
        item=item,
        local=None,
        run_id=None,
        spec_obj={"taskId": "50", "scenarios": []},
        windows=[],
        valid_until=None,
        started_lease_until=(datetime.now(UTC) + timedelta(seconds=30)).isoformat(),
        expiry_cache={},
        already_stopped=set(),
        desired_active_run_ids=set(),
        release_upgrade_fn=lambda _k: None,
    )
    sent = runtime.start_run.call_args.args[0]
    assert sent["previewTarget"]["pushBaseUrl"] == "rtsp://127.0.0.1:1554/algo-preview"


@pytest.mark.django_db
def test_sender_401_does_not_increment_retry_count_to_failed(tmp_path: Path) -> None:
    cfg = Settings(
        _env_file=None,
        work_dir=tmp_path,
        node_id="edge",
        platform_url="http://localhost:8000",
        platform_token="x" * 32,
    )
    ev = NodeEventRecord.objects.create(
        origin_key=source_key(cfg),
        event_id=str(uuid4()),
        source_type=EventSourceType.PLATFORM.value,
        assignment_id="501",
        task_version=1,
        run_id="r1",
        binding_id="b1",
        scenario_code="fire_detect",
        subject_key="label:fire",
        observed_at=datetime(2026, 12, 8, 10, 0, 0, tzinfo=UTC),
        model_digest="a" * 64,
        confidence=0.9,
        reason_code="FIRE_DETECTED",
        save_raw_image=False,
        save_annotated_image=False,
        platform_state=EventPlatformState.PENDING_SEND.value,
        retry_count=11,
    )
    client = Mock(spec=PlatformClient)
    client.settings = cfg
    client.request.side_effect = RejectedRequest(401, "/events", "UNAUTHORIZED")

    assert process_pending_reports(client) == 0
    ev.refresh_from_db()
    assert ev.platform_state == EventPlatformState.PENDING_SEND.value
    assert ev.retry_count == 11
