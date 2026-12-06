from __future__ import annotations

from datetime import UTC, datetime
from hashlib import sha256
from typing import Any
from urllib.parse import urlsplit, urlunsplit

from django.db import DatabaseError

from app.config.settings import Settings
from app.tasks.db import db_session
from app.tasks.models import PlatformSource


def source_address(settings: Settings) -> str:
    url = urlsplit(settings.platform_url)
    host = url.hostname or ""
    if ":" in host:
        host = f"[{host}]"
    default_port = 443 if url.scheme == "https" else 80
    if url.port and url.port != default_port:
        host += f":{url.port}"
    return urlunsplit((url.scheme, host, url.path.rstrip("/"), "", ""))


def source_key(settings: Settings) -> str:
    return sha256(f"{settings.node_id}\n{source_address(settings)}".encode()).hexdigest()


def connected(settings: Settings) -> None:
    with db_session():
        PlatformSource.objects.get_or_create(
            source_key=source_key(settings),
            defaults={
                "node_id": settings.node_id[:128],
                "address": source_address(settings)[:512],
                "first_connected_at": datetime.now(UTC),
                "last_sync_at": None,
            },
        )


def synced(settings: Settings) -> None:
    with db_session():
        PlatformSource.objects.filter(source_key=source_key(settings)).update(
            last_sync_at=datetime.now(UTC)
        )


def page(page_number: int, size: int = 25) -> tuple[list[dict[str, Any]], bool]:
    offset = (max(1, page_number) - 1) * size
    try:
        with db_session():
            rows = list(
                PlatformSource.objects.order_by("-first_connected_at", "source_key")[
                    offset : offset + size + 1
                ].values("source_key", "node_id", "address", "first_connected_at", "last_sync_at")
            )
    except DatabaseError:
        return [], False
    items = [dict(row) for row in rows[:size]]
    return items, len(rows) > size


def address_map(keys: set[str]) -> dict[str, str]:
    if not keys:
        return {}
    try:
        with db_session():
            return dict(
                PlatformSource.objects.filter(source_key__in=keys).values_list(
                    "source_key", "address"
                )
            )
    except DatabaseError:
        return {}
