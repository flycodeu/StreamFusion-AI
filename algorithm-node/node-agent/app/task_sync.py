"""Receive versioned task configurations over the node's outbound HTTPS connection."""

import asyncio
import hashlib
import http.client
import json
import logging
import math
import re
import sqlite3
from contextlib import closing
from pathlib import Path
from typing import Literal
from urllib.parse import urlsplit
from uuid import uuid4

from pydantic import BaseModel, ConfigDict, Field, model_validator

from app.settings import Settings

LOG = logging.getLogger("streamfusion.task_sync")
MAX_SPEC_BYTES = 4 * 1024 * 1024


class Assignment(BaseModel):
    assignmentId: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    taskId: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    taskVersion: int = Field(gt=0)
    assignmentEpoch: int = Field(gt=0)
    desiredState: Literal["RUNNING", "STOPPED"]
    state: str
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    runId: str | None = None

    @property
    def address(self) -> str:
        return f"/assignments/{self.assignmentId}/versions/{self.taskVersion}"


class Inventory(BaseModel):
    schemaVersion: Literal["1.1"]
    assignmentRevision: int = Field(ge=0)
    assignments: list[Assignment] = Field(max_length=100)
    hasMore: bool


class RejectedRequest(Exception):
    def __init__(self, status: int) -> None:
        self.status = status
        super().__init__(f"platform returned HTTP {status}")


class PlatformClient:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.instance = str(uuid4())

    def request(self, path: str, body: object | None = None) -> bytes:
        base = urlsplit(self.settings.platform_url)
        token = self.settings.platform_token
        if not base.hostname or token is None:
            raise ValueError("missing platform connection")
        headers = {
            "Authorization": "Bearer " + token.get_secret_value(),
            "X-Node-Id": self.settings.node_id,
            "X-Agent-Instance": self.instance,
            "Content-Type": "application/json",
        }
        payload = None if body is None else json.dumps(body).encode()
        with closing(http.client.HTTPSConnection(base.hostname, base.port, timeout=12)) as conn:
            conn.request(
                "GET" if payload is None else "POST",
                base.path.rstrip("/") + "/internal/algo/v1" + path,
                payload,
                headers,
            )
            with conn.getresponse() as response:
                if response.status != 200:
                    raise RejectedRequest(response.status)
                data = response.read(MAX_SPEC_BYTES + 1)
                if len(data) > MAX_SPEC_BYTES:
                    raise ValueError("node response exceeds size limit")
                return data

    def register(self) -> None:
        self.request(
            "/nodes/register",
            {
                "name": self.settings.node_name or self.settings.node_id,
                "instanceId": self.instance,
                "scenarios": self.settings.scenarios,
                "taskSpecVersions": ["2.1"],
            },
        )

    def report(self, item: Assignment, state: str, reason: str | None = None) -> None:
        self.request(
            item.address + "/receipts",
            {
                "state": state,
                "assignmentEpoch": item.assignmentEpoch,
                "sha256": item.sha256,
                "reasonCode": reason,
                "runId": None,
            },
        )


class InferenceResolution(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    width: int = Field(ge=160, le=7680)
    height: int = Field(ge=90, le=4320)


class StandardParameters(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    confidence: float = Field(ge=0.05, le=0.99)
    holdSeconds: int = Field(ge=0, le=86400)
    cooldownSeconds: int = Field(ge=0, le=86400)


class ScenarioSettings(BaseModel):
    model_config = ConfigDict(strict=True)

    scenarioCode: str
    parameterRevision: Literal["standard-1", "standard-2", "none-1", "mock-1"]
    params: dict[str, object]
    hitRule: Literal["CENTER", "BOTTOM_CENTER", "OVERLAP"]
    overlapFraction: float | None = Field(ge=0.0001, le=1)

    @model_validator(mode="after")
    def validate_parameters(self) -> "ScenarioSettings":
        if self.parameterRevision == "none-1":
            if self.params:
                raise ValueError("none-1 requires empty params")
        elif self.parameterRevision == "standard-2":
            base = StandardParameters.model_fields
            StandardParameters.model_validate({k: v for k, v in self.params.items() if k in base})
            extra = {k: v for k, v in self.params.items() if k not in base}
            if len(extra) > 32 or any(
                not re.fullmatch(r"[a-z][A-Za-z0-9_]{0,63}", k)
                or k in {"constructor", "prototype", "hitRule", "overlapFraction"}
                or not isinstance(v, (str, bool, int, float))
                or isinstance(v, float)
                and not math.isfinite(v)
                or isinstance(v, str)
                and len(v) > 256
                for k, v in extra.items()
            ):
                raise ValueError("invalid extension parameter")
        else:
            StandardParameters.model_validate(self.params)
        if (self.hitRule == "OVERLAP") != (self.overlapFraction is not None):
            raise ValueError("overlapFraction does not match hitRule")
        return self


class TaskSettings(BaseModel):
    model_config = ConfigDict(strict=True)

    inferenceResolution: InferenceResolution | None
    scenarios: list[ScenarioSettings] = Field(min_length=1, max_length=32)


class TaskInbox:
    """Only admitted configuration is persisted. Credentials and stream URLs stay off disk."""

    def __init__(self, path: Path) -> None:
        self.path = path

    def initialize(self, instance: str) -> None:
        with closing(sqlite3.connect(self.path, timeout=2)) as db, db:
            db.execute("PRAGMA max_page_count=16384")
            db.execute("""CREATE TABLE IF NOT EXISTS task_config (
                assignment_id TEXT NOT NULL, version INTEGER NOT NULL, task_id TEXT NOT NULL,
                instance TEXT NOT NULL, digest TEXT NOT NULL, spec BLOB NOT NULL,
                PRIMARY KEY(assignment_id,version))""")
            # Successful registration fences all previous instances of this node.
            db.execute("DELETE FROM task_config WHERE instance<>?", (instance,))

    def receive(self, client: PlatformClient, item: Assignment) -> None:
        try:
            self._receive(client, item)
        except (ValueError, KeyError, TypeError) as exc:
            LOG.warning(
                "Invalid task spec task=%s assignment=%s error=%s",
                item.taskId,
                item.assignmentId,
                type(exc).__name__,
            )
            state = "FAILED" if item.state == "ACCEPTED" else "REJECTED"
            client.report(item, state, "INVALID_SPEC")

    def _receive(self, client: PlatformClient, item: Assignment) -> None:
        with closing(sqlite3.connect(self.path, timeout=2)) as db, db:
            db.execute("PRAGMA max_page_count=16384")
            if item.desiredState == "STOPPED":
                if item.runId is not None:
                    return  # The worker owning this run reports its actual stop.
                db.execute(
                    "DELETE FROM task_config WHERE assignment_id=? AND version=?",
                    (item.assignmentId, item.taskVersion),
                )
                db.commit()
                client.report(item, "STOPPED")
                return
            if item.state not in {"PENDING_SYNC", "ACCEPTED"}:
                return
            found = db.execute(
                "SELECT digest FROM task_config WHERE assignment_id=? AND version=?",
                (item.assignmentId, item.taskVersion),
            ).fetchone()
            if found and found[0] != item.sha256:
                raise ValueError("assignment digest changed")
            if not found:
                raw = client.request(item.address + "/spec")
                if hashlib.sha256(raw).hexdigest() != item.sha256:
                    raise ValueError("assignment digest mismatch")
                spec = json.loads(raw)
                if (
                    spec["assignmentId"],
                    spec["taskId"],
                    spec["taskVersion"],
                    spec["assignmentEpoch"],
                    spec["schemaVersion"],
                ) != (
                    item.assignmentId,
                    item.taskId,
                    item.taskVersion,
                    item.assignmentEpoch,
                    "2.1",
                ):
                    raise ValueError("assignment identity mismatch")
                settings = TaskSettings.model_validate(spec)
                if any(
                    client.settings.scenarios.get(scene.scenarioCode) != scene.parameterRevision
                    and not (
                        scene.parameterRevision == "standard-1"
                        and client.settings.scenarios.get(scene.scenarioCode) == "standard-2"
                    )
                    for scene in settings.scenarios
                ):
                    state = "FAILED" if item.state == "ACCEPTED" else "REJECTED"
                    client.report(item, state, "UNSUPPORTED_SCENARIO")
                    return
                db.execute(
                    "INSERT INTO task_config VALUES (?,?,?,?,?,?)",
                    (
                        item.assignmentId,
                        item.taskVersion,
                        item.taskId,
                        client.instance,
                        item.sha256,
                        raw,
                    ),
                )
                db.commit()
            client.report(item, "ACCEPTED")


async def synchronize(settings: Settings) -> None:
    client = PlatformClient(settings)
    inbox = TaskInbox(settings.work_dir / "task-inbox.sqlite3")
    registered = False
    delay = 1
    while True:
        try:
            if not registered:
                await asyncio.to_thread(client.register)
                await asyncio.to_thread(inbox.initialize, client.instance)
                registered = True
            after, version = 0, 0
            while True:
                data = await asyncio.to_thread(
                    client.request,
                    "/nodes/sync",
                    {
                        "instanceId": client.instance,
                        "afterId": after,
                        "afterVersion": version,
                    },
                )
                page = Inventory.model_validate_json(data)
                for item in page.assignments:
                    try:
                        await asyncio.to_thread(inbox.receive, client, item)
                    except RejectedRequest as exc:
                        if exc.status not in (404, 409):
                            raise
                if not page.hasMore:
                    break
                last = page.assignments[-1]
                cursor = int(last.assignmentId), last.taskVersion
                if cursor <= (after, version):
                    raise ValueError("inventory cursor did not advance")
                after, version = cursor
            await asyncio.to_thread(
                client.request, f"/nodes/watch?sinceRevision={page.assignmentRevision}&seconds=8"
            )
            delay = 1
        except (
            OSError,
            http.client.HTTPException,
            RejectedRequest,
            sqlite3.Error,
            ValueError,
            KeyError,
            TypeError,
            IndexError,
        ) as exc:
            if isinstance(exc, RejectedRequest) and exc.status in (401, 404, 409):
                registered = False
            LOG.warning(
                "Task sync failed node=%s error=%s status=%s retrySeconds=%d",
                settings.node_id,
                type(exc).__name__,
                getattr(exc, "status", "-"),
                delay,
            )
            await asyncio.sleep(delay)
            delay = min(60, delay * 2)
