import logging
from typing import TYPE_CHECKING, Any

from django.contrib import admin, messages
from django.contrib.auth.admin import UserAdmin
from django.contrib.sessions.models import Session
from django.db import transaction
from django.db.models import Exists, Model, OuterRef, QuerySet
from django.http import HttpRequest
from django.utils import timezone
from unfold.admin import ModelAdmin
from unfold.decorators import display
from unfold.forms import AdminPasswordChangeForm, UserChangeForm, UserCreationForm

from app.accounts.models import NodeUser

AUDIT = logging.getLogger("streamfusion.audit")

if TYPE_CHECKING:
    BaseUserAdmin = UserAdmin[NodeUser]
else:
    BaseUserAdmin = UserAdmin


class NodeUserForm(UserCreationForm):
    def __init__(self, *args: Any, **kwargs: Any) -> None:
        super().__init__(*args, **kwargs)
        self.fields["username"].help_text = "4–8 位字符，须以字母或数字开头，支持字母、数字及 _ . -"
        self.fields["password1"].help_text = "密码长度为 8–12 位。"
        self.fields["password2"].help_text = "请再次输入相同密码以确认。"

    class Meta:
        model = NodeUser
        fields = ("username", "is_superuser")


class NodeUserChangeForm(UserChangeForm):
    def __init__(self, *args: Any, **kwargs: Any) -> None:
        super().__init__(*args, **kwargs)
        if "username" in self.fields:
            self.fields["username"].help_text = "4–8 位字符，须以字母或数字开头。"


class AccountAdmin(BaseUserAdmin, ModelAdmin):
    add_form = NodeUserForm
    form = NodeUserChangeForm
    change_password_form = AdminPasswordChangeForm
    show_add_link = False
    list_before_template = "accounts/list_toolbar.html"  # type: ignore[assignment]
    add_form_template = "accounts/add_form.html"
    list_display = ("username", "role_badge", "account_status", "session_status", "last_login")
    search_fields = ("username",)
    list_filter = ("is_active", "is_superuser")
    ordering = ("username",)
    filter_horizontal = ()
    fieldsets = (
        ("账号凭据", {"fields": ("username", "password")}),
        ("访问权限", {"fields": ("is_active", "is_superuser")}),
    )
    add_fieldsets = (
        ("新建节点账号", {"fields": ("username", "password1", "password2", "is_superuser")}),
    )
    actions = ("revoke_sessions", "unlock_accounts")

    @display(
        description="角色",
        label={"管理员": "primary", "只读": "info"},
    )
    def role_badge(self, obj: NodeUser) -> str:
        return "管理员" if obj.is_superuser else "只读"

    @display(
        description="账号状态",
        label={"正常": "success", "已锁定": "danger", "已禁用": "warning"},
    )
    def account_status(self, obj: NodeUser) -> str:
        if not obj.is_active:
            return "已禁用"
        if obj.locked_until and obj.locked_until > timezone.now():
            return "已锁定"
        return "正常"

    def get_queryset(self, request: HttpRequest) -> QuerySet[NodeUser]:
        active = Session.objects.filter(
            session_key=OuterRef("session_key"), expire_date__gt=timezone.now()
        )
        return super().get_queryset(request).annotate(has_session=Exists(active))

    @display(
        description="会话状态",
        label={"在线": "success", "离线": "info"},
    )
    def session_status(self, obj: NodeUser) -> str:
        return "在线" if getattr(obj, "has_session", False) else "离线"

    def has_delete_permission(self, request: HttpRequest, obj: NodeUser | None = None) -> bool:
        return False

    def has_change_permission(self, request: HttpRequest, obj: NodeUser | None = None) -> bool:
        return bool(request.user.is_superuser and (obj is None or obj.pk != request.user.pk))

    def save_model(self, request: HttpRequest, obj: Model, form: Any, change: bool) -> None:
        if not isinstance(obj, NodeUser):
            raise TypeError("Expected node user")
        actor = str(getattr(request.user, "username", "") or "-")
        if not change:
            super().save_model(request, obj, form, change)
            AUDIT.info(
                "action=account.create actor=%s target=%s role=%s result=ok",
                actor,
                obj.username,
                "admin" if obj.is_superuser else "viewer",
            )
            return
        fields = {"username", "is_active", "is_superuser"}.intersection(form.changed_data)
        changed = sorted(fields)
        if fields.intersection({"is_active", "is_superuser"}):
            obj.session_key = ""
            fields.add("session_key")
        obj.save(update_fields=fields)
        AUDIT.info(
            "action=account.update actor=%s target=%s fields=%s result=ok",
            actor,
            obj.username,
            ",".join(changed) or "-",
        )

    @admin.action(description="撤销所选账号的会话", permissions=["change"])
    @transaction.atomic
    def revoke_sessions(self, request: HttpRequest, queryset: QuerySet[NodeUser]) -> None:
        actor_id = request.user.pk
        if actor_id is None:
            return
        targets = queryset.exclude(pk=actor_id)
        for account in targets:
            self.log_change(request, account, "撤销会话")
        count = targets.update(session_key="")
        AUDIT.info(
            "action=account.revoke_sessions actor=%s count=%d result=ok",
            str(getattr(request.user, "username", "") or "-"),
            count,
        )
        self.message_user(request, f"已撤销 {count} 个账号的会话。", messages.SUCCESS)

    @admin.action(description="解除登录锁定", permissions=["change"])
    @transaction.atomic
    def unlock_accounts(self, request: HttpRequest, queryset: QuerySet[NodeUser]) -> None:
        targets = list(queryset)
        for account in targets:
            self.log_change(request, account, "解除登录锁定")
        count = queryset.update(failed_count=0, locked_until=None)
        AUDIT.info(
            "action=account.unlock actor=%s count=%d result=ok",
            str(getattr(request.user, "username", "") or "-"),
            count,
        )
        self.message_user(request, f"已解除 {count} 个账号的登录锁定。", messages.SUCCESS)
