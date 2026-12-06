import pytest
from django.core.exceptions import ValidationError
from django.test import Client
from django.urls import reverse

from app.accounts.models import NodePasswordPolicy, NodeUser
from app.resources.views import sampler

pytestmark = pytest.mark.django_db


def test_login_direct_roles_and_revoke(client, monkeypatch, caplog):
    import logging

    user = NodeUser.objects.create_superuser("admin", password="nodePass123")
    viewer = NodeUser.objects.create_user("view", password="viewPass123")
    monkeypatch.setattr(
        sampler, "sample", lambda: {"host": "fixture", "sampledAt": "2026-12-05T00:00:00Z"}
    )
    assert client.get("/").url == "/node/"
    assert "login" in client.get("/node/").url
    with caplog.at_level(logging.INFO):
        Client().post(reverse("admin:login"), {"username": "admin", "password": "wrongPass123"})
        response = client.post(
            reverse("admin:login"), {"username": "admin", "password": "nodePass123"}, follow=True
        )
    logs_text = "\n".join(rec.getMessage() for rec in caplog.records)
    assert "action=auth.login result=fail user=admin" in logs_text
    assert "action=auth.login result=ok user=admin" in logs_text
    assert "user=admin" in logs_text
    assert "nodePass123" not in logs_text and "wrongPass123" not in logs_text
    html = response.content.decode()
    assert response.status_code == 200 and "资源总览" in html
    assert "实时资源趋势" in html and "核心服务与进程" in html
    assert "修改密码" in html and "退出登录" in html
    assert "系统管理" in html and "环境配置" in html
    assert "sf-sidebar-collapsed" in html and "sf-nav-child-icon" in html
    assert "console/favicon.svg" in html
    app_index = client.get("/node/accounts/")
    app_html = app_index.content.decode()
    assert app_index.status_code == 200
    assert "console/node.css" in app_html
    assert app_html.index("unfold/css/styles.css") < app_html.index("console/node.css")
    users = reverse("admin:accounts_nodeuser_changelist")
    users_res = client.get(users)
    assert users_res.status_code == 200
    users_html = users_res.content.decode()
    assert "新增账号" in users_html and "sf-accounts-bar" in users_html
    assert "支持按角色、状态筛选或批量撤销会话与解锁" not in users_html
    assert 'href="/node/accounts/"' not in users_html
    assert 'class="addlink' not in users_html
    second = Client()
    assert second.login(username="admin", password="nodePass123")
    assert "login" in client.get(users).url
    assert second.get(reverse("admin:accounts_nodeuser_change", args=[user.pk])).status_code == 200
    assert (
        second.post(
            reverse("admin:accounts_nodeuser_change", args=[user.pk]), {"is_active": ""}
        ).status_code
        == 403
    )
    assert client.login(username="view", password="viewPass123")
    assert client.get(users).status_code == 403
    assert "账号管理" not in client.get("/node/").content.decode()
    second.post(users, {"action": "revoke_sessions", "_selected_action": [viewer.pk]})
    assert "login" in client.get("/node/").url
    assert second.post(reverse("admin:logout")).status_code in (200, 302)
    assert "login" in second.get("/node/").url


def test_add_reset_disable_and_lock(client):
    NodeUser.objects.create_superuser("admin", password="nodePass123")
    client.login(username="admin", password="nodePass123")
    add = reverse("admin:accounts_nodeuser_add")
    url = reverse("admin:accounts_nodeuser_changelist")
    add_res = client.get(add)
    assert add_res.status_code == 200
    add_html = add_res.content.decode()
    assert "console/node.css" in add_html
    assert "创建账号后，可在编辑页面调整启用状态" in add_html
    assert "After you've created a user" not in add_html
    invalid = client.post(add, {"username": "abc", "password1": "1234567", "password2": "1234567"})
    assert invalid.status_code == 200 and not NodeUser.objects.filter(username="abc").exists()
    data = {"username": "reader", "password1": "readPass123", "password2": "readPass123"}
    assert client.post(add, data).status_code == 302
    reader = NodeUser.objects.get(username="reader")
    assert reader.is_staff and not reader.is_superuser
    other = Client()
    for _ in range(5):
        assert not other.login(username="reader", password="incorrect")
    assert not other.login(username="reader", password="readPass123")
    reset = reverse("admin:auth_user_password_change", args=[reader.pk])
    assert (
        client.post(
            reset, {"password1": "changed123", "password2": "changed123", "usable_password": "true"}
        ).status_code
        == 302
    )
    assert other.login(username="reader", password="changed123")
    assert other.get(url).status_code == 403
    assert (
        client.post(
            reverse("admin:accounts_nodeuser_change", args=[reader.pk]), {"username": "reader"}
        ).status_code
        == 302
    )
    assert not other.login(username="reader", password="changed123")


def test_csrf_static_and_password_policy(caplog):
    import logging

    strict = Client(enforce_csrf_checks=True)
    login = reverse("admin:login")
    rejected = strict.post(login, {"username": "admin", "password": "nodePass123"})
    assert rejected.status_code == 403
    assert f'href="{login}"' in rejected.content.decode()
    with caplog.at_level(logging.INFO, logger="streamfusion.request"):
        assert strict.get("/node/static/console/node.css").status_code == 200
    assert strict.get("/node/static/console/favicon.svg").status_code == 200
    assert any("route=<static>" in rec.getMessage() for rec in caplog.records)
    assert all("node.css" not in rec.getMessage() for rec in caplog.records)
    for value in ["1234567", "a" * 13]:
        with pytest.raises(ValidationError):
            NodePasswordPolicy().validate(value)


def test_repeat_from_previous_login_form_recovers_existing_session(monkeypatch):
    NodeUser.objects.create_superuser("admin", password="nodePass123")
    monkeypatch.setattr(sampler, "sample", lambda: {})
    browser = Client(enforce_csrf_checks=True)
    login = reverse("admin:login")
    dashboard = reverse("admin:index")
    form = browser.get(login)
    login_html = form.content.decode()
    assert "console/node.css" in login_html
    assert login_html.index("unfold/css/styles.css") < login_html.index("console/node.css")
    data = {
        "username": "admin",
        "password": "nodePass123",
        "csrfmiddlewaretoken": str(form.context["csrf_token"]),
    }
    assert browser.post(login, data).url == dashboard
    stale = browser.post(login, data)
    assert stale.status_code == 403
    assert f'href="{dashboard}">返回控制台' in stale.content.decode()
    assert "资源总览" in browser.get(dashboard).content.decode()


def test_resources_snapshot_api_and_account_unlock_and_rate_limit(client, monkeypatch):
    from datetime import timedelta
    from unittest.mock import Mock

    from django.contrib.admin.sites import site as _unused  # noqa: F401
    from django.core.cache import cache
    from django.utils import timezone

    from app.console.site import site

    admin_user = NodeUser.objects.create_superuser("admin", password="nodePass123")
    locked_user = NodeUser.objects.create_user(
        "worker1",
        password="workPass123",
        failed_count=5,
        locked_until=timezone.now() + timedelta(minutes=10),
    )

    api_url = reverse("admin:resources_snapshot")
    assert "login" in client.get(api_url).url

    mock_sample = Mock(
        return_value={
            "host": "node-01",
            "sampledAt": "2026-12-05T12:00:00Z",
            "runtimeHealthy": True,
            "cpuPercent": 12.5,
            "memoryPercent": 41.0,
            "gpuSummary": {"count": 1, "gpuPercent": 30.0, "vramPercent": 25.0},
            "network": [],
            "processes": [],
            "history": [{"at": "2026-12-05T12:00:00Z", "cpu": 12.5, "mem": 41.0}],
        }
    )
    monkeypatch.setattr(sampler, "sample", mock_sample)

    assert client.login(username="admin", password="nodePass123")
    res = client.get(api_url)
    assert res.status_code == 200
    assert "no-store" in res["Cache-Control"]
    assert res.json()["gpuSummary"]["gpuPercent"] == 30.0
    mock_sample.assert_called_with(force=False)

    res_force = client.get(f"{api_url}?force=1")
    assert res_force.status_code == 200
    mock_sample.assert_called_with(force=True)

    account_admin = site._registry[NodeUser]
    assert account_admin.account_status(locked_user) == "已锁定"
    from django.test import RequestFactory

    accounts = account_admin.get_queryset(RequestFactory().get("/node/"))
    assert account_admin.session_status(accounts.get(pk=locked_user.pk)) == "离线"
    assert account_admin.session_status(accounts.get(pk=admin_user.pk)) == "在线"

    users_url = reverse("admin:accounts_nodeuser_changelist")
    client.post(users_url, {"action": "unlock_accounts", "_selected_action": [locked_user.pk]})
    locked_user.refresh_from_db()
    assert locked_user.failed_count == 0 and locked_user.locked_until is None
    assert account_admin.account_status(locked_user) == "正常"

    cache.clear()
    monkeypatch.setattr("app.console.site.monotonic", lambda: 600.0)
    cache.set("node-login:10", 60, timeout=120)
    limited = Client().post(reverse("admin:login"), {"username": "admin", "password": "wrong"})
    assert limited.status_code == 429
    assert "登录请求过多，请稍后重试。" in limited.content.decode()


def test_session_status_tracks_rotation_reset_expiry_and_logout(client):
    from datetime import timedelta

    from django.contrib.sessions.models import Session
    from django.test import RequestFactory
    from django.utils import timezone

    from app.console.site import site

    admin = NodeUser.objects.create_superuser("admin", password="nodePass123")
    reader = NodeUser.objects.create_user("reader", password="readPass123")
    other = Client()
    assert other.login(username="reader", password="readPass123")
    assert client.login(username="admin", password="nodePass123")
    manager = site._registry[NodeUser]
    accounts = manager.get_queryset(RequestFactory().get("/node/"))

    def status(user):
        return manager.session_status(accounts.get(pk=user.pk))

    first = client.session.session_key
    assert (
        client.post(
            reverse("admin:password_change"),
            {
                "old_password": "nodePass123",
                "new_password1": "newPass123",
                "new_password2": "newPass123",
            },
        ).status_code
        == 302
    )
    assert client.session.session_key != first and status(admin) == "在线"
    assert client.get(reverse("admin:accounts_nodeuser_changelist")).status_code == 200
    assert (
        client.post(
            reverse("admin:auth_user_password_change", args=[reader.pk]),
            {"password1": "changed123", "password2": "changed123", "usable_password": "true"},
        ).status_code
        == 302
    )
    assert status(reader) == "离线" and status(admin) == "在线"
    assert other.login(username="reader", password="changed123")
    Session.objects.filter(session_key=other.session.session_key).update(
        expire_date=timezone.now() - timedelta(seconds=1)
    )
    assert status(reader) == "离线"
    client.post(reverse("admin:logout"))
    admin.refresh_from_db()
    assert admin.session_key == "" and status(admin) == "离线"
