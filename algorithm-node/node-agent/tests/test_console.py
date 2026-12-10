import json
import logging
import re
from datetime import timedelta
from unittest.mock import Mock

import pytest
from django.contrib.sessions.models import Session
from django.core.cache import cache
from django.core.exceptions import ValidationError
from django.test import Client
from django.urls import reverse
from django.utils import timezone

from app.accounts.models import NodePasswordPolicy, NodeUser
from app.resources.instance import sampler

pytestmark = pytest.mark.django_db


def test_login_spa_roles_and_revoke(client, monkeypatch, caplog):
    user = NodeUser.objects.create_superuser("admin", password="nodePass123")
    viewer = NodeUser.objects.create_user("view", password="viewPass123")
    monkeypatch.setattr(
        sampler,
        "sample",
        lambda force=False: {"host": "fixture", "sampledAt": "2026-12-05T00:00:00Z"},
    )

    root = client.get("/")
    assert root.status_code == 302 and root.url == "/node/"

    spa = client.get("/node/")
    assert spa.status_code == 200
    spa_html = spa.content.decode("utf-8")
    assert '<div id="app">' in spa_html
    assert "/node/static/webui/assets/" in spa_html

    unauth_session = client.get(reverse("api_auth_session"))
    assert unauth_session.status_code == 200
    assert unauth_session.json()["authenticated"] is False
    assert unauth_session.json()["csrfToken"]

    unauth_snap = client.get(reverse("api_resources_snapshot"))
    assert unauth_snap.status_code == 401
    assert unauth_snap.json()["code"] == "UNAUTHORIZED"

    login_url = reverse("api_auth_login")
    with caplog.at_level(logging.INFO):
        bad = Client().post(
            login_url,
            data=json.dumps({"username": "admin", "password": "wrongPass123"}),
            content_type="application/json",
        )
        ok = client.post(
            login_url,
            data=json.dumps({"username": "admin", "password": "nodePass123"}),
            content_type="application/json",
        )

    assert bad.status_code == 401 and bad.json()["code"] == "LOGIN_FAILED"
    assert ok.status_code == 200
    session_data = ok.json()
    assert session_data["authenticated"] is True
    assert session_data["user"]["username"] == "admin"
    assert session_data["user"]["isSuperuser"] is True
    assert session_data["node"]["environment"]
    assert session_data["csrfToken"]

    logs_text = "\n".join(rec.getMessage() for rec in caplog.records)
    assert "action=auth.login result=fail user=admin" in logs_text
    assert "action=auth.login result=ok user=admin" in logs_text
    assert "nodePass123" not in logs_text and "wrongPass123" not in logs_text

    accounts_url = reverse("api_accounts")
    accounts_res = client.get(accounts_url)
    assert accounts_res.status_code == 200
    assert accounts_res.json()["total"] == 2

    second = Client()
    assert second.login(username="admin", password="nodePass123")
    assert client.get(accounts_url).status_code == 401

    self_detail = reverse("api_account_detail", args=[user.pk])
    self_patch = second.patch(
        self_detail,
        data=json.dumps({"isActive": False}),
        content_type="application/json",
    )
    assert self_patch.status_code == 403 and self_patch.json()["code"] == "SELF_PROTECTED"

    self_reset = second.post(
        reverse("api_account_password", args=[user.pk]),
        data=json.dumps({"password": "newPass123", "confirmPassword": "newPass123"}),
        content_type="application/json",
    )
    assert self_reset.status_code == 403 and self_reset.json()["code"] == "SELF_PROTECTED"

    assert client.login(username="view", password="viewPass123")
    forbidden = client.get(accounts_url)
    assert forbidden.status_code == 403 and forbidden.json()["code"] == "FORBIDDEN"
    assert client.get(reverse("api_auth_session")).json()["user"]["isSuperuser"] is False

    revoke_res = second.post(
        reverse("api_accounts_revoke"),
        data=json.dumps({"ids": [viewer.pk]}),
        content_type="application/json",
    )
    assert revoke_res.status_code == 200 and revoke_res.json()["count"] == 1
    assert client.get(reverse("api_resources_snapshot")).status_code == 401

    logout_res = second.post(reverse("api_auth_logout"))
    assert logout_res.status_code == 200 and logout_res.json()["ok"] is True
    assert second.get(reverse("api_resources_snapshot")).status_code == 401


def test_add_reset_disable_and_lock(client):
    NodeUser.objects.create_superuser("admin", password="nodePass123")
    assert client.login(username="admin", password="nodePass123")
    accounts_url = reverse("api_accounts")

    invalid = client.post(
        accounts_url,
        data=json.dumps(
            {
                "username": "abc",
                "password": "1234567",
                "confirmPassword": "1234567",
                "isSuperuser": False,
            }
        ),
        content_type="application/json",
    )
    assert invalid.status_code == 400 and invalid.json()["code"] == "VALIDATION_ERROR"
    assert not NodeUser.objects.filter(username="abc").exists()

    created = client.post(
        accounts_url,
        data=json.dumps(
            {
                "username": "reader",
                "password": "readPass123",
                "confirmPassword": "readPass123",
                "isSuperuser": False,
            }
        ),
        content_type="application/json",
    )
    assert created.status_code == 201
    reader = NodeUser.objects.get(username="reader")
    assert reader.is_staff and not reader.is_superuser

    dup = client.post(
        accounts_url,
        data=json.dumps(
            {
                "username": "reader",
                "password": "readPass123",
                "confirmPassword": "readPass123",
                "isSuperuser": False,
            }
        ),
        content_type="application/json",
    )
    assert dup.status_code == 409 and dup.json()["code"] == "USERNAME_TAKEN"

    other = Client()
    for _ in range(5):
        assert not other.login(username="reader", password="incorrect")
    assert not other.login(username="reader", password="readPass123")

    reset = client.post(
        reverse("api_account_password", args=[reader.pk]),
        data=json.dumps({"password": "changed123", "confirmPassword": "changed123"}),
        content_type="application/json",
    )
    assert reset.status_code == 200 and reset.json()["ok"] is True
    assert other.login(username="reader", password="changed123")
    assert other.get(accounts_url).status_code == 403

    disabled = client.patch(
        reverse("api_account_detail", args=[reader.pk]),
        data=json.dumps({"isActive": False}),
        content_type="application/json",
    )
    assert disabled.status_code == 200 and disabled.json()["status"] == "disabled"
    assert not other.login(username="reader", password="changed123")


def test_csrf_static_and_password_policy(caplog):
    NodeUser.objects.create_superuser("admin", password="nodePass123")
    strict = Client(enforce_csrf_checks=True)
    login_url = reverse("api_auth_login")

    rejected = strict.post(
        login_url,
        data=json.dumps({"username": "admin", "password": "nodePass123"}),
        content_type="application/json",
    )
    assert rejected.status_code == 403
    assert rejected.json()["code"] == "CSRF_INVALID"

    csrf_res = strict.get(reverse("api_auth_csrf"))
    assert csrf_res.status_code == 200
    pre_token = csrf_res.json()["csrfToken"]

    logged = strict.post(
        login_url,
        data=json.dumps({"username": "admin", "password": "nodePass123"}),
        content_type="application/json",
        HTTP_X_CSRFTOKEN=pre_token,
    )
    assert logged.status_code == 200 and logged.json()["authenticated"] is True

    # Pre-login CSRF token should no longer validate after Django rotates CSRF secret on login.
    stale = strict.post(
        login_url,
        data=json.dumps({"username": "admin", "password": "nodePass123"}),
        content_type="application/json",
        HTTP_X_CSRFTOKEN=pre_token,
    )
    assert stale.status_code == 403 and stale.json()["code"] == "CSRF_INVALID"
    assert strict.get(reverse("api_auth_session")).json()["authenticated"] is True

    spa_html = strict.get(reverse("spa_index")).content.decode("utf-8")
    asset_match = re.search(r"/node/static/webui/assets/[^\"]+\.js", spa_html)
    assert asset_match is not None

    with caplog.at_level(logging.INFO, logger="streamfusion.request"):
        assert strict.get(asset_match.group(0)).status_code == 200
        assert strict.get("/node/static/console/favicon.svg").status_code == 200
    assert any("route=<static>" in rec.getMessage() for rec in caplog.records)
    assert all("favicon.svg" not in rec.getMessage() for rec in caplog.records)

    for value in ["1234567", "a" * 13]:
        with pytest.raises(ValidationError):
            NodePasswordPolicy().validate(value)


def test_resources_snapshot_api_and_account_unlock_and_rate_limit(client, monkeypatch):
    admin_user = NodeUser.objects.create_superuser("admin", password="nodePass123")
    locked_user = NodeUser.objects.create_user(
        "worker1",
        password="workPass123",
        failed_count=5,
        locked_until=timezone.now() + timedelta(minutes=10),
    )

    api_url = reverse("api_resources_snapshot")
    assert client.get(api_url).status_code == 401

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

    accounts = {item["id"]: item for item in client.get(reverse("api_accounts")).json()["items"]}
    assert accounts[locked_user.pk]["status"] == "locked"
    assert accounts[locked_user.pk]["online"] is False
    assert accounts[admin_user.pk]["online"] is True

    unlock_res = client.post(
        reverse("api_accounts_unlock"),
        data=json.dumps({"ids": [locked_user.pk]}),
        content_type="application/json",
    )
    assert unlock_res.status_code == 200 and unlock_res.json()["count"] == 1
    locked_user.refresh_from_db()
    assert locked_user.failed_count == 0 and locked_user.locked_until is None

    accounts_after = {
        item["id"]: item for item in client.get(reverse("api_accounts")).json()["items"]
    }
    assert accounts_after[locked_user.pk]["status"] == "active"

    cache.clear()
    monkeypatch.setattr("app.accounts.views.monotonic", lambda: 600.0)
    cache.set("node-login:127.0.0.1:10", 60, timeout=120)
    limited = Client().post(
        reverse("api_auth_login"),
        data=json.dumps({"username": "admin", "password": "wrong"}),
        content_type="application/json",
    )
    assert limited.status_code == 429
    assert limited.json()["code"] == "RATE_LIMITED"
    assert "登录请求过多，请稍后重试。" in limited.json()["message"]

    # Another client IP is not blocked by 127.0.0.1 rate limit exhaustion.
    other_ip = Client().post(
        reverse("api_auth_login"),
        data=json.dumps({"username": "admin", "password": "wrong"}),
        content_type="application/json",
        REMOTE_ADDR="10.0.0.9",
    )
    assert other_ip.status_code == 401


def test_session_status_tracks_rotation_reset_expiry_and_logout(client):
    admin = NodeUser.objects.create_superuser("admin", password="nodePass123")
    reader = NodeUser.objects.create_user("reader", password="readPass123")
    other = Client()
    assert other.login(username="reader", password="readPass123")
    assert client.login(username="admin", password="nodePass123")

    def is_online(user_id: int) -> bool:
        items = {item["id"]: item for item in client.get(reverse("api_accounts")).json()["items"]}
        return bool(items[user_id]["online"])

    first = client.session.session_key
    changed = client.post(
        reverse("api_auth_password"),
        data=json.dumps(
            {
                "currentPassword": "nodePass123",
                "newPassword": "newPass123",
                "confirmPassword": "newPass123",
            }
        ),
        content_type="application/json",
    )
    assert changed.status_code == 200
    assert client.session.session_key != first and is_online(admin.pk)

    reset = client.post(
        reverse("api_account_password", args=[reader.pk]),
        data=json.dumps({"password": "changed123", "confirmPassword": "changed123"}),
        content_type="application/json",
    )
    assert reset.status_code == 200
    assert not is_online(reader.pk) and is_online(admin.pk)

    assert other.login(username="reader", password="changed123")
    assert is_online(reader.pk)
    Session.objects.filter(session_key=other.session.session_key).update(
        expire_date=timezone.now() - timedelta(seconds=1)
    )
    assert not is_online(reader.pk)

    client.post(reverse("api_auth_logout"))
    admin.refresh_from_db()
    assert admin.session_key == ""
    assert not Session.objects.filter(session_key=first).exists()


def test_spa_no_store_whitenoise_autorefresh_and_nvidia_versions(client, monkeypatch):
    from app.console import settings as console_settings
    from app.resources import gpu

    assert getattr(console_settings, "WHITENOISE_AUTOREFRESH", False) is True

    spa = client.get("/node/")
    assert spa.status_code == 200
    assert "no-store" in spa.headers.get("Cache-Control", "")

    sample_banner = (
        "+-----------------------------------------------------------------------+\n"
        "| NVIDIA-SMI 560.94   Driver Version: 560.94   CUDA Version: 12.6       |\n"
        "+-----------------------------------------------------------------------+\n"
    )
    monkeypatch.setattr(gpu.shutil, "which", lambda name: "/usr/bin/nvidia-smi")
    monkeypatch.setattr(gpu.subprocess, "check_output", lambda *a, **kw: sample_banner)
    parsed = gpu.nvidia_versions()
    assert parsed == {
        "smiAvailable": True,
        "smiVersion": "560.94",
        "driverVersion": "560.94",
        "cudaVersion": "12.6",
    }
    summary = gpu.summarize([], smi_info=parsed)
    assert summary["driverVersion"] == "560.94"
    assert summary["cudaVersion"] == "12.6"
    assert summary["smiAvailable"] is True
