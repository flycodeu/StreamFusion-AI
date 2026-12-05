import socket
from dataclasses import asdict, dataclass, field
from typing import Any


@dataclass
class Observation:
    name: str
    state: str
    source: str
    details: dict[str, Any] = field(default_factory=dict)
    key: str = ""
    category: str = "service"
    level: str = "neutral"
    latencyMs: int | None = None
    impact: str = ""
    advice: str = ""
    versionShort: str = ""
    endpoint: str = ""
    envKeys: list[str] = field(default_factory=list)
    envTemplate: str = ""

    def data(self) -> dict[str, Any]:
        return asdict(self)


def reachable(host: str, port: int, timeout: float = 1.0) -> bool:
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return True
    except OSError:
        return False
