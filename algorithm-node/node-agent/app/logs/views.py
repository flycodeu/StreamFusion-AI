import logging
import os
from collections.abc import AsyncIterator, Iterator
from datetime import datetime
from pathlib import Path
from typing import BinaryIO

from asgiref.sync import sync_to_async
from django.conf import settings
from django.core.handlers.asgi import ASGIRequest
from django.http import FileResponse, Http404, HttpRequest, HttpResponse, HttpResponseBadRequest
from django.views.decorators.http import require_GET

from app.config.profile import PROJECT_DIR
from app.console.api import json_response, require_node_auth
from app.core.enums import ErrorCode
from app.core.errors import BadRequestError, NotFoundError, ServiceUnavailableError
from app.logs.reader import BLOCK_SIZE, LogFile, list_files, read_page

SERVICES = {"node-agent": "Node Agent", "algorithm-runtime": "Algorithm Runtime"}
LEVELS = ("DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL")
AUDIT = logging.getLogger("streamfusion.audit")


def _selection(request: HttpRequest) -> tuple[str, str, str, Path, list[LogFile]]:
    node = settings.NODE
    service = request.GET.get("service", "node-agent")
    if service not in SERVICES:
        raise ValueError("服务名称无效")
    today = datetime.now(datetime.strptime(node.log_timezone, "%z").tzinfo).date().isoformat()
    day = request.GET.get("day", today)
    root = node.work_dir / "logs"
    if service == "algorithm-runtime":
        runtime_work = PROJECT_DIR.parent / "runtime/.run"
        if node.work_dir == Path("/var/lib/streamfusion/node-agent"):
            runtime_work = node.work_dir.parent / "runtime"
        root = node.runtime_log_dir or runtime_work / "logs"
    return service, day, today, root, list_files(root, service, day)


@require_GET
@require_node_auth
def logs_api(request: HttpRequest) -> HttpResponse:
    try:
        service, day, today, root, files = _selection(request)
        name = request.GET.get("file")
        selected = (
            next((item for item in files if item.path.name == name), None)
            if name
            else next(iter(files), None)
        )
        level = request.GET.get("level", "")
        search = request.GET.get("q", "").strip()
        before = int(request.GET["before"]) if "before" in request.GET else None
        if (
            (level and level not in LEVELS)
            or len(search) > 128
            or (before is not None and before < 0)
        ):
            raise ValueError("筛选条件无效")
        rows, cursor = read_page(selected, before, level, search) if selected else ([], None)
    except ValueError:
        raise BadRequestError(
            "请检查服务、日期和筛选条件。",
            code=ErrorCode.VALIDATION_ERROR,
        ) from None
    except FileNotFoundError:
        raise NotFoundError("日志已轮换，请重新选择文件。") from None
    except OSError:
        raise ServiceUnavailableError(
            "无法读取日志，请检查节点服务账号的目录读取权限。",
            code=ErrorCode.SERVICE_UNAVAILABLE,
        ) from None
    return json_response(
        {
            "service": service,
            "services": [{"key": k, "label": v} for k, v in SERVICES.items()],
            "day": day,
            "today": today,
            "root": str(root),
            "files": [{"name": item.path.name, "size": item.size} for item in files],
            "selectedFile": selected.path.name if selected else None,
            "missing": bool(name and not selected),
            "levels": list(LEVELS),
            "level": level,
            "search": search,
            "rows": rows,
            "cursor": cursor,
        }
    )


def _chunks(stream: BinaryIO, length: int) -> Iterator[bytes]:
    while length:
        chunk = stream.read(min(length, BLOCK_SIZE))
        if not chunk:
            return
        length -= len(chunk)
        yield chunk


async def _async_chunks(stream: BinaryIO, length: int) -> AsyncIterator[bytes]:
    chunks = _chunks(stream, length)
    read_chunk = sync_to_async(lambda: next(chunks, b""), thread_sensitive=False)
    while chunk := await read_chunk():
        yield chunk


@require_GET
@require_node_auth
def download(request: HttpRequest) -> HttpResponse | FileResponse:
    try:
        _, day, _, _, files = _selection(request)
        selected = next((item for item in files if item.path.name == request.GET.get("file")), None)
        if selected is None:
            raise Http404("找不到日志文件")
        stream = selected.path.open("rb")
    except ValueError:
        return HttpResponseBadRequest("服务或日期无效。")
    except FileNotFoundError:
        raise Http404("日志已轮换，请重新选择文件。") from None
    except OSError:
        return HttpResponse("无法读取日志，请检查节点服务账号的目录读取权限。", status=503)
    # Freeze the end offset even if the active file grows while the client downloads it.
    response = FileResponse(
        stream,
        as_attachment=True,
        filename=f"{day}_{selected.path.name}",
        content_type="text/plain; charset=utf-8",
    )
    length = os.fstat(stream.fileno()).st_size
    response["Content-Length"] = str(length)
    response.streaming_content = (
        _async_chunks(stream, length)
        if isinstance(request, ASGIRequest)
        else _chunks(stream, length)
    )
    service_name = request.GET.get("service", "node-agent")
    actor = str(getattr(getattr(request, "user", None), "username", "") or "-")
    AUDIT.info(
        "action=log.download actor=%s service=%s day=%s file=%s bytes=%d result=ok",
        actor,
        service_name,
        day,
        selected.path.name,
        length,
    )
    return response
