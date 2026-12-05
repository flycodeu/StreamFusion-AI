from datetime import timedelta
from typing import Any

from django.contrib.auth.backends import ModelBackend
from django.db import transaction
from django.http import HttpRequest
from django.utils import timezone

from app.accounts.models import NodeUser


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
        with transaction.atomic():
            user = NodeUser.objects.select_for_update().filter(username=username).first()
            if user is None:
                NodeUser().set_password(password)
                return None
            now = timezone.now()
            if not user.is_active or (user.locked_until and user.locked_until > now):
                return None
            if user.check_password(password):
                user.failed_count, user.locked_until = 0, None
                user.save(update_fields=["failed_count", "locked_until"])
                return user
            user.failed_count += 1
            if user.failed_count >= 5:
                user.failed_count, user.locked_until = 0, now + timedelta(minutes=15)
            user.save(update_fields=["failed_count", "locked_until"])
        return None
