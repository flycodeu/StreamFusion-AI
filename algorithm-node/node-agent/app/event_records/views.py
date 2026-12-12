"""HTTP API views for node event records and dual-image preview (/node/api/events/*)."""

from __future__ import annotations

import json
import logging
import math
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from uuid import UUID

from django.conf import settings
from django.db.backends.base.base import BaseDatabaseWrapper
from django.db.models import BooleanField, Case, CharField, Exists, Func, OuterRef, Q, Value, When
from django.db.models.functions import Cast, Concat
from django.db.models.sql.compiler import SQLCompiler
from django.http import HttpRequest, HttpResponse, HttpResponseBase
from django.views.decorators.http import require_GET, require_POST

from app.archive.uploader import client_from_settings, process_pending_images
from app.config.settings import Settings
from app.console.api import json_response, require_node_admin, require_node_auth
from app.core.enums import ErrorCode, EventSourceType, ImageKind, ImageStorageState
from app.core.errors import BadGatewayError, ConflictError, ForbiddenError, NotFoundError
from app.event_records.models import NodeEventImage, NodeEventRecord
from app.storage.seaweedfs import SeaweedFsClient, StorageError
from app.tasks.local.models import LocalTask
from app.tasks.models import TaskHistoryRecord

AUDIT = logging.getLogger("streamfusion.audit")
_VALID_SOURCES = frozenset({"ALL", "LOCAL", "PLATFORM"})


def _parse_int(raw: str | None, default: int, *, lo: int, hi: int) -> int:
    if not raw:
        return default
    try:
        val = int(raw)
    except ValueError:
        return default
    return max(lo, min(hi, val))


def _format_dt(dt: datetime, tz_offset: str) -> str:
    tz = datetime.strptime(tz_offset, "%z").tzinfo or UTC
    aware = dt.replace(tzinfo=UTC) if dt.tzinfo is None else dt
    return aware.astimezone(tz).strftime("%Y-%m-%d %H:%M:%S")


def _safe_staging_path(node_cfg: Settings, raw_path: str) -> Path | None:
    if not raw_path:
        return None
    candidate = Path(raw_path)
    if candidate.is_symlink():
        return None
    try:
        resolved = candidate.resolve()
    except OSError:
        return None
    if resolved.is_symlink():
        return None
    allowed_root = (node_cfg.work_dir / "agent-evidence-staging").resolve()
    if not resolved.is_relative_to(allowed_root):
        return None
    return resolved if resolved.is_file() else None


def _serialize_image(
    img: NodeEventImage | None,
    node_cfg: Settings,
    *,
    can_view: bool,
) -> dict[str, Any] | None:
    if img is None:
        return None
    has_staged = (
        img.storage_state in {ImageStorageState.STAGED, ImageStorageState.FAILED}
        and _safe_staging_path(node_cfg, img.staging_path) is not None
    )
    available = img.storage_state == ImageStorageState.VERIFIED or has_staged
    return {
        "imageId": img.image_id,
        "kind": img.kind,
        "storageState": img.storage_state,
        "sizeBytes": int(img.size_bytes),
        "available": available,
        "url": f"/node/api/events/images/{img.image_id}/" if (available and can_view) else None,
        "lastError": img.last_error,
    }


@dataclass(frozen=True, slots=True)
class _TaskDisplayMeta:
    task_name: str | None = None
    device_name: str | None = None
    camera_name: str | None = None


def _clean_label(value: object) -> str | None:
    if isinstance(value, str):
        cleaned = value.strip()
        if cleaned:
            return cleaned
    return None


def _parse_spec_display_meta(raw_spec: object) -> _TaskDisplayMeta:
    if not isinstance(raw_spec, str) or not raw_spec.strip():
        return _TaskDisplayMeta()
    try:
        parsed = json.loads(raw_spec)
    except ValueError:
        return _TaskDisplayMeta()
    if not isinstance(parsed, dict):
        return _TaskDisplayMeta()
    camera = parsed.get("camera")
    cam_dict = camera if isinstance(camera, dict) else {}
    return _TaskDisplayMeta(
        task_name=_clean_label(parsed.get("taskName")),
        device_name=_clean_label(cam_dict.get("deviceName")),
        camera_name=_clean_label(cam_dict.get("cameraName")),
    )


def _resolve_local_task_names(records: list[NodeEventRecord]) -> dict[str, str]:
    ids: list[int] = []
    for rec in records:
        if rec.assignment_id.startswith("local-"):
            suffix = rec.assignment_id[6:]
            if suffix.isdigit():
                ids.append(int(suffix))
    if not ids:
        return {}
    rows = LocalTask.objects.filter(id__in=ids).values_list("id", "name")
    return {f"local-{tid}": str(name) for tid, name in rows}


def _resolve_platform_task_meta(
    records: list[NodeEventRecord],
) -> dict[tuple[str, str, int], _TaskDisplayMeta]:
    keys = {
        (rec.origin_key, rec.assignment_id, rec.task_version)
        for rec in records
        if rec.source_type == EventSourceType.PLATFORM and rec.origin_key
    }
    if not keys:
        return {}
    criteria = Q()
    for source, assignment, version in keys:
        criteria |= Q(source=source, assignment_id=assignment, version=version)
    rows = TaskHistoryRecord.objects.filter(criteria).values_list(
        "source", "assignment_id", "version", "spec"
    )
    return {(src, aid, ver): _parse_spec_display_meta(spec) for src, aid, ver, spec in rows}


class _JsonText(Func):
    function = "JSON_EXTRACT"
    output_field = CharField()

    def as_mysql(
        self, compiler: SQLCompiler, connection: BaseDatabaseWrapper, **extra_context: Any
    ) -> tuple[str, Any]:
        return super().as_sql(
            compiler,
            connection,
            template="JSON_UNQUOTE(JSON_EXTRACT(%(expressions)s))",
            **extra_context,
        )


def _task_matches(query: str) -> Q:
    local = (
        LocalTask.objects.filter(name__icontains=query)
        .alias(event_assignment=Concat(Value("local-"), Cast("id", CharField())))
        .filter(event_assignment=OuterRef("assignment_id"))
    )
    spec = Case(When(Func("spec", function="JSON_VALID", output_field=BooleanField()), then="spec"))
    history = (
        TaskHistoryRecord.objects.filter(
            source=OuterRef("origin_key"),
            assignment_id=OuterRef("assignment_id"),
            version=OuterRef("task_version"),
        )
        .alias(task_name=_JsonText(spec, Value("$.taskName")))
        .filter(Q(task_name__icontains=query) | Q(task_id__icontains=query))
    )
    return (
        Q(assignment_id__icontains=query)
        | Q(Exists(local), source_type=EventSourceType.LOCAL)
        | Q(Exists(history), source_type=EventSourceType.PLATFORM)
    )


@require_GET
@require_node_auth
def events_api(request: HttpRequest) -> HttpResponseBase:
    source = (request.GET.get("source") or "ALL").strip().upper()
    if source not in _VALID_SOURCES:
        source = "ALL"
    scenario = (request.GET.get("scenario") or "").strip()[:64]
    task_query = (request.GET.get("taskId") or "").strip()[:64]
    page_size = _parse_int(request.GET.get("pageSize"), 20, lo=10, hi=100)

    qs = NodeEventRecord.objects.prefetch_related("images").order_by("-observed_at", "-event_id")
    if source != "ALL":
        qs = qs.filter(source_type=source)
    if scenario:
        qs = qs.filter(scenario_code=scenario)
    if task_query:
        qs = qs.filter(_task_matches(task_query))

    total = qs.count()
    total_pages = max(1, math.ceil(total / page_size))
    page = _parse_int(request.GET.get("page"), 1, lo=1, hi=total_pages)
    offset = (page - 1) * page_size
    records = list(qs[offset : offset + page_size])

    local_names = _resolve_local_task_names(records)
    platform_meta = _resolve_platform_task_meta(records)
    can_view_raw = bool(request.user.is_superuser)
    node_cfg: Settings = settings.NODE
    tz_offset = node_cfg.log_timezone

    items: list[dict[str, Any]] = []
    for rec in records:
        by_kind = {img.kind: img for img in rec.images.all()}
        device_name: str | None = None
        camera_name: str | None = None
        if rec.source_type == EventSourceType.LOCAL:
            task_name = local_names.get(rec.assignment_id) or rec.assignment_id
        else:
            meta = platform_meta.get((rec.origin_key, rec.assignment_id, rec.task_version))
            if meta is not None:
                device_name = meta.device_name
                camera_name = meta.camera_name
                task_name = (
                    meta.task_name
                    or meta.camera_name
                    or meta.device_name
                    or f"平台任务 {rec.assignment_id}"
                )
            else:
                task_name = f"平台任务 {rec.assignment_id}"
        items.append(
            {
                "eventId": rec.event_id,
                "sourceType": rec.source_type,
                "assignmentId": rec.assignment_id,
                "taskName": task_name,
                "deviceName": device_name,
                "cameraName": camera_name,
                "taskVersion": int(rec.task_version),
                "resultKind": rec.result_metadata.get("resultKind", "ALARM"),
                "output": rec.result_metadata.get("output"),
                "runId": rec.run_id,
                "bindingId": rec.binding_id,
                "scenarioCode": rec.scenario_code,
                "subjectKey": rec.subject_key,
                "observedAt": _format_dt(rec.observed_at, tz_offset),
                "modelDigestShort": rec.model_digest[:12] if rec.model_digest else "",
                "confidence": round(float(rec.confidence), 4),
                "reasonCode": rec.reason_code,
                "saveRawImage": bool(rec.save_raw_image),
                "saveAnnotatedImage": bool(rec.save_annotated_image),
                "platformState": rec.platform_state,
                "lastError": rec.last_error,
                "annotatedImage": _serialize_image(
                    by_kind.get(ImageKind.ANNOTATED_IMAGE), node_cfg, can_view=True
                ),
                "rawImage": _serialize_image(
                    by_kind.get(ImageKind.RAW_IMAGE), node_cfg, can_view=can_view_raw
                ),
            }
        )

    scenarios = sorted(
        {
            str(code)
            for code in NodeEventRecord.objects.values_list("scenario_code", flat=True).distinct()
            if code
        }
    )
    return json_response(
        {
            "items": items,
            "page": page,
            "pageSize": page_size,
            "total": total,
            "hasPrevious": page > 1,
            "hasNext": page < total_pages,
            "canViewRaw": can_view_raw,
            "scenarios": scenarios,
        }
    )


@require_GET
@require_node_auth
def event_image_api(request: HttpRequest, image_id: UUID) -> HttpResponseBase:
    img = (
        NodeEventImage.objects.select_related("event")
        .filter(image_id=str(image_id).lower())
        .first()
    )
    if img is None:
        raise NotFoundError("图片记录不存在")

    if img.kind == ImageKind.RAW_IMAGE and not request.user.is_superuser:
        raise ForbiddenError("查看原图需要节点管理员权限。")

    node_cfg: Settings = settings.NODE
    data: bytes | None = None
    if img.storage_state == ImageStorageState.VERIFIED:
        base_s3 = client_from_settings(node_cfg)
        if base_s3 is not None:
            s3 = SeaweedFsClient(
                host=base_s3.host,
                port=base_s3.port,
                bucket=img.bucket or base_s3.bucket,
                access_key=node_cfg.s3_access_key.get_secret_value()
                if node_cfg.s3_access_key
                else None,
                secret_key=node_cfg.s3_secret_key.get_secret_value()
                if node_cfg.s3_secret_key
                else None,
            )
            try:
                data = s3.get_object(img.object_key)
            except StorageError:
                data = None
        if data is None:
            safe_file = _safe_staging_path(node_cfg, img.staging_path)
            if safe_file is not None:
                data = safe_file.read_bytes()
            else:
                raise BadGatewayError(
                    "无法从节点 SeaweedFS 读取图片，请检查存储服务状态。",
                    code=ErrorCode.IMAGE_STORAGE_UNAVAILABLE,
                )
    else:
        safe_file = _safe_staging_path(node_cfg, img.staging_path)
        if safe_file is not None:
            data = safe_file.read_bytes()

    if data is None:
        raise NotFoundError("图片尚未归档或已清理。", code=ErrorCode.IMAGE_NOT_AVAILABLE)

    if img.kind == ImageKind.RAW_IMAGE:
        AUDIT.info(
            "action=event_image.view_raw actor=%s imageId=%s eventId=%s",
            request.user.username,
            img.image_id,
            img.event_id,
        )

    resp = HttpResponse(data, content_type="image/jpeg")
    resp["Cache-Control"] = "private, max-age=300"
    resp["X-Content-Type-Options"] = "nosniff"
    return resp


@require_POST
@require_node_admin
def retry_event_image_api(request: HttpRequest, image_id: UUID) -> HttpResponseBase:
    img = NodeEventImage.objects.filter(image_id=str(image_id).lower()).first()
    if img is None:
        raise NotFoundError("图片记录不存在")

    node_cfg: Settings = settings.NODE
    if img.storage_state == ImageStorageState.VERIFIED:
        return json_response(
            {
                "succeeded": True,
                "alreadyVerified": True,
                "image": _serialize_image(
                    img,
                    node_cfg,
                    can_view=(img.kind != ImageKind.RAW_IMAGE or bool(request.user.is_superuser)),
                ),
                "error": None,
            }
        )

    if _safe_staging_path(node_cfg, img.staging_path) is None:
        raise ConflictError(
            "本地暂存图片已缺失，无法重新上传。",
            code=ErrorCode.STAGING_FILE_MISSING,
        )

    NodeEventImage.objects.filter(
        image_id=img.image_id,
        staging_path=img.staging_path,
        storage_state__in=[ImageStorageState.STAGED, ImageStorageState.FAILED],
    ).update(
        storage_state=ImageStorageState.STAGED.value,
        retry_count=0,
        next_retry_at=None,
        last_error=None,
    )
    process_pending_images(node_cfg, limit=1, image_ids=[img.image_id])
    refreshed = NodeEventImage.objects.get(image_id=img.image_id)
    succeeded = refreshed.storage_state == ImageStorageState.VERIFIED
    AUDIT.info(
        "action=event_image.retry actor=%s imageId=%s succeeded=%s",
        request.user.username,
        refreshed.image_id,
        succeeded,
    )
    return json_response(
        {
            "succeeded": succeeded,
            "alreadyVerified": False,
            "image": _serialize_image(
                refreshed,
                node_cfg,
                can_view=(refreshed.kind != ImageKind.RAW_IMAGE or bool(request.user.is_superuser)),
            ),
            "error": refreshed.last_error,
        }
    )


@require_POST
@require_node_admin
def retry_failed_images_api(request: HttpRequest) -> HttpResponseBase:
    node_cfg: Settings = settings.NODE
    failed_rows = list(
        NodeEventImage.objects.filter(storage_state=ImageStorageState.FAILED.value).order_by(
            "created_at"
        )[:50]
    )
    if not failed_rows:
        return json_response(
            {
                "attempted": 0,
                "verified": 0,
                "failed": 0,
                "skippedMissing": 0,
                "lastError": None,
            }
        )

    eligible_ids: list[str] = []
    skipped_missing = 0
    for row in failed_rows:
        if _safe_staging_path(node_cfg, row.staging_path) is not None:
            eligible_ids.append(row.image_id)
        else:
            skipped_missing += 1

    if eligible_ids:
        NodeEventImage.objects.filter(
            image_id__in=eligible_ids, storage_state=ImageStorageState.FAILED
        ).update(
            storage_state=ImageStorageState.STAGED.value,
            retry_count=0,
            next_retry_at=None,
            last_error=None,
        )
        process_pending_images(node_cfg, limit=len(eligible_ids), image_ids=eligible_ids)

    refreshed = (
        list(NodeEventImage.objects.filter(image_id__in=eligible_ids)) if eligible_ids else []
    )
    verified = sum(1 for row in refreshed if row.storage_state == ImageStorageState.VERIFIED)
    failed_items = [row for row in refreshed if row.storage_state != ImageStorageState.VERIFIED]
    first_error = next((row.last_error for row in failed_items if row.last_error), None)
    AUDIT.info(
        "action=event_image.retry_failed actor=%s attempted=%d verified=%d failed=%d",
        request.user.username,
        len(eligible_ids),
        verified,
        len(failed_items),
    )
    return json_response(
        {
            "attempted": len(eligible_ids),
            "verified": verified,
            "failed": len(failed_items),
            "skippedMissing": skipped_missing,
            "lastError": first_error,
        }
    )
