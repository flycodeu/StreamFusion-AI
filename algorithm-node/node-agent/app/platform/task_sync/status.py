from threading import Lock
from typing import Any

_sync_lock = Lock()
_sync_state: dict[str, Any] = {
    "registered": False,
    "instanceId": "",
    "revision": None,
    "lastSyncAt": None,
    "lastError": None,
    "retrySeconds": None,
    "reportError": None,
}


def get_sync_status() -> dict[str, Any]:
    with _sync_lock:
        return dict(_sync_state)


def update_sync_status(**updates: Any) -> None:
    with _sync_lock:
        _sync_state.update(updates)
