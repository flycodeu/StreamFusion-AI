import hashlib
import json
from pathlib import Path
from unittest.mock import Mock

import pytest
from jsonschema import Draft202012Validator

from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Assignment
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.resources import admission
from app.tasks.inbox.repository import TaskInbox
from app.tasks.models import TaskConfig

CONTRACTS = Path(__file__).resolve().parents[3] / "contracts"
EXAMPLE = CONTRACTS / "examples/task-spec-v2.1.example.json"
SCHEMA = Draft202012Validator(
    json.loads((CONTRACTS / "schemas/task-spec-v2.1.schema.json").read_bytes())
)


@pytest.mark.django_db
@pytest.mark.parametrize(
    ("change", "expected", "reason"),
    [
        ("complete", "ACCEPTED", None),
        ("original-resolution", "ACCEPTED", None),
        ("legacy-none", "ACCEPTED", None),
        ("extensions", "ACCEPTED", None),
        ("extensions-invalid", "REJECTED", "INVALID_SPEC"),
        ("missing-confidence", "REJECTED", "INVALID_SPEC"),
        ("missing-hold", "REJECTED", "INVALID_SPEC"),
        ("invalid-cooldown", "REJECTED", "INVALID_SPEC"),
        ("missing-height", "REJECTED", "INVALID_SPEC"),
        ("unsupported", "REJECTED", "UNSUPPORTED_SCENARIO"),
    ],
)
def test_task_inbox(change: str, expected: str, reason: str | None) -> None:
    spec = json.loads(EXAMPLE.read_bytes())
    scene = spec["scenarios"][0]
    if change.startswith("extensions"):
        scene.update(parameterRevision="standard-2")
        scene["params"].update(minHeight=0, reflect=False, category="small")
        if change == "extensions-invalid":
            scene["params"]["minHeight"] = [0]
    elif change == "missing-confidence":
        del scene["params"]["confidence"]
    elif change == "missing-hold":
        del scene["params"]["holdSeconds"]
    elif change == "invalid-cooldown":
        scene["params"]["cooldownSeconds"] = True
    elif change == "missing-height":
        del spec["inferenceResolution"]["height"]
    elif change == "original-resolution":
        spec["inferenceResolution"] = None
    elif change == "legacy-none":
        scene.update(parameterRevision="none-1", params={})
    assert SCHEMA.is_valid(spec) == (reason != "INVALID_SPEC")
    raw = json.dumps(spec, ensure_ascii=False).encode()
    item = Assignment.model_validate(
        {**spec, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw).hexdigest()}
    )
    client = Mock(spec=PlatformClient)
    client.instance = "instance"
    client.settings = Mock()
    client.settings.scenarios = (
        {} if change == "unsupported" else {scene["scenarioCode"]: scene["parameterRevision"]}
    )
    client.request.return_value = raw
    inbox = TaskInbox()
    inbox.initialize(client.instance)
    receive_assignment(client, inbox, item)
    rows = list(TaskConfig.objects.values_list("spec", flat=True))
    if reason is None:
        client.report.assert_called_once_with(item, expected)
        assert rows == [raw.decode("utf-8")]
        receive_assignment(client, inbox, item)
        client.request.assert_called_once()
    else:
        client.report.assert_called_once_with(item, expected, reason)
        assert rows == []


@pytest.mark.django_db
def test_failed_receipt_replays_committed_digest_without_rejection() -> None:
    from unittest.mock import call

    from app.platform.transport.client import ResponseTooLarge

    raw = EXAMPLE.read_bytes()
    spec = json.loads(raw)
    item = Assignment.model_validate(
        {**spec, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw).hexdigest()}
    )
    client = Mock(spec=PlatformClient)
    client.instance = "first"
    client.settings = Mock(scenarios={"helmet_missing": "standard-2"})
    client.request.return_value = raw
    deadline = "2026-12-06T12:00:45Z"
    client.report.side_effect = [
        ResponseTooLarge("bad receipt response"),
        {"leaseExpiresAt": deadline},
    ]
    inbox = TaskInbox()
    inbox.initialize("first")

    with pytest.raises(ResponseTooLarge):
        receive_assignment(client, inbox, item)
    assert inbox.digest(item.assignmentId, item.taskVersion) == item.sha256
    assert receive_assignment(client, inbox, item) == deadline
    assert client.report.call_args_list == [call(item, "ACCEPTED"), call(item, "ACCEPTED")]
    client.request.assert_called_once()

    client.report.side_effect = None
    stopped = item.model_copy(update={"desiredState": "STOPPED"})
    receive_assignment(client, inbox, stopped)
    assert inbox.digest(item.assignmentId, item.taskVersion) is None
    client.report.assert_called_with(stopped, "STOPPED")

    client.request.side_effect = ResponseTooLarge("bad spec")
    receive_assignment(client, inbox, item)
    client.report.assert_called_with(item, "REJECTED", "INVALID_SPEC")


def test_task_settings_accepts_v22_platform_and_rejects_local_origin_mismatch() -> None:
    from app.platform.task_sync.models import TaskSettings

    v22_raw = (CONTRACTS / "examples/task-spec-v2.2.example.json").read_bytes()
    parsed = TaskSettings.model_validate_json(v22_raw)
    assert parsed.schemaVersion == "2.2"
    assert parsed.sourceOrigin == "PLATFORM"

    v22_local_raw = (CONTRACTS / "examples/task-spec-v2.2-local.example.json").read_bytes()
    with pytest.raises(ValueError):
        TaskSettings.model_validate_json(v22_local_raw)


@pytest.mark.django_db
def test_hard_admission_gate_rejects_on_soft_cap_and_low_vram(tmp_path: Path, monkeypatch) -> None:
    from app.config.settings import Settings
    from app.nodes import runtime as runtime_mod
    from app.platform.task_sync import assignments as assignments_mod

    raw = EXAMPLE.read_bytes()
    spec = json.loads(raw)
    item1 = Assignment.model_validate(
        {**spec, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw).hexdigest()}
    )
    spec2 = {**spec, "assignmentId": "9002", "taskId": "1002"}
    raw2 = json.dumps(spec2, ensure_ascii=False).encode()
    item2 = Assignment.model_validate(
        {**spec2, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw2).hexdigest()}
    )

    monkeypatch.setattr(assignments_mod.sampler, "latest_snapshot", lambda: {})
    client = Mock(spec=PlatformClient)
    client.instance = "inst-cap"
    client.settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-2"},
        max_tasks=1,
    )
    client.request.side_effect = [raw, raw2]
    inbox = TaskInbox()
    inbox.initialize(client.instance)

    receive_assignment(client, inbox, item1)
    client.report.assert_called_with(item1, "ACCEPTED")
    receive_assignment(client, inbox, item2)
    client.report.assert_called_with(item2, "REJECTED", "CAPACITY_EXCEEDED")

    # Insufficient GPU VRAM triggers INSUFFICIENT_VRAM even when max_tasks allows more tasks.
    monkeypatch.setattr(
        assignments_mod.sampler,
        "latest_snapshot",
        lambda: {
            "cpuPercent": 20.0,
            "logical": 8,
            "memoryUsedMiB": 4096,
            "memoryTotalMiB": 16384,
            "memoryPercent": 25.0,
            "gpuSummary": {
                "count": 1,
                "primaryName": "RTX 4090",
                "gpuPercent": 50.0,
                "usedMiB": 23800,
                "totalMiB": 24576,
                "vramPercent": 96.8,
                "maxTempC": 68.0,
            },
        },
    )
    client.settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-2"},
        max_tasks=10,
        min_free_vram_mb=2048,
    )
    client.request.side_effect = [raw2]
    receive_assignment(client, inbox, item2)
    client.report.assert_called_with(item2, "REJECTED", "INSUFFICIENT_VRAM")

    # Capability snapshot reflects telemetry & SATURATED admission status.
    monkeypatch.setattr(
        runtime_mod.sampler,
        "latest_snapshot",
        assignments_mod.sampler.latest_snapshot,
    )
    monkeypatch.setattr(
        runtime_mod,
        "_request",
        lambda _s, path: (
            b'{"models":[],"runningTasks":1,"mode":"worker"}'
            if path == "/capabilities"
            else b'{"mode":"worker"}'
        ),
    )
    _, cap = runtime_mod.collect(client.settings)
    assert cap["runtimeState"] == "ONLINE"
    assert cap["runtimeMode"] == "worker"
    assert cap["admissionStatus"] == "SATURATED"
    assert cap["maxTasks"] == 10
    assert isinstance(cap["resources"], dict)
    assert cap["resources"]["gpuName"] == "RTX 4090"
    assert str(cap["sampledAt"]).endswith("Z")

    # Verify emitted snapshot strictly satisfies contracts/schemas/node-capability.schema.json.
    import jsonschema

    schema_path = (
        Path(__file__).resolve().parents[3]
        / "contracts"
        / "schemas"
        / "node-capability.schema.json"
    )
    schema = json.loads(schema_path.read_text(encoding="utf-8"))
    jsonschema.validate(instance=cap, schema=schema)


@pytest.mark.django_db
def test_inplace_version_update_stopped_bypass_and_resource_edge_cases(
    tmp_path: Path, monkeypatch
) -> None:
    from app.config.settings import Settings
    from app.platform.task_sync import assignments as assignments_mod

    raw = EXAMPLE.read_bytes()
    spec = json.loads(raw)
    item_v1 = Assignment.model_validate(
        {**spec, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw).hexdigest()}
    )
    spec_v2 = {**spec, "taskVersion": spec["taskVersion"] + 1}
    raw_v2 = json.dumps(spec_v2, ensure_ascii=False).encode()
    item_v2 = Assignment.model_validate(
        {**spec_v2, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw_v2).hexdigest()}
    )

    monkeypatch.setattr(assignments_mod.sampler, "latest_snapshot", lambda: {})
    client = Mock(spec=PlatformClient)
    client.instance = "inst-upd"
    client.settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-2"},
        max_tasks=1,
    )
    inbox = TaskInbox()
    inbox.initialize(client.instance)
    client.request.side_effect = [raw, raw_v2]

    receive_assignment(client, inbox, item_v1)
    client.report.assert_called_with(item_v1, "ACCEPTED")
    # In-place update for same assignmentId succeeds even at max_tasks=1 and keeps distinct count=1.
    receive_assignment(client, inbox, item_v2)
    client.report.assert_called_with(item_v2, "ACCEPTED")
    assert inbox.count_configs() == 1

    # STOPPED bypasses capacity gates even under extreme host saturation.
    monkeypatch.setattr(
        assignments_mod.sampler,
        "latest_snapshot",
        lambda: {
            "cpuPercent": 99.5,
            "memoryUsedMiB": 16200,
            "memoryTotalMiB": 16384,
            "memoryPercent": 98.9,
        },
    )
    stop_v2 = item_v2.model_copy(update={"desiredState": "STOPPED", "state": "REVOKING"})
    receive_assignment(client, inbox, stop_v2)
    client.report.assert_called_with(stop_v2, "STOPPED")

    # Non-finite NaN/Inf values are sanitized cleanly rather than crashing or emitting invalid JSON.
    res_nan = admission.extract_resources(
        {
            "cpuPercent": float("nan"),
            "memoryUsedMiB": float("inf"),
            "memoryTotalMiB": 16384,
            "gpuSummary": {"count": 0, "gpuPercent": float("-inf")},
        }
    )
    assert res_nan is not None
    assert res_nan["cpuPercent"] is None
    assert res_nan["memoryUsedMiB"] is None
    assert res_nan["memoryTotalMiB"] == 16384
    assert res_nan["gpuCount"] == 0

    # Mixed NVIDIA + Linux DRM host: gpuSummary lacks VRAM, extract_resources falls back to gpus[].
    mixed_sample = {
        "cpuPercent": 20.0,
        "memoryUsedMiB": 4096,
        "memoryTotalMiB": 16384,
        "gpuSummary": {
            "count": 2,
            "primaryName": "RTX 4090",
            "gpuPercent": 40.0,
            "usedMiB": None,
            "totalMiB": None,
            "vramPercent": None,
            "maxTempC": 60.0,
        },
        "gpus": [
            {"name": "RTX 4090", "usedMiB": 23500, "totalMiB": 24576},
            {"name": "ASPEED AST", "usedMiB": None, "totalMiB": None},
        ],
    }
    mixed_res = admission.extract_resources(mixed_sample)
    assert mixed_res is not None
    assert mixed_res["vramUsedMiB"] == 23500
    assert mixed_res["vramTotalMiB"] == 24576
    assert admission.max_single_gpu_free_vram_mib(mixed_sample) == 1076

    # Multi-GPU check uses best single-GPU free VRAM rather than summed free VRAM across GPUs.
    multi_gpu_sample = {
        "gpus": [
            {"name": "GPU0", "usedMiB": 11264, "totalMiB": 12288},  # 1024 MiB free
            {"name": "GPU1", "usedMiB": 11264, "totalMiB": 12288},  # 1024 MiB free
        ],
        "gpuSummary": {"count": 2, "usedMiB": 22528, "totalMiB": 24576},
    }
    assert admission.max_single_gpu_free_vram_mib(multi_gpu_sample) == 1024

    # Memory and CPU watermarks reject net-new assignment with CAPACITY_EXCEEDED.
    spec_new = {**spec, "assignmentId": "9099", "taskId": "1099"}
    raw_new = json.dumps(spec_new, ensure_ascii=False).encode()
    item_new = Assignment.model_validate(
        {**spec_new, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw_new).hexdigest()}
    )
    client.settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-2"},
        max_tasks=10,
        min_free_mem_mb=512,
        max_cpu_percent=90.0,
    )
    client.request.side_effect = [raw_new]
    receive_assignment(client, inbox, item_new)
    client.report.assert_called_with(item_new, "REJECTED", "CAPACITY_EXCEEDED")


def test_rejected_request_includes_endpoint_and_code(tmp_path: Path) -> None:
    from app.config.settings import Settings

    exc = RejectedRequest(409, "/nodes/register", "CONFLICT")
    assert "/nodes/register" in str(exc)
    assert "CONFLICT" in str(exc)

    settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-2"},
    )
    client = PlatformClient(settings)
    seen: list[tuple[str, str, bytes | None]] = []

    class _FakeResponse:
        status = 200

        def read(self, _n: int) -> bytes:
            return b""

        def __enter__(self) -> "_FakeResponse":
            return self

        def __exit__(self, *_args: object) -> None:
            return None

    class _FakeConn:
        def request(self, method: str, path: str, body: bytes | None, _headers: object) -> None:
            seen.append((method, path, body))

        def getresponse(self) -> _FakeResponse:
            return _FakeResponse()

        def close(self) -> None:
            return None

    client._make_connection = lambda *, timeout: _FakeConn()  # type: ignore[assignment,method-assign]
    client.offline()
    assert seen == [("POST", "/internal/algo/v1/nodes/offline", b"{}")]


def test_register_payload_declares_task_spec_2_2_only(tmp_path: Path) -> None:
    from app.config.settings import Settings

    settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-02",
        platform_token="x" * 32,
        scenarios={"fire_detect": "standard-2"},
    )
    client = PlatformClient(settings)
    sent: list[dict[str, object]] = []
    client.request = lambda _path, body=None: (sent.append(body), b"{}")[1]  # type: ignore[arg-type,method-assign]
    client.register()
    assert sent[0]["taskSpecVersions"] == ["2.2"]
