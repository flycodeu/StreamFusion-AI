import logging
from datetime import timedelta
from typing import Any

from django.contrib.auth.backends import ModelBackend
from django.db import transaction
from django.http import HttpRequest
from django.utils import timezone

from app.accounts.models import NodeUser

AUDIT = logging.getLogger("streamfusion.audit")


class NodeBackend(ModelBackend):
    def authenticate(
        self,
        request: HttpRequest | None,
        username: str | None = None,
        password: str | None = None,
        **kwargs: Any,
    ) -> NodeUser | None:
        if not username or password is None:
            return None
        ip = str(request.META.get("REMOTE_ADDR") or "-") if request is not None else "-"
        with transaction.atomic():
            user = NodeUser.objects.select_for_update().filter(username=username).first()
            if user is None:
                NodeUser().set_password(password)
                AUDIT.warning(
                    "action=auth.login result=fail user=%s reason=not_found ip=%s",
                    username,
                    ip,
                )
                return None
            now = timezone.now()
            if not user.is_active:
                AUDIT.warning(
                    "action=auth.login result=fail user=%s reason=disabled ip=%s",
                    username,
                    ip,
                )
                return None
            if user.locked_until and user.locked_until > now:
                AUDIT.warning(
                    "action=auth.login result=fail user=%s reason=locked ip=%s",
                    username,
                    ip,
                )
                return None
            if user.check_password(password):
                user.failed_count, user.locked_until = 0, None
                user.save(update_fields=["failed_count", "locked_until"])
                AUDIT.info("action=auth.login result=ok user=%s ip=%s", username, ip)
                return user
            user.failed_count += 1
            if user.failed_count >= 5:
                user.failed_count, user.locked_until = 0, now + timedelta(minutes=15)
            user.save(update_fields=["failed_count", "locked_until"])
            AUDIT.warning(
                "action=auth.login result=fail user=%s reason=bad_password "
                "failedCount=%d locked=%s ip=%s",
                username,
                user.failed_count,
                bool(user.locked_until),
                ip,
            )
        return None
