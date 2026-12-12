from __future__ import annotations

import hashlib
import json
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import pytest
from django.urls import reverse

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.supervision.runtime_client import RuntimeClient
from app.tasks.local.crypto import encrypt_source
from app.tasks.local.models import LocalTask
from app.tasks.local.spec import (
    SpecValidationError,
    build_runtime_spec,
    validate_and_normalize_config,
    validate_frame_sampling,
)
from app.tasks.local.supervisor import reconcile_local_once
from app.tasks.runs.repository import RunRepository


@pytest.mark.parametrize(
    "timing",
    [
        {"intervalSeconds": 60, "timeoutSeconds": 90},
        {"intervalSeconds": 90, "timeoutSeconds": 60},
        {"times": ["23:59", "09:00", "00:00"], "timeoutSeconds": 90},
        {"times": ["09:01", "09:00"], "timeoutSeconds": 90},
    ],
)
def test_last_sample_must_precede_the_next_trigger_and_timeout(timing: dict[str, object]) -> None:
    cfg = validate_and_normalize_config(
        {
            "schedule": {"mode": "INTERVAL", "observeFrames": 11, **timing},
            "sampling": {"mode": "EVERY_N_SECONDS", "value": 6},
            "scenarios": [{"scenarioCode": "fire_detect", "holdSeconds": 54}],
        }
    )
    with pytest.raises(SpecValidationError, match="采样"):
        validate_frame_sampling(cfg)
    cfg["schedule"]["observeFrames"] = 10
    validate_frame_sampling(cfg)


@pytest.mark.parametrize(
    ("mode", "value", "frames", "seconds"),
    [("FPS", 0.07, 8, 100), ("EVERY_N_SECONDS", 1.4, 91, 126)],
)
def test_decimal_span_includes_hold_but_excludes_window_end(
    mode: str, value: float, frames: int, seconds: int
) -> None:
    cfg = validate_and_normalize_config(
        {
            "schedule": {"mode": "INTERVAL", "observeFrames": frames, "timeoutSeconds": seconds},
            "sampling": {"mode": mode, "value": value},
            "scenarios": [{"scenarioCode": "fire_detect", "holdSeconds": seconds}],
        }
    )
    with pytest.raises(SpecValidationError, match="采样"):
        validate_frame_sampling(cfg)
    cfg["schedule"]["timeoutSeconds"] += 1
    validate_frame_sampling(cfg)


@pytest.mark.parametrize(("seconds", "frames"), [(600, 2), (300, 100)])
def test_frame_spec_preserves_long_intervals(seconds: int, frames: int) -> None:
    span = (frames - 1) * seconds
    cfg = validate_and_normalize_config(
        {
            "schedule": {
                "mode": "INTERVAL",
                "intervalSeconds": span + 1,
                "timeoutSeconds": span + 1,
                "observeFrames": frames,
            },
            "sampling": {"mode": "EVERY_N_SECONDS", "value": seconds},
            "scenarios": [
                {"scenarioCode": "fire_detect", "holdSeconds": span},
                {
                    "scenarioCode": "helmet_missing",
                    "sampling": {"mode": "FPS", "value": 1 / seconds},
                },
            ],
        }
    )
    validate_frame_sampling(cfg)
    spec, _ = build_runtime_spec(1, "门口", 1, "", cfg)
    for binding in spec["scenarios"]:
        assert binding["inferFps"] == 1 / seconds
        assert (frames - 1) / binding["inferFps"] == pytest.approx(span, abs=1e-9)


def test_new_frame_tasks_reject_rates_above_the_cap_but_old_tasks_still_compile() -> None:
    cfg = validate_and_normalize_config(
        {
            "schedule": {"mode": "INTERVAL", "observeFrames": 2},
            "sampling": {"mode": "EVERY_N_SECONDS", "value": 0.01},
            "scenarios": [{"scenarioCode": "fire_detect", "holdSeconds": 0}],
        }
    )
    with pytest.raises(SpecValidationError, match="60 帧"):
        validate_frame_sampling(cfg)
    spec, _ = build_runtime_spec(1, "门口", 1, "", cfg)
    assert spec["scenarios"][0]["inferFps"] == 60
    cfg["sampling"]["value"] = 1 / 60
    validate_frame_sampling(cfg)


@pytest.mark.django_db
def test_precision_upgrade_preserves_live_digest_until_restart(tmp_path: Path) -> None:
    settings = Settings(_env_file=None, work_dir=tmp_path, platform_url="", s3_host="")
    config = {
        "schedule": {"mode": "INTERVAL", "observeFrames": 2, "timeoutSeconds": 601},
        "sampling": {"mode": "EVERY_N_SECONDS", "value": 600},
        "scenarios": [{"scenarioCode": "fire_detect", "holdSeconds": 600}],
    }
    task = LocalTask.objects.create(
        name="门口",
        source_type="RTSP",
        source_display="rtsp://cam/live",
        source_encrypted=encrypt_source(settings, "rtsp://cam/live"),
        desired_state="RUNNING",
        config_json=json.dumps(config),
    )
    old_spec, digest = build_runtime_spec(
        task.id, task.name, task.version, "", config, schedule_anchor=task.updated_at
    )
    old_spec["scenarios"][0]["inferFps"] = round(1 / 600, 6)
    old_sha = hashlib.sha256(
        json.dumps(old_spec, ensure_ascii=False, sort_keys=True).encode()
    ).hexdigest()
    assert digest != old_sha
    assignment = f"local-{task.id}"
    previous = str(uuid4())
    runtime = Mock(spec=RuntimeClient)
    runtime.list_runs.return_value = [
        {
            "runId": previous,
            "assignmentId": assignment,
            "taskVersion": task.version,
            "sha256": old_sha,
            "actualState": "RUNNING",
        }
    ]
    runs = RunRepository()
    reconcile_local_once(settings, runtime=runtime, runs=runs)
    assert runs.get(assignment, task.version).sha256 == old_sha
    runtime.start_run.assert_not_called()
    runtime.list_runs.return_value = []
    runtime.capabilities.return_value = {"availableSlots": 1}
    runtime.start_run.side_effect = lambda payload: {**payload, "actualState": "RUNNING"}
    reconcile_local_once(settings, runtime=runtime, runs=runs)
    restarted = runs.get(assignment, task.version)
    assert restarted.run_id != previous and restarted.sha256 == digest
    assert runtime.start_run.call_args.args[0]["spec"]["scenarios"][0]["inferFps"] == 1 / 600


@pytest.mark.django_db
def test_frame_limits_apply_only_to_new_submissions(client, settings, tmp_path: Path) -> None:
    settings.NODE = Settings(_env_file=None, work_dir=tmp_path, platform_url="", s3_host="")
    client.force_login(NodeUser.objects.create_superuser("admin", password="adminPass123"))
    tasks = reverse("api_local_tasks")
    schedule = {"mode": "INTERVAL", "intervalSeconds": 2, "observeFrames": 3}
    override = {"scenarioCode": "fire_detect", "sampling": {"mode": "FPS", "value": 2}}
    cfg = {"schedule": schedule, "scenarios": [{"scenarioCode": "helmet_missing"}, override]}
    body = {"name": "门口", "sourceUrl": "rtsp://cam/live", "version": 1, "config": cfg}
    invalid = client.post(tasks, body, content_type="application/json")
    assert invalid.status_code == 400 and invalid.json()["code"] == "INVALID_LOCAL_TASK"
    assert not LocalTask.objects.exists()
    schedule["intervalSeconds"] = 3
    override["holdSeconds"] = 1
    response = client.post(tasks, body, content_type="application/json")
    assert response.status_code == 201
    task_id = response.json()["item"]["id"]
    detail = reverse("api_local_task_detail", args=[task_id])
    override["holdSeconds"] = 2
    invalid = client.put(detail, body, content_type="application/json")
    assert invalid.status_code == 400
    assert "第 2 个场景" in invalid.json()["message"] and "持续判定" in invalid.json()["message"]
    assert LocalTask.objects.get(pk=task_id).version == 1

    LocalTask.objects.filter(pk=task_id).update(config_json=json.dumps(cfg))
    legacy = client.get(detail)
    assert legacy.status_code == 200
    assert legacy.json()["item"]["config"]["schedule"]["observeFrames"] == 3
