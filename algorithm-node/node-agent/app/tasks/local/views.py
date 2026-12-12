"""HTTP API views for node-local tasks (/node/api/local-tasks/*)."""

from __future__ import annotations

import json
import logging
from typing import Any

from django.conf import settings
from django.http import HttpRequest, HttpResponseBase
from django.utils import timezone
from django.views.decorators.http import require_GET, require_http_methods, require_POST

from app.console.api import (
    json_response,
    parse_json_body,
    require_node_admin,
    require_node_auth,
)
from app.core.enums import DesiredState, ErrorCode, RunPhase, RunState
from app.core.errors import (
    BadRequestError,
    ConflictError,
    NodeApiError,
    NotFoundError,
    ServiceUnavailableError,
)
from app.nodes.runtime import scenario_tracking
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.capacity import node_capacity
from app.tasks.local.crypto import classify_source, decrypt_source, encrypt_source, mask_source
from app.tasks.local.models import LocalTask
from app.tasks.local.spec import (
    SpecValidationError,
    build_runtime_spec,
    validate_and_normalize_config,
    validate_frame_sampling,
)
from app.tasks.local.supervisor import CapacityExceededError, start_local_task, stop_local_task
from app.tasks.local.upload import (
    build_range_video_response,
    delete_uploaded_video_if_unreferenced,
    resolve_local_video_file,
    resolve_uploaded_video,
    save_uploaded_video,
)
from app.tasks.runs.repository import RunRecord, RunRepository

LOG = logging.getLogger("streamfusion.local_tasks.api")
AUDIT = logging.getLogger("streamfusion.audit")


def _get_task_or_404(task_id: int) -> LocalTask:
    task = LocalTask.objects.filter(id=task_id).first()
    if task is None:
        raise NotFoundError("本地任务不存在")
    return task


def _parse_task_payload(
    request: HttpRequest, *, require_source: bool
) -> tuple[str, str, dict[str, Any], bool, int | None]:
    try:
        body = parse_json_body(request, max_bytes=131072)
    except ValueError as exc:
        raise BadRequestError(str(exc), code=ErrorCode.INVALID_LOCAL_TASK) from None
    name = str(body.get("name") or "").strip()
    if not (1 <= len(name) <= 128):
        raise SpecValidationError("任务名称长度需在 1～128 字符之间")
    raw_url = str(body.get("sourceUrl") or "").strip()
    if require_source:
        if not raw_url or len(raw_url) > 2048:
            raise SpecValidationError("请填写有效的视频源地址（1～2048 字符）")
    elif raw_url and len(raw_url) > 2048:
        raise SpecValidationError("视频源地址长度不能超过 2048 字符")
    config = validate_and_normalize_config(body.get("config"))
    validate_frame_sampling(config)
    version = body.get("version")
    if not require_source and (type(version) is not int or version < 1):
        raise BadRequestError("请提供任务配置版本", code=ErrorCode.INVALID_LOCAL_TASK)
    return (
        name,
        raw_url,
        config,
        bool(body.get("startImmediately", False)),
        None if require_source else version,
    )


def _scenario_summary(config: dict[str, Any]) -> str:
    names: list[str] = []
    for item in config.get("scenarios", []):
        if isinstance(item, dict):
            code = str(item.get("scenarioCode") or "")
            model = str(item.get("modelCode") or "")
            if code:
                names.append(f"{code} ({model})" if model else code)
    return ", ".join(names) if names else "—"


def _serialize_task(
    task: LocalTask,
    run: RunRecord | None,
    *,
    include_config: bool = False,
) -> dict[str, Any]:
    raw_config = json.loads(task.config_json)
    config = validate_and_normalize_config(raw_config)
    anchor = task.updated_at or task.created_at
    spec, digest = build_runtime_spec(
        task.id,
        task.name,
        int(task.version),
        task.source_display,
        config,
        source_type=task.source_type,
        schedule_anchor=anchor,
    )
    actual_state = (
        run.actual_state
        if run
        else (
            RunState.STOPPED.value
            if task.desired_state == DesiredState.STOPPED
            else RunState.PENDING_START.value
        )
    )
    phase = (
        run.phase
        if run
        else (
            RunPhase.STOPPED.value
            if task.desired_state == DesiredState.STOPPED
            else RunPhase.PENDING_START.value
        )
    )
    data: dict[str, Any] = {
        "id": task.id,
        "taskId": f"local-{task.id}",
        "name": task.name,
        "sourceType": task.source_type,
        "sourceDisplay": task.source_display,
        "videoUrl": f"/node/api/local-tasks/{task.id}/video/"
        if task.source_type == "FILE"
        else None,
        "version": int(task.version),
        "desiredState": task.desired_state,
        "actualState": actual_state,
        "phase": phase,
        "runId": run.run_id if run and run.run_id else None,
        "workerPid": run.worker_pid if run else None,
        "reasonCode": run.reason_code if run else None,
        "message": run.message if run else None,
        "previewMode": str(config["preview"]["annotatedMode"]),
        "previewRawEnabled": bool(config["preview"]["rawEnabled"]),
        "scenario": _scenario_summary(config),
        "digest": digest,
        "digestShort": digest[:12],
        "specJson": json.dumps(spec, ensure_ascii=False, indent=2),
        "updatedAt": task.updated_at.isoformat() if task.updated_at else None,
    }
    if include_config:
        data["config"] = config
    return data


def _capacity_summary(rt: RuntimeClient) -> dict[str, Any]:
    try:
        caps = rt.capabilities()
        return {
            "runtimeOnline": True,
            "runningTasks": caps.get("runningTasks", 0),
            **node_capacity(caps, settings.NODE.max_tasks),
        }
    except RuntimeUnavailable:
        return {
            "runtimeOnline": False,
            "runningTasks": None,
            "maxTasks": None,
            "availableSlots": None,
        }


@require_GET
@require_node_auth
def catalog_api(request: HttpRequest) -> HttpResponseBase:
    rt = RuntimeClient(settings.NODE)
    try:
        caps = rt.capabilities()
    except RuntimeUnavailable:
        return json_response(
            {
                "runtimeOnline": False,
                "models": [],
                "scenarios": [],
                "runningTasks": None,
                "maxTasks": None,
                "availableSlots": None,
            }
        )
    raw_models = caps.get("models")
    models = raw_models if isinstance(raw_models, list) else []
    raw_revisions = caps.get("scenarioRevisions")
    revisions = raw_revisions if isinstance(raw_revisions, dict) else {}
    scenarios = sorted(
        {
            *(str(k) for k in revisions),
            *(str(sc) for m in models if isinstance(m, dict) for sc in (m.get("scenarios") or [])),
        }
    )
    return json_response(
        {
            "runtimeOnline": True,
            "models": models,
            "scenarios": scenarios,
            "scenarioTracking": scenario_tracking(caps.get("scenarioTracking"), scenarios),
            "runningTasks": caps.get("runningTasks", 0),
            **node_capacity(caps, settings.NODE.max_tasks),
        }
    )


@require_POST
@require_node_admin
def probe_api(request: HttpRequest) -> HttpResponseBase:
    try:
        body = parse_json_body(request, max_bytes=16384)
    except ValueError as exc:
        raise BadRequestError(str(exc)) from None

    raw_url = str(body.get("sourceUrl") or "").strip()
    if not raw_url and body.get("taskId") is not None:
        try:
            task_id = int(body["taskId"])
        except (TypeError, ValueError):
            raise BadRequestError("无效的任务 ID") from None
        task = _get_task_or_404(task_id)
        try:
            raw_url = decrypt_source(settings.NODE, task.source_encrypted)
        except ValueError as exc:
            raise NodeApiError(ErrorCode.SOURCE_DECRYPT_FAILED, str(exc), status=500) from None

    if not raw_url:
        raise BadRequestError("请填写 RTSP 地址或本地视频文件路径")

    rt = RuntimeClient(settings.NODE)
    try:
        result = rt.probe_source(raw_url, timeout_seconds=5.0)
        return json_response(result)
    except RuntimeRejected as exc:
        status_code = 400 if exc.status == 400 else 502
        msg = (
            "视频源地址无效或文件不存在"
            if exc.status == 400
            else "无法连接或解码视频源，请检查地址与网络连通性"
        )
        raise NodeApiError(ErrorCode.PROBE_FAILED, msg, status=status_code) from None
    except RuntimeUnavailable:
        raise ServiceUnavailableError("Runtime 服务未连接，无法探测视频源") from None
    finally:
        raw_url = ""


@require_POST
@require_node_admin
def upload_video_api(request: HttpRequest) -> HttpResponseBase:
    uploaded = request.FILES.get("file")
    if uploaded is None:
        raise BadRequestError("请选择要上传的视频文件。")
    try:
        dest, safe_name, written = save_uploaded_video(settings.NODE, uploaded)
    except ValueError as exc:
        raise BadRequestError(str(exc), code=ErrorCode.INVALID_VIDEO_UPLOAD) from None

    rt = RuntimeClient(settings.NODE)
    probe: dict[str, Any] | None = None
    probe_warning: str | None = None
    try:
        probe = rt.probe_source(str(dest), timeout_seconds=8.0)
    except RuntimeRejected:
        dest.unlink(missing_ok=True)
        raise BadRequestError(
            "上传文件无法解码为有效视频，请确认格式或编码正确。",
            code=ErrorCode.INVALID_VIDEO_FILE,
        ) from None
    except RuntimeUnavailable:
        probe_warning = "视频已上传，但 Runtime 服务未连接，暂无法抓取参考帧。"

    AUDIT.info(
        "action=local_task.upload_video actor=%s bytes=%d ext=%s",
        request.user.username,
        written,
        dest.suffix,
    )
    return json_response(
        {
            "filePath": str(dest),
            "fileName": safe_name,
            "sizeBytes": written,
            "videoToken": dest.name,
            "videoUrl": f"/node/api/local-tasks/media/{dest.name}/",
            "probe": probe,
            "probeWarning": probe_warning,
        },
        status=201,
    )


@require_GET
@require_node_auth
def local_media_stream_api(request: HttpRequest, file_token: str) -> HttpResponseBase:
    target = resolve_uploaded_video(settings.NODE, file_token)
    if target is None:
        raise NotFoundError("上传的视频文件不存在或已清理。")
    return build_range_video_response(request, target)


@require_GET
@require_node_auth
def local_task_video_api(request: HttpRequest, task_id: int) -> HttpResponseBase:
    task = _get_task_or_404(task_id)
    if task.source_type != "FILE":
        raise BadRequestError("仅本地视频文件任务支持在线播放。", code=ErrorCode.VIDEO_NOT_FILE)
    try:
        raw_path = decrypt_source(settings.NODE, task.source_encrypted)
    except ValueError as exc:
        raise NodeApiError(ErrorCode.SOURCE_DECRYPT_FAILED, str(exc), status=500) from None
    target = resolve_local_video_file(raw_path)
    raw_path = ""
    if target is None:
        raise NotFoundError("视频文件不存在或扩展名不受支持。")
    return build_range_video_response(request, target)


@require_http_methods(["GET", "POST"])
def local_tasks_api(request: HttpRequest) -> HttpResponseBase:
    if request.method == "GET":
        return _list_local_tasks(request)
    return _create_local_task(request)


@require_node_auth
def _list_local_tasks(request: HttpRequest) -> HttpResponseBase:
    tasks = list(LocalTask.objects.order_by("-updated_at", "-id"))
    run_map = RunRepository().list_by_key()
    items = [_serialize_task(t, run_map.get((f"local-{t.id}", int(t.version)))) for t in tasks]
    rt = RuntimeClient(settings.NODE)
    return json_response(
        {
            "items": items,
            "total": len(items),
            "capacity": _capacity_summary(rt),
        }
    )


@require_node_admin
def _create_local_task(request: HttpRequest) -> HttpResponseBase:
    name, raw_url, config, start_now, _ = _parse_task_payload(request, require_source=True)

    encrypted = encrypt_source(settings.NODE, raw_url)
    display = mask_source(raw_url)
    src_type = classify_source(raw_url)
    raw_url = ""

    task = LocalTask.objects.create(
        name=name,
        source_type=src_type,
        source_display=display,
        source_encrypted=encrypted,
        version=1,
        desired_state=(DesiredState.RUNNING.value if start_now else DesiredState.STOPPED.value),
        config_json=json.dumps(config, ensure_ascii=False),
    )
    AUDIT.info("action=local_task.create actor=%s taskId=local-%d", request.user.username, task.id)

    run_rec: RunRecord | None = None
    start_error: dict[str, str] | None = None
    if start_now:
        try:
            run_rec = start_local_task(settings.NODE, task)
        except CapacityExceededError as exc:
            LocalTask.objects.filter(id=task.id).update(desired_state=DesiredState.STOPPED.value)
            task.desired_state = DesiredState.STOPPED.value
            run_rec = exc.record
            start_error = {"code": exc.code, "message": str(exc)}
        except RuntimeUnavailable:
            LocalTask.objects.filter(id=task.id).update(desired_state=DesiredState.STOPPED.value)
            task.desired_state = DesiredState.STOPPED.value
            start_error = {
                "code": ErrorCode.RUNTIME_UNAVAILABLE.value,
                "message": "任务已保存，但 Runtime 服务未连接，请启动后重试",
            }

    payload: dict[str, Any] = {"item": _serialize_task(task, run_rec, include_config=True)}
    if start_error is not None:
        payload["startError"] = start_error
    return json_response(payload, status=201)


@require_http_methods(["GET", "PUT", "DELETE"])
def local_task_detail_api(request: HttpRequest, task_id: int) -> HttpResponseBase:
    if request.method == "GET":
        return _get_local_task(request, task_id)
    if request.method == "PUT":
        return _update_local_task(request, task_id)
    return _delete_local_task(request, task_id)


@require_node_auth
def _get_local_task(request: HttpRequest, task_id: int) -> HttpResponseBase:
    task = _get_task_or_404(task_id)
    run = RunRepository().get(f"local-{task.id}", int(task.version))
    return json_response({"item": _serialize_task(task, run, include_config=True)})


@require_node_admin
def _update_local_task(request: HttpRequest, task_id: int) -> HttpResponseBase:
    task = _get_task_or_404(task_id)
    name, raw_url, config, _, version = _parse_task_payload(request, require_source=False)
    if task.version != version:
        raise ConflictError("任务配置已变更，请刷新后编辑")

    previous_source: str | None = None
    if raw_url:
        try:
            previous_source = decrypt_source(settings.NODE, task.source_encrypted)
        except ValueError:
            pass  # An explicit replacement can repair an unreadable source.
    source_changed = bool(raw_url and raw_url != previous_source)
    config_json = json.dumps(config, ensure_ascii=False, sort_keys=True)
    if name == task.name and not source_changed:
        try:
            previous_config = validate_and_normalize_config(json.loads(task.config_json))
        except ValueError:
            previous_config = None
        if json.dumps(previous_config, ensure_ascii=False, sort_keys=True) == config_json:
            run = RunRepository().get(f"local-{task.id}", int(task.version))
            return json_response({"item": _serialize_task(task, run, include_config=True)})

    old_file_source = previous_source if source_changed and task.source_type == "FILE" else None
    if source_changed:
        task.source_encrypted = encrypt_source(settings.NODE, raw_url)
        task.source_display = mask_source(raw_url)
        task.source_type = classify_source(raw_url)
    raw_url = ""
    previous_source = None
    task.name = name
    task.version = int(task.version) + 1
    task.config_json = config_json
    task.updated_at = timezone.now()
    if not LocalTask.objects.filter(id=task.id, version=version).update(
        name=task.name,
        source_type=task.source_type,
        source_display=task.source_display,
        source_encrypted=task.source_encrypted,
        version=task.version,
        config_json=task.config_json,
        updated_at=task.updated_at,
    ):
        raise ConflictError("任务配置已变更，请刷新后编辑")
    task.refresh_from_db(fields=["desired_state"])
    if old_file_source:
        delete_uploaded_video_if_unreferenced(settings.NODE, old_file_source)
        old_file_source = None
    AUDIT.info(
        "action=local_task.update actor=%s taskId=local-%d version=%d",
        request.user.username,
        task.id,
        task.version,
    )

    run_rec: RunRecord | None = None
    start_error: dict[str, str] | None = None
    if task.desired_state == DesiredState.RUNNING:
        try:
            run_rec = start_local_task(settings.NODE, task)
        except CapacityExceededError as exc:
            LocalTask.objects.filter(id=task.id, version=task.version).update(
                desired_state=DesiredState.STOPPED.value
            )
            task.desired_state = DesiredState.STOPPED.value
            run_rec = exc.record
            start_error = {"code": exc.code, "message": str(exc)}
        except RuntimeUnavailable:
            start_error = {
                "code": ErrorCode.RUNTIME_UNAVAILABLE.value,
                "message": "配置已更新，但 Runtime 服务暂不可达，将在连接恢复后自动应用",
            }
    payload: dict[str, Any] = {"item": _serialize_task(task, run_rec, include_config=True)}
    if start_error is not None:
        payload["startError"] = start_error
    return json_response(payload)


@require_node_admin
def _delete_local_task(request: HttpRequest, task_id: int) -> HttpResponseBase:
    task = _get_task_or_404(task_id)
    try:
        stop_local_task(settings.NODE, task.id, strict=True)
    except RuntimeUnavailable:
        raise ServiceUnavailableError(
            "Runtime 服务暂不可达，无法确认运行中 Worker 已退出，请恢复后重试删除"
        ) from None
    old_file_source: str | None = None
    if task.source_type == "FILE":
        try:
            old_file_source = decrypt_source(settings.NODE, task.source_encrypted)
        except ValueError:
            old_file_source = None
    task.delete()
    if old_file_source:
        delete_uploaded_video_if_unreferenced(settings.NODE, old_file_source)
        old_file_source = None
    AUDIT.info("action=local_task.delete actor=%s taskId=local-%d", request.user.username, task_id)
    return json_response({"deleted": True, "id": task_id})


@require_POST
@require_node_admin
def local_task_start_api(request: HttpRequest, task_id: int) -> HttpResponseBase:
    task = _get_task_or_404(task_id)

    task.desired_state = DesiredState.RUNNING.value
    task.save(update_fields=["desired_state", "updated_at"])
    try:
        run_rec = start_local_task(settings.NODE, task)
    except CapacityExceededError:
        LocalTask.objects.filter(id=task.id).update(desired_state=DesiredState.STOPPED.value)
        raise
    except RuntimeUnavailable:
        LocalTask.objects.filter(id=task.id).update(desired_state=DesiredState.STOPPED.value)
        raise ServiceUnavailableError("Runtime 服务未连接，请先启动算法运行时") from None

    AUDIT.info("action=local_task.start actor=%s taskId=local-%d", request.user.username, task.id)
    return json_response({"item": _serialize_task(task, run_rec, include_config=True)})


@require_POST
@require_node_admin
def local_task_stop_api(request: HttpRequest, task_id: int) -> HttpResponseBase:
    task = _get_task_or_404(task_id)
    task.desired_state = DesiredState.STOPPED.value
    task.save(update_fields=["desired_state", "updated_at"])
    try:
        stop_local_task(settings.NODE, task.id, strict=True)
    except RuntimeUnavailable:
        raise ServiceUnavailableError(
            "任务已设为停止，但 Runtime 服务暂不可达，无法确认 Worker 已退出；恢复后将自动停止"
        ) from None
    AUDIT.info("action=local_task.stop actor=%s taskId=local-%d", request.user.username, task.id)
    return json_response({"item": _serialize_task(task, None, include_config=True)})
