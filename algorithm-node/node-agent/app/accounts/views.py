import logging
import platform
from datetime import datetime, tzinfo
from time import monotonic
from typing import Any

from django.conf import settings
from django.contrib.admin.models import ADDITION, CHANGE, LogEntry
from django.contrib.auth import authenticate, login, logout, update_session_auth_hash
from django.contrib.sessions.models import Session
from django.core.cache import cache
from django.core.exceptions import ValidationError
from django.db import IntegrityError, transaction
from django.db.models import Exists, OuterRef
from django.http import HttpRequest, HttpResponse
from django.middleware.csrf import get_token
from django.utils import timezone
from django.views.decorators.http import require_GET, require_http_methods, require_POST

from app.accounts.models import NodePasswordPolicy, NodeUser, username_rule
from app.console.api import (
    json_response,
    parse_json_body,
    require_node_admin,
    require_node_auth,
)
from app.core.enums import ErrorCode
from app.core.errors import (
    BadRequestError,
    ConflictError,
    ForbiddenError,
    NodeApiError,
    NotFoundError,
    UnauthorizedError,
)
from app.resources.instance import sampler

AUDIT = logging.getLogger("streamfusion.audit")


def _node_tz() -> tzinfo:
    tz = datetime.strptime(settings.NODE.log_timezone, "%z").tzinfo
    assert tz is not None
    return tz


def _format_dt(dt: datetime | None, tz: tzinfo) -> str | None:
    if dt is None:
        return None
    if timezone.is_naive(dt):
        return dt.strftime("%Y-%m-%d %H:%M:%S")
    return dt.astimezone(tz).strftime("%Y-%m-%d %H:%M:%S")


def _node_summary() -> dict[str, Any]:
    node = settings.NODE
    return {
        "environment": node.environment,
        "host": platform.node(),
        "agentPort": node.port,
        "runtimePort": node.runtime_port,
        "platformMode": "平台同步" if node.platform_url else "单机模式",
        "tlsEnabled": bool(node.tls_cert and node.tls_key),
        "runtimeHealthy": sampler.latest_runtime_healthy(),
    }


def _session_payload(request: HttpRequest, user: NodeUser | None) -> dict[str, Any]:
    csrf_token = get_token(request)
    if user is None:
        return {
            "authenticated": False,
            "user": None,
            "node": {"environment": settings.NODE.environment},
            "csrfToken": csrf_token,
        }
    return {
        "authenticated": True,
        "user": {
            "id": user.pk,
            "username": user.username,
            "isSuperuser": bool(user.is_superuser),
            "role": "管理员" if user.is_superuser else "只读",
        },
        "node": _node_summary(),
        "csrfToken": csrf_token,
    }


def _account_status(user: NodeUser, now: datetime) -> str:
    if not user.is_active:
        return "disabled"
    if user.locked_until and user.locked_until > now:
        return "locked"
    return "active"


def _serialize_account(
    user: NodeUser, *, now: datetime, tz: tzinfo, has_session: bool, self_id: int | None
) -> dict[str, Any]:
    return {
        "id": user.pk,
        "username": user.username,
        "isActive": bool(user.is_active),
        "isSuperuser": bool(user.is_superuser),
        "role": "管理员" if user.is_superuser else "只读",
        "status": _account_status(user, now),
        "online": bool(has_session),
        "failedCount": int(user.failed_count),
        "lockedUntil": _format_dt(user.locked_until, tz),
        "lastLogin": _format_dt(user.last_login, tz),
        "dateJoined": _format_dt(user.date_joined, tz),
        "isSelf": user.pk == self_id,
    }


@require_GET
def api_auth_csrf(request: HttpRequest) -> HttpResponse:
    return json_response({"csrfToken": get_token(request)})


@require_GET
def api_auth_session(request: HttpRequest) -> HttpResponse:
    user = request.user
    if isinstance(user, NodeUser) and user.is_authenticated and user.is_active and user.is_staff:
        return json_response(_session_payload(request, user))
    return json_response(_session_payload(request, None))


@require_POST
def api_auth_login(request: HttpRequest) -> HttpResponse:
    ip = str(request.META.get("REMOTE_ADDR") or "unknown").strip()[:64] or "unknown"
    key = f"node-login:{ip}:{int(monotonic()) // 60}"
    cache.add(key, 0, timeout=120)
    if cache.incr(key) > 60:
        raise NodeApiError(ErrorCode.RATE_LIMITED, "登录请求过多，请稍后重试。", status=429)
    try:
        body = parse_json_body(request, max_bytes=4096)
    except ValueError:
        raise BadRequestError("请求格式不正确。", code=ErrorCode.INVALID_REQUEST) from None
    username = body.get("username")
    password = body.get("password")
    if not isinstance(username, str) or not isinstance(password, str):
        raise BadRequestError("请输入账号和密码。", code=ErrorCode.VALIDATION_ERROR)
    username = username.strip()
    if not username or not password:
        raise BadRequestError("请输入账号和密码。", code=ErrorCode.VALIDATION_ERROR)

    user = authenticate(request, username=username, password=password)
    if not isinstance(user, NodeUser) or not user.is_active or not user.is_staff:
        raise UnauthorizedError(
            "账号或密码错误，或账号已被锁定/禁用。",
            code=ErrorCode.LOGIN_FAILED,
        )

    login(request, user)
    return json_response(_session_payload(request, user))


@require_POST
@require_node_auth
def api_auth_logout(request: HttpRequest) -> HttpResponse:
    logout(request)
    return json_response({"ok": True})


@require_POST
@require_node_auth
def api_auth_password(request: HttpRequest) -> HttpResponse:
    user = request.user
    assert isinstance(user, NodeUser)
    try:
        body = parse_json_body(request, max_bytes=4096)
    except ValueError:
        raise BadRequestError("请求格式不正确。", code=ErrorCode.INVALID_REQUEST) from None
    current = body.get("currentPassword")
    new_password = body.get("newPassword")
    confirm = body.get("confirmPassword")
    if (
        not isinstance(current, str)
        or not isinstance(new_password, str)
        or not isinstance(confirm, str)
    ):
        raise BadRequestError("请完整填写密码信息。", code=ErrorCode.VALIDATION_ERROR)
    if not user.check_password(current):
        raise BadRequestError("当前密码不正确。", code=ErrorCode.INVALID_PASSWORD)
    if new_password != confirm:
        raise BadRequestError("两次输入的新密码不一致。", code=ErrorCode.VALIDATION_ERROR)
    try:
        NodePasswordPolicy().validate(new_password, user)
    except ValidationError as exc:
        raise BadRequestError(" ".join(exc.messages), code=ErrorCode.VALIDATION_ERROR) from None

    user.set_password(new_password)
    user.save(update_fields=["password", "failed_count", "locked_until"])
    update_session_auth_hash(request, user)
    AUDIT.info("action=auth.password_change actor=%s result=ok", user.username)
    return json_response({"ok": True})


@require_http_methods(["GET", "POST"])
@require_node_admin
def api_accounts(request: HttpRequest) -> HttpResponse:
    actor = request.user
    assert isinstance(actor, NodeUser)
    now = timezone.now()
    tz = _node_tz()

    if request.method == "GET":
        active = Session.objects.filter(session_key=OuterRef("session_key"), expire_date__gt=now)
        queryset = NodeUser.objects.annotate(has_session=Exists(active)).order_by("username")
        q = request.GET.get("q", "").strip()
        if q:
            queryset = queryset.filter(username__icontains=q)
        role = request.GET.get("role", "").strip()
        if role == "admin":
            queryset = queryset.filter(is_superuser=True)
        elif role == "viewer":
            queryset = queryset.filter(is_superuser=False)
        status_filter = request.GET.get("status", "").strip()
        if status_filter == "disabled":
            queryset = queryset.filter(is_active=False)
        elif status_filter == "locked":
            queryset = queryset.filter(is_active=True, locked_until__gt=now)
        elif status_filter == "active":
            queryset = queryset.filter(is_active=True).exclude(locked_until__gt=now)
        items = [
            _serialize_account(
                item,
                now=now,
                tz=tz,
                has_session=bool(getattr(item, "has_session", False)),
                self_id=actor.pk,
            )
            for item in queryset
        ]
        return json_response({"items": items, "total": len(items)})

    try:
        body = parse_json_body(request, max_bytes=4096)
    except ValueError:
        raise BadRequestError("请求格式不正确。", code=ErrorCode.INVALID_REQUEST) from None
    username = body.get("username")
    password = body.get("password")
    confirm = body.get("confirmPassword")
    is_superuser = body.get("isSuperuser", False)
    if (
        not isinstance(username, str)
        or not isinstance(password, str)
        or not isinstance(confirm, str)
        or not isinstance(is_superuser, bool)
    ):
        raise BadRequestError("账号参数格式不正确。", code=ErrorCode.VALIDATION_ERROR)
    username = username.strip()
    try:
        username_rule(username)
    except ValidationError as exc:
        raise BadRequestError(" ".join(exc.messages), code=ErrorCode.VALIDATION_ERROR) from None
    if password != confirm:
        raise BadRequestError("两次输入的密码不一致。", code=ErrorCode.VALIDATION_ERROR)
    try:
        NodePasswordPolicy().validate(password)
    except ValidationError as exc:
        raise BadRequestError(" ".join(exc.messages), code=ErrorCode.VALIDATION_ERROR) from None
    if NodeUser.objects.filter(username=username).exists():
        raise ConflictError("账号名已存在。", code=ErrorCode.USERNAME_TAKEN)

    try:
        with transaction.atomic():
            created = NodeUser.objects.create_user(
                username=username,
                password=password,
                is_superuser=is_superuser,
                is_staff=True,
            )
            LogEntry.objects.log_actions(actor.pk, [created], ADDITION, "新建节点账号")
    except IntegrityError:
        raise ConflictError("账号名已存在。", code=ErrorCode.USERNAME_TAKEN) from None

    AUDIT.info(
        "action=account.create actor=%s target=%s role=%s result=ok",
        actor.username,
        created.username,
        "admin" if created.is_superuser else "viewer",
    )
    return json_response(
        _serialize_account(created, now=now, tz=tz, has_session=False, self_id=actor.pk),
        status=201,
    )


@require_http_methods(["PATCH"])
@require_node_admin
def api_account_detail(request: HttpRequest, user_id: int) -> HttpResponse:
    actor = request.user
    assert isinstance(actor, NodeUser)
    if actor.pk == user_id:
        raise ForbiddenError(
            "不能修改当前登录账号状态或权限。",
            code=ErrorCode.SELF_PROTECTED,
        )
    target = NodeUser.objects.filter(pk=user_id).first()
    if target is None:
        raise NotFoundError("账号不存在。")

    try:
        body = parse_json_body(request, max_bytes=4096)
    except ValueError:
        raise BadRequestError("请求格式不正确。", code=ErrorCode.INVALID_REQUEST) from None

    changed: list[str] = []
    if "username" in body:
        username = body.get("username")
        if not isinstance(username, str):
            raise BadRequestError("账号格式不正确。", code=ErrorCode.VALIDATION_ERROR)
        username = username.strip()
        try:
            username_rule(username)
        except ValidationError as exc:
            raise BadRequestError(" ".join(exc.messages), code=ErrorCode.VALIDATION_ERROR) from None
        if username != target.username:
            if NodeUser.objects.filter(username=username).exclude(pk=target.pk).exists():
                raise ConflictError("账号名已存在。", code=ErrorCode.USERNAME_TAKEN)
            target.username = username
            changed.append("username")

    revoke_session = False
    if "isActive" in body:
        is_active = body.get("isActive")
        if not isinstance(is_active, bool):
            raise BadRequestError("启用状态参数不正确。", code=ErrorCode.VALIDATION_ERROR)
        if is_active != target.is_active:
            target.is_active = is_active
            changed.append("is_active")
            revoke_session = True

    if "isSuperuser" in body:
        is_superuser = body.get("isSuperuser")
        if not isinstance(is_superuser, bool):
            raise BadRequestError("角色参数不正确。", code=ErrorCode.VALIDATION_ERROR)
        if is_superuser != target.is_superuser:
            target.is_superuser = is_superuser
            changed.append("is_superuser")
            revoke_session = True

    now = timezone.now()
    tz = _node_tz()
    if changed:
        update_fields = list(changed)
        try:
            with transaction.atomic():
                if revoke_session and target.session_key:
                    Session.objects.filter(session_key=target.session_key).delete()
                    target.session_key = ""
                    update_fields.append("session_key")
                target.save(update_fields=update_fields)
                LogEntry.objects.log_actions(actor.pk, [target], CHANGE, "修改节点账号")
        except IntegrityError:
            raise ConflictError("账号名已存在。", code=ErrorCode.USERNAME_TAKEN) from None
        AUDIT.info(
            "action=account.update actor=%s target=%s fields=%s result=ok",
            actor.username,
            target.username,
            ",".join(sorted(changed)),
        )

    has_session = bool(
        target.session_key
        and Session.objects.filter(session_key=target.session_key, expire_date__gt=now).exists()
    )
    return json_response(
        _serialize_account(target, now=now, tz=tz, has_session=has_session, self_id=actor.pk)
    )


@require_POST
@require_node_admin
def api_account_password(request: HttpRequest, user_id: int) -> HttpResponse:
    actor = request.user
    assert isinstance(actor, NodeUser)
    if actor.pk == user_id:
        raise ForbiddenError(
            "请通过右上角修改本人密码。",
            code=ErrorCode.SELF_PROTECTED,
        )
    target = NodeUser.objects.filter(pk=user_id).first()
    if target is None:
        raise NotFoundError("账号不存在。")

    try:
        body = parse_json_body(request, max_bytes=4096)
    except ValueError:
        raise BadRequestError("请求格式不正确。", code=ErrorCode.INVALID_REQUEST) from None
    password = body.get("password")
    confirm = body.get("confirmPassword")
    if not isinstance(password, str) or not isinstance(confirm, str):
        raise BadRequestError("请完整填写密码信息。", code=ErrorCode.VALIDATION_ERROR)
    if password != confirm:
        raise BadRequestError("两次输入的密码不一致。", code=ErrorCode.VALIDATION_ERROR)
    try:
        NodePasswordPolicy().validate(password, target)
    except ValidationError as exc:
        raise BadRequestError(" ".join(exc.messages), code=ErrorCode.VALIDATION_ERROR) from None

    with transaction.atomic():
        NodePasswordPolicy().password_changed(password, target)
        target.set_password(password)
        target.session_key = ""
        target.save(update_fields=["password", "failed_count", "locked_until", "session_key"])
        LogEntry.objects.log_actions(actor.pk, [target], CHANGE, "重置账号密码")
    AUDIT.info(
        "action=account.reset_password actor=%s target=%s result=ok",
        actor.username,
        target.username,
    )
    return json_response({"ok": True})


def _parse_ids(request: HttpRequest) -> list[int]:
    body = parse_json_body(request, max_bytes=8192)
    raw = body.get("ids")
    if not isinstance(raw, list) or not raw or len(raw) > 200:
        raise ValueError("ids required")
    ids: list[int] = []
    for item in raw:
        if isinstance(item, bool) or not isinstance(item, int) or item <= 0:
            raise ValueError("invalid id")
        ids.append(item)
    return ids


@require_POST
@require_node_admin
def api_accounts_revoke(request: HttpRequest) -> HttpResponse:
    actor = request.user
    assert isinstance(actor, NodeUser)
    try:
        ids = _parse_ids(request)
    except ValueError:
        raise BadRequestError(
            "请选择需要撤销会话的账号。",
            code=ErrorCode.VALIDATION_ERROR,
        ) from None

    with transaction.atomic():
        targets = list(NodeUser.objects.filter(pk__in=ids).exclude(pk=actor.pk))
        keys = [u.session_key for u in targets if u.session_key]
        if keys:
            Session.objects.filter(session_key__in=keys).delete()
        for account in targets:
            LogEntry.objects.log_actions(actor.pk, [account], CHANGE, "撤销会话")
        count = NodeUser.objects.filter(pk__in=[u.pk for u in targets]).update(session_key="")
    AUDIT.info("action=account.revoke_sessions actor=%s count=%d result=ok", actor.username, count)
    return json_response({"count": count})


@require_POST
@require_node_admin
def api_accounts_unlock(request: HttpRequest) -> HttpResponse:
    actor = request.user
    assert isinstance(actor, NodeUser)
    try:
        ids = _parse_ids(request)
    except ValueError:
        raise BadRequestError(
            "请选择需要解除锁定的账号。",
            code=ErrorCode.VALIDATION_ERROR,
        ) from None

    with transaction.atomic():
        targets = list(NodeUser.objects.filter(pk__in=ids))
        for account in targets:
            LogEntry.objects.log_actions(actor.pk, [account], CHANGE, "解除登录锁定")
        count = NodeUser.objects.filter(pk__in=[u.pk for u in targets]).update(
            failed_count=0, locked_until=None
        )
    AUDIT.info("action=account.unlock actor=%s count=%d result=ok", actor.username, count)
    return json_response({"count": count})
