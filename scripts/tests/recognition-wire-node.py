"""Isolated Runtime + Agent peer of the Java recognition integration fixture."""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import sys
from datetime import UTC, datetime
from pathlib import Path
from time import monotonic, sleep
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[2]
NODE = ROOT / "algorithm-node"


def capture(run_id: str, directory: Path, at: str) -> None:
    sys.path.insert(0, str(NODE / "runtime"))
    import numpy as np
    from app.events.engine import EventEngine, EvidencePolicy
    from app.evidence.capture_worker import CaptureWorker
    from app.evidence.packager import EvidencePackager
    from app.inference.types import BoundingBox, Detection, DrawPrimitive
    from app.scenes.base import SceneOutput, SubjectJudgment

    frame = np.full((96, 128, 3), 24, dtype=np.uint8)
    frame[27:75, 33:81] = (248, 114, 72)
    box = BoundingBox(33, 27, 81, 75)
    det = Detection(1, "fire", 0.94, box, "fire-smoke-detector", "b" * 64)
    mark = DrawPrimitive("bbox", "FIRE", (255, 0, 0), bbox=box, subject_key="label:fire")
    event = EventEngine("604", 1, run_id).process(
        binding_id="bind-fire",
        scenario_code="fire_smoke",
        source_session_id="capture-1",
        frame_index=1,
        pts_sec=1.0,
        observed_at_utc=datetime.fromisoformat(at),
        hold_seconds=0,
        cooldown_seconds=60,
        model_code=det.model_code,
        model_sha256=det.model_sha256,
        judgments=[
            SubjectJudgment(
                "label:fire",
                "RECOGNIZED",
                "FIRE_DETECTED",
                0.94,
                box,
                overlays=(mark,),
                detections=(det,),
                output=SceneOutput(data={
                    "mark": os.environ.get("SF_FIXTURE_OCR_TEXT", "000731"),
                    "segments": ["A07", "002"],
                    "values": [12, 34],
                }),
            )
        ],
        evidence_policy=EvidencePolicy(save_annotated_image=True),
    )
    capture_worker = CaptureWorker()
    manifests = []
    try:
        EvidencePackager(directory / "runtime-staging").stage_event(
            event[0], frame_rgb=frame, capture=capture_worker, on_delivery=manifests.append
        )
    finally:
        capture_worker.close()
    summary, manifest = manifests
    assert summary["capturePending"] and summary["eventId"] == manifest["eventId"]
    (directory / "runtime-intent.json").write_text(json.dumps(summary), encoding="utf-8")
    shutil.copyfile(manifest["images"][0]["path"], directory / "result.jpg")
    (directory / "runtime.json").write_text(json.dumps(manifest), encoding="utf-8")


def send(platform: str, instance: str, camera: str, run_id: str, directory: Path, *, live: bool = False) -> None:
    sys.path.insert(0, str(NODE / "node-agent"))
    os.environ["DJANGO_SETTINGS_MODULE"] = "tests.django_settings"
    import django

    django.setup()
    from django.core.management import call_command

    from app.archive.uploader import process_pending_images
    from app.config.settings import Settings
    from app.event_records.models import NodeEventImage, NodeEventRecord
    from app.event_records.repository import ingest_runtime_delivery
    from app.platform.reporting.sender import process_pending_reports
    from app.platform.task_sync.models import Assignment
    from app.platform.transport.client import PlatformClient

    call_command("migrate", verbosity=0)
    directory.mkdir(parents=True, exist_ok=True)
    s3 = urlsplit(os.environ["SF_FIXTURE_S3_URL"])
    cfg = Settings(
        _env_file=None,
        work_dir=directory,
        platform_url=platform,
        node_id="edge",
        platform_token="fixture-machine-token-for-result-000001",
        scenarios={"vehicle_recognition": "standard-1"} if live else {"fire_smoke": "standard-2"},
        runtime_port=int(os.environ.get("SF_RESULT_RUNTIME_PORT", "8101")),
        runtime_token=os.environ.get("SF_RESULT_RUNTIME_TOKEN"),
        runtime_staging_dir=os.environ.get("SF_RESULT_RUNTIME_STAGING"),
        s3_host=s3.hostname,
        s3_port=s3.port or 80,
        s3_bucket=os.getenv("SF_FIXTURE_S3_BUCKET", "fixture-results"),
    )
    client = PlatformClient(cfg, instance=instance)
    opened_at = (
        datetime.fromisoformat(os.environ["SF_FIXTURE_OBSERVED_AT"])
        if "SF_FIXTURE_OBSERVED_AT" in os.environ
        else datetime.now(UTC)
    )
    at = opened_at.isoformat()
    item = Assignment(
        assignmentId="604",
        taskId="603",
        taskVersion=1,
        assignmentEpoch=1,
        desiredState="RUNNING",
        state="ACCEPTED",
        sha256=os.environ["SF_FIXTURE_SPEC_SHA256"],
    )
    try:
        client.register()
        assert client.result_protocol == 2, "result v2 not negotiated"
        assert client.result_evidence_recovery, "evidence recovery was not negotiated"
        if live:
            send_live(cfg, client, directory)
            return
        client.pin_result_run(item, run_id, camera)
        client.report(item, "RUNNING", run_id=run_id, observed_at=at)
        client.confirm_result_run(item, run_id)
        rpython = (
            NODE / "runtime" / ".venv" / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
        )
        subprocess.run(
            [str(rpython), __file__, "--capture", run_id, str(directory), at],
            check=True,
            timeout=25,
        )
        delivery = json.loads((directory / "runtime.json").read_text(encoding="utf-8"))
        summary = json.loads((directory / "runtime-intent.json").read_text(encoding="utf-8"))
        options = dict(
            agent_staging_dir=directory / "agent-evidence-staging",
            allowed_runtime_staging_dirs=[directory / "runtime-staging"],
            bucket=cfg.s3_bucket,
        )
        event = ingest_runtime_delivery(summary, **options)
        real_batch = client.result_batch
        sent = []
        statuses = []

        def request(items):
            raw = real_batch(items)
            sent.append(items)
            statuses.append(json.loads(raw)["data"]["items"][0])
            if len(sent) == 1:
                raise OSError("fixture: lost acknowledgement after server commit")
            return raw

        client.result_batch = request
        assert process_pending_reports(client) == 0
        NodeEventRecord.objects.filter(pk=event.pk).update(next_retry_at=None)
        assert process_pending_reports(client) == 1, statuses
        assert sent[0] == sent[1] and statuses[1]["status"] == "DUPLICATE", statuses
        assert process_pending_images(cfg) == 0
        assert ingest_runtime_delivery(delivery, **options).pk == event.pk
        images = NodeEventImage.objects.filter(event=event, kind="ANNOTATED_IMAGE")
        images.update(storage_state="FAILED", last_error="fixture object store unavailable")
        assert process_pending_reports(client) == 1, statuses
        assert sent[-1][0]["revision"] == 2
        assert sent[-1][0]["evidence"]["annotated"]["state"] == "MISSING"

        images.update(storage_state="STAGED")
        assert process_pending_images(cfg) == 1
        assert process_pending_reports(client) == 1, statuses
        assert (
            sent[-1][0]["revision"] == 3
            and sent[-1][0]["evidence"]["annotated"]["state"] == "READY"
        )
        duplicate = json.loads(real_batch(sent[-1]))["data"]["items"][0]
        assert duplicate["status"] == "DUPLICATE", duplicate
        result = dict(
            eventId=event.pk,
            evidenceId=delivery["images"][0]["imageId"],
            observedAt=at,
            runId=run_id,
            sha256=hashlib.sha256((directory / "result.jpg").read_bytes()).hexdigest(),
            receipts=[o["status"] for o in statuses + [duplicate]],
        )
        (directory / "receipt.json").write_text(json.dumps(result), encoding="utf-8")
        print(json.dumps(result), flush=True)
    finally:
        client.close()


def send_live(settings, client, directory: Path) -> None:
    from app.archive.uploader import process_pending_images
    from app.event_records.harvester import harvest_runtime_events
    from app.event_records.models import NodeEventRecord
    from app.nodes.sources import source_key
    from app.platform.reporting.sender import process_pending_reports
    from app.platform.task_sync.exchange import sync_assignments
    from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
    from app.tasks.inbox.repository import TaskInbox
    from app.tasks.runs.repository import RunRepository

    runtime = RuntimeClient(settings)
    inbox, runs = TaskInbox(source_key(settings)), RunRepository()
    runtime.fence(client.instance, scope="PLATFORM")
    start = runtime.start_run
    attempts = []

    def lose_start_response(payload):
        state = start(payload)
        attempts.append(payload["runId"])
        if len(attempts) == 1:
            raise RuntimeUnavailable("fixture lost response after starting Worker")
        return state

    runtime.start_run = lose_start_response
    waiting, windows = {}, {}
    end = monotonic() + 55
    try:
        while monotonic() < end:
            sync_assignments(client, inbox, runs, runtime, settings.scenarios, windows)
            harvest_runtime_events(settings, runtime, upload_images=False, waiting=waiting)
            process_pending_images(settings)
            process_pending_reports(client)
            acked = NodeEventRecord.objects.filter(platform_state="ACKED").first()
            if acked and acked.result_revision == 2:
                assert attempts == [acked.run_id], attempts
                (directory / "receipt.json").write_text(
                    json.dumps({"eventId": acked.event_id, "runId": acked.run_id}), encoding="utf-8"
                )
                return
            sleep(0.25)
        raise AssertionError(f"No acknowledged result; Runtime phases: {runtime.list_runs()}")
    finally:
        for run_id in set(attempts):
            runtime.stop_run(run_id)


if __name__ == "__main__":
    if sys.argv[1] == "--capture":
        capture(sys.argv[2], Path(sys.argv[3]), sys.argv[4])
    else:
        send(*sys.argv[1:5], Path(sys.argv[5]), live="--live" in sys.argv[6:])
