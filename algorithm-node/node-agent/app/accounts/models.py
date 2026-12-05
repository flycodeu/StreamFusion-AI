from typing import Any, ClassVar

from django.contrib.auth.models import AbstractUser, UserManager
from django.core.exceptions import ValidationError
from django.core.validators import RegexValidator
from django.db import models

username_rule = RegexValidator(
    r"\A[A-Za-z0-9][A-Za-z0-9_.-]{3,7}\Z", "账号须为 4–8 位，以字母或数字开头。"
)


class NodePasswordPolicy:
    def validate(self, password: str, user: object = None) -> None:
        if not 8 <= len(password) <= 12:
            raise ValidationError(self.get_help_text(), code="password_length")

    def password_changed(self, password: str, user: "NodeUser | None" = None) -> None:
        if user is not None and user.session_key:
            from django.contrib.sessions.models import Session

            Session.objects.filter(session_key=user.session_key).delete()

    def get_help_text(self) -> str:
        return "密码长度为 8–12 位。"


class NodeUserManager(UserManager["NodeUser"]):
    def create_user(
        self,
        username: str,
        email: str | None = None,
        password: str | None = None,
        **extra_fields: Any,
    ) -> "NodeUser":
        username_rule(username)
        NodePasswordPolicy().validate(password or "")
        extra_fields.setdefault("is_staff", True)
        return super().create_user(username, email, password, **extra_fields)

    def create_superuser(
        self,
        username: str,
        email: str | None = None,
        password: str | None = None,
        **extra_fields: Any,
    ) -> "NodeUser":
        username_rule(username)
        NodePasswordPolicy().validate(password or "")
        return super().create_superuser(username, email, password, **extra_fields)


class NodeUser(AbstractUser):
    username = models.CharField("账号", max_length=8, unique=True, validators=[username_rule])
    is_staff = models.BooleanField("可进入控制台", default=True)
    is_superuser = models.BooleanField("节点管理员", default=False, help_text="可管理节点账号。")
    failed_count = models.PositiveSmallIntegerField(default=0, editable=False)
    locked_until = models.DateTimeField(null=True, editable=False)
    session_key = models.CharField(max_length=40, blank=True, editable=False)
    objects: ClassVar[NodeUserManager] = NodeUserManager()
    REQUIRED_FIELDS: ClassVar[list[str]] = []

    def set_password(self, raw_password: str | None) -> None:
        super().set_password(raw_password)
        self.failed_count, self.locked_until = 0, None

    class Meta:
        verbose_name = "节点账号"
        verbose_name_plural = "账号管理"
