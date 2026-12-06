import logging
from collections.abc import Callable
from typing import Any

from django.contrib.admin.models import CHANGE, LogEntry
from django.contrib.auth import logout
from django.contrib.auth.signals import user_logged_in, user_logged_out
from django.contrib.sessions.models import Session
from django.db import transaction
from django.dispatch import receiver
from django.http import HttpRequest, HttpResponse

from app.accounts.models import NodeUser

AUDIT = logging.getLogger("streamfusion.audit")


@receiver(user_logged_in)
def record_session(sender: object, request: HttpRequest, user: NodeUser, **kwargs: Any) -> None:
    with transaction.atomic():
        account = NodeUser.objects.select_for_update().get(pk=user.pk)
        key = request.session.session_key
        if key is None:
            request.session.create()
            key = request.session.session_key
        if account.session_key and account.session_key != key:
            Session.objects.filter(session_key=account.session_key).delete()
        request.session["node_login_key"] = key
        account.session_key = key or ""
        account.save(update_fields=["session_key"])
        LogEntry.objects.log_actions(account.pk, [account], CHANGE, "登录节点")


@receiver(user_logged_out)
def record_logout(
    sender: object, request: HttpRequest | None, user: NodeUser | None, **kwargs: Any
) -> None:
    if user is not None:
        session_key = request.session.get("node_login_key") if request is not None else None
        NodeUser.objects.filter(pk=user.pk, session_key=session_key).update(session_key="")
        LogEntry.objects.log_actions(user.pk, [user], CHANGE, "退出节点")
        ip = str(request.META.get("REMOTE_ADDR") or "-") if request is not None else "-"
        AUDIT.info("action=auth.logout result=ok user=%s ip=%s", user.username, ip)


class CurrentSession:
    def __init__(self, get_response: Callable[[HttpRequest], HttpResponse]) -> None:
        self.get_response = get_response

    def __call__(self, request: HttpRequest) -> HttpResponse:
        if not request.path.startswith("/node/") or not request.user.is_authenticated:
            return self.get_response(request)
        key = request.session.get("node_login_key")
        user_id = request.user.pk
        if not key or request.user.session_key != key:
            logout(request)
            return self.get_response(request)

        response = self.get_response(request)
        # Django rotates the current session on password changes. Preserve a later login/revocation.
        rotated = request.session.session_key
        if rotated and rotated != key and request.session.get("node_login_key") == key:
            if NodeUser.objects.filter(pk=user_id, session_key=key).update(session_key=rotated):
                request.session["node_login_key"] = rotated
        return response
