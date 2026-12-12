from __future__ import annotations

import json
from pathlib import Path
from unittest.mock import Mock

import pytest
from django.contrib.admin.models import LogEntry
from django.urls import reverse

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.reconciler import reconcile_runs
from app.platform.transport.client import PlatformClient
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.capacity import node_capacity, reserve_local
from app.tasks.inbox.repository import TaskInbox
from app.tasks.inference import ensure_inference_policy
from app.tasks.local.models import LocalTask
from app.tasks.local.supervisor import reconcile_local_once
from app.tasks.models import InferencePolicy
from app.tasks.runs.repository import RunRepository
from tests.test_local_tasks import _minimal_body
from tests.test_run_reconciler import _grant, _item_and_raw

pytestmark = pytest.mark.django_db
CODE = "MODEL_CAPACITY_EXCEEDED"
REJECTED = RuntimeRejected(503, "model full", code=CODE)
POLICY = {"version": 0, "defaultLimit": 5, "overrides": {}}
CHANGE = {"version": 0, "defaultLimit": 8, "overrides": {"fire": 3}}


def _snapshot(policy: dict) -> dict:
    return {
        "installedModels": ["fire", "helmet"],
        "policy": policy,
        "maxTasks": 10,
        "occupied": 5,
        "availableSlots": 5,
        "instances": [
            {
                "modelCode": "fire",
                "runs": [{"identity": "a" * 64 + f":{n:064x}"} for n in range(5)],
            },
        ],
    }


@pytest.fixture
def rt(monkeypatch):
    runtime = Mock(spec=RuntimeClient)
    runtime.inference_snapshot.return_value = _snapshot(POLICY)
    runtime.apply_inference_policy.side_effect = _snapshot
    runtime.list_runs.return_value = []
    runtime.capabilities.return_value = {"runningTasks": 5, "maxTasks": 10, "availableSlots": 5}
    for module in ("inference_views", "local.views", "local.supervisor"):
        monkeypatch.setattr(f"app.tasks.{module}.RuntimeClient", lambda *_: runtime)
    return runtime


@pytest.fixture
def admin(client):
    user = NodeUser.objects.create_superuser("admin", password="Testing123")
    client.force_login(user)
    return user


def _post(client, body: dict):
    return client.post(
        reverse("api_inference"), data=json.dumps(body), content_type="application/json"
    )


def test_access_and_default_policy(client, rt):
    url = reverse("api_inference")
    assert client.get(url).status_code == 401
    client.force_login(NodeUser.objects.create_user("read", password="Testing123"))
    result = client.get(url).json()
    assert result["applied"] and result["savedPolicy"] == POLICY
    assert result["runtime"]["availableSlots"] == 5
    assert _post(client, CHANGE).status_code == 403
    rt.apply_inference_policy.assert_not_called()
    assert not InferencePolicy.objects.exists()


@pytest.mark.parametrize(
    "invalid",
    [
        {"defaultLimit": 0},
        {"defaultLimit": 257},
        {"defaultLimit": True},
        {"defaultLimit": "5"},
        {"overrides": {"fire": False}},
        {"overrides": {"unknown": 5}},
        {"protected": {"fire": []}},
    ],
)
def test_invalid_policy_never_applied(client, rt, admin, invalid):
    assert _post(client, {**CHANGE, **invalid}).status_code == 400
    rt.apply_inference_policy.assert_not_called()
    assert not InferencePolicy.objects.exists()


def test_reduce_restore_release_and_conflict(client, rt, admin):
    saved = {**CHANGE, "version": 1}
    result = _post(client, CHANGE).json()
    assert result["savedPolicy"] == saved and result["applied"]
    row = InferencePolicy.objects.get()
    assert row.protected == {"fire": ["a" * 64 + f":{n:064x}" for n in range(5)]}
    assert not row.pending
    log = LogEntry.objects.get(content_type__model="inferencepolicy")
    assert log.user_id == admin.id
    assert json.loads(log.change_message) == {"before": POLICY, "requested": saved}
    # Cold Runtime must restore confirmed limits and original stable identities before admission.
    ensure_inference_policy(rt)
    rt.apply_inference_policy.assert_called_with({**saved, "protected": row.protected})
    rt.inference_snapshot.return_value = _snapshot({**saved, "protected": {}})
    ensure_inference_policy(rt)
    assert not InferencePolicy.objects.get().protected
    assert _post(client, CHANGE).status_code == 409
    assert rt.apply_inference_policy.call_count == 2
    assert InferencePolicy.objects.count() == 1


def test_changing_membership_aborts_shrink(client, rt, admin):
    rt.apply_inference_policy.side_effect = RuntimeRejected(409, "changed")
    assert _post(client, CHANGE).status_code == 409
    row = InferencePolicy.objects.get()
    assert not row.pending and not row.version
    assert row.default_limit == 5 and not row.protected


def test_policy_response_lost_then_readback(client, rt, admin):
    rt.apply_inference_policy.side_effect = RuntimeUnavailable()
    rt.inference_snapshot.side_effect = [_snapshot(POLICY), RuntimeUnavailable()]
    result = _post(client, CHANGE).json()
    assert result["runtime"] is None and result["error"] and not result["applied"]
    row = InferencePolicy.objects.get()
    assert row.version == 0 and row.pending["version"] == 1
    rt.inference_snapshot.side_effect = None
    rt.inference_snapshot.return_value = _snapshot(row.pending)
    ensure_inference_policy(rt)
    row.refresh_from_db()
    assert row.version == 1 and not row.pending
    rt.apply_inference_policy.assert_called_once()
    rt.inference_snapshot.side_effect = RuntimeUnavailable()
    result = client.get(reverse("api_inference")).json()
    assert result["runtime"] is None and not result["applied"]
    assert result["savedPolicy"]["version"] == 1


def test_unapplied_timeout_can_be_superseded_without_reusing_version(client, rt, admin):
    rt.apply_inference_policy.side_effect = RuntimeUnavailable()
    rt.inference_snapshot.side_effect = [_snapshot(POLICY), RuntimeUnavailable()]
    pending = _post(client, CHANGE).json()["savedPolicy"]
    rt.inference_snapshot.side_effect = None
    rt.apply_inference_policy.side_effect = _snapshot
    ensure_inference_policy(rt)
    shown = client.get(reverse("api_inference")).json()
    assert not shown["applied"] and shown["error"] and shown["savedPolicy"] == pending
    assert _post(client, CHANGE).status_code == 409
    rt.apply_inference_policy.side_effect = RuntimeRejected(409, "membership changed")
    assert _post(client, pending).status_code == 409
    assert InferencePolicy.objects.get().pending["version"] == 1
    rt.apply_inference_policy.side_effect = _snapshot
    retry = _post(client, {**pending, "defaultLimit": 7}).json()
    assert retry["applied"] and retry["savedPolicy"] == {**CHANGE, "version": 2, "defaultLimit": 7}
    assert not InferencePolicy.objects.get().pending
    assert rt.apply_inference_policy.call_count == 3


def test_timeout_already_applied_repeated_save_is_idempotent(client, rt, admin):
    rt.apply_inference_policy.side_effect = RuntimeUnavailable()
    rt.inference_snapshot.side_effect = [_snapshot(POLICY), RuntimeUnavailable()]
    pending = _post(client, CHANGE).json()["savedPolicy"]
    rt.inference_snapshot.side_effect = None
    rt.inference_snapshot.return_value = _snapshot(InferencePolicy.objects.get().pending)
    retry = _post(client, pending).json()
    assert retry["applied"] and retry["savedPolicy"] == pending
    assert not InferencePolicy.objects.get().pending
    rt.apply_inference_policy.assert_called_once()


def test_changing_another_limit_during_restart_preserves_protection(client, rt, admin):
    saved = _post(client, CHANGE).json()["savedPolicy"]
    original = InferencePolicy.objects.get().protected
    rt.inference_snapshot.return_value = {
        **_snapshot({**saved, "protected": original}),
        "instances": [],
    }
    assert _post(client, {**saved, "defaultLimit": 6}).status_code == 409
    assert InferencePolicy.objects.get().protected == original
    rt.apply_inference_policy.assert_called_once()


@pytest.mark.parametrize(("agent_max", "runtime_max"), [(1, 5), (None, 1)])
def test_preparing_stopping_pending_and_local_share_quota(
    rt, tmp_path: Path, monkeypatch, agent_max: int | None, runtime_max: int
):
    settings = Settings(_env_file=None, work_dir=tmp_path, max_tasks=agent_max)
    monkeypatch.setattr(
        "app.platform.task_sync.assignments.sampler.latest_snapshot",
        lambda: {"inference": {"maxTasks": runtime_max}},
    )
    item, raw = _item_and_raw()
    inbox = TaskInbox()
    platform = Mock(spec=PlatformClient)
    platform.settings = settings
    platform.instance = "agent1"
    platform.request.return_value = raw
    # A local request is in progress; an inbound platform request cannot steal its last slot.
    with reserve_local("local-1", 1) as admitted:
        assert admitted
        receive_assignment(platform, inbox, item, scenarios={"helmet_missing": "standard-2"})
        platform.report.assert_called_once_with(item, "FAILED", "CAPACITY_EXCEEDED")
    inbox.store(item.assignmentId, item.taskVersion, item.taskId, "agent1", item.sha256, raw)
    with reserve_local("local-1", 1) as admitted:
        assert not admitted
    caps = {"maxTasks": 8, "availableSlots": 7, "runningTasks": 0}
    assert node_capacity(caps, 3) == {"maxTasks": 3, "occupied": 1, "availableSlots": 2}
    from app.supervision.run_helpers import make_run_record

    repo = RunRepository()
    for aid, state in [(item.assignmentId, "PREPARING"), ("local-2", "STOPPING")]:
        repo.upsert(
            make_run_record(
                assignment_id=aid,
                version=item.taskVersion,
                task_id=aid,
                epoch=1,
                sha256=item.sha256,
                instance="agent1",
                run_id=aid,
                actual_state=state,
                phase=state,
            )
        )
    pending, encoded = _item_and_raw(assignment_id="12345")
    inbox.store(
        pending.assignmentId, pending.taskVersion, pending.taskId, "agent1", pending.sha256, encoded
    )
    assert node_capacity(caps, 3) == {"maxTasks": 3, "occupied": 3, "availableSlots": 0}


@pytest.mark.parametrize("lost_receipt", [False, True])
def test_platform_model_full_does_not_report_node_exhaustion(rt, tmp_path: Path, lost_receipt):
    item, raw = _item_and_raw()
    inbox = TaskInbox()
    repo = RunRepository()
    client = Mock(spec=PlatformClient)
    client.instance = "agent1"
    client.settings = Settings(_env_file=None, work_dir=tmp_path)
    client.fetch_windows.return_value = (None, [])
    client.fetch_stream.return_value = "rtsp://test/stream"
    inbox.store(item.assignmentId, item.taskVersion, item.taskId, "agent1", item.sha256, raw)
    rt.start_run.side_effect = RuntimeRejected(
        503, "模型 fire 已满（5/3），rtsp://secret@stream", code=CODE
    )
    if lost_receipt:
        client.report.side_effect = OSError("offline")
        reconcile_runs(client, inbox, repo, rt, [item], accepted_leases=_grant(item))
        denied = repo.get(item.assignmentId, item.taskVersion)
        assert denied.actual_state == "FAILED" and not denied.reported_terminal
        client.report.reset_mock(side_effect=True)
        rt.start_run.side_effect = AssertionError("must not retry a denied run")
    reconcile_runs(client, inbox, repo, rt, [item], accepted_leases=_grant(item))
    rt.start_run.assert_called_once()
    client.report.assert_called_once_with(item, "FAILED", CODE, run_id=None)
    failed = repo.get(item.assignmentId, item.taskVersion)
    assert failed.reason_code == CODE and failed.reported_terminal
    assert failed.message.startswith("模型 fire 已满（5/3）") and "secret" not in failed.message
    assert inbox.count_configs() == 0


def test_model_full_local_create_manual_edit_and_recovery(client, admin, rt, settings, tmp_path):
    settings.NODE = Settings(_env_file=None, work_dir=tmp_path)
    rt.start_run.side_effect = REJECTED
    response = client.post(
        reverse("api_local_tasks"),
        data=json.dumps(_minimal_body(start_immediately=True)),
        content_type="application/json",
    )
    assert response.status_code == 201 and response.json()["startError"]["code"] == CODE
    assert response.json()["item"]["reasonCode"] == CODE
    task = LocalTask.objects.get()
    assert task.desired_state == "STOPPED"
    manual = client.post(reverse("api_local_task_start", args=[task.id]))
    assert manual.status_code == 503 and manual.json()["code"] == CODE
    LocalTask.objects.update(desired_state="RUNNING")
    edit = client.put(
        reverse("api_local_task_detail", args=[task.id]),
        data=json.dumps({**_minimal_body(name="改版"), "version": 1}),
        content_type="application/json",
    )
    assert edit.json()["startError"]["code"] == CODE
    reconcile_local_once(settings.NODE, runtime=rt)
    assert client.get(reverse("api_local_tasks")).json()["items"][0]["reasonCode"] == CODE
    RunRepository().initialize_local("next-instance")
    LocalTask.objects.update(desired_state="RUNNING")
    reconcile_local_once(settings.NODE, runtime=rt)
    rec = RunRepository().get(f"local-{task.id}", 2)
    assert rec.actual_state == "FAILED" and rec.reason_code == CODE
    task.refresh_from_db()
    assert task.desired_state == "STOPPED"
    reconcile_local_once(settings.NODE, runtime=rt)
    RunRepository().initialize_local("third-instance")
    reconcile_local_once(settings.NODE, runtime=rt)
    assert rt.start_run.call_count == 4
