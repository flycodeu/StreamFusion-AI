"""Forward current source transitions separately from lease and result delivery."""

import asyncio
import http.client
import logging
from itertools import batched
from time import monotonic
from typing import Any, Literal
from uuid import UUID, uuid4

from pydantic import AwareDatetime, BaseModel, Field, ValidationError

from app.core.enums import ACTIVE_RUNTIME_STATES
from app.diagnostics.logging import trace_id
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable

LOG = logging.getLogger("streamfusion.source_health")
POLL_SECONDS = 0.5
REFRESH_SECONDS = 10.0


class SourceHealth(BaseModel):
    sourceState: Literal["CONNECTING", "HEALTHY", "RECONNECTING", "FAILED", "UNKNOWN"]
    reasonCode: str | None = Field(default=None, pattern=r"^[A-Z][A-Z0-9_]{0,63}$")
    changedAt: AwareDatetime
    lastFrameAt: AwareDatetime | None = None
    lastObservedAt: AwareDatetime | None = None
    interruptedAt: AwareDatetime | None = None
    recoveredAt: AwareDatetime | None = None

    def transition(self) -> tuple[object, ...]:
        # A successful observation after recovery is a change. Subsequent frames are not.
        since = self.recoveredAt or self.changedAt
        observed = self.lastObservedAt is not None and self.lastObservedAt >= since
        return self.sourceState, self.reasonCode, self.interruptedAt, self.recoveredAt, observed


class SourceRun(BaseModel):
    assignmentId: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    taskVersion: int = Field(gt=0)
    assignmentEpoch: int = Field(gt=0)
    runId: UUID
    sourceHealth: SourceHealth


class SourceReporter:
    def __init__(self) -> None:
        self._sequence = 0
        self._sent: dict[UUID, tuple[tuple[object, ...], float]] = {}

    def publish(self, client: PlatformClient, runs: list[dict[str, Any]], now: float) -> None:
        current: dict[UUID, SourceRun] = {}
        for run in runs:
            if (
                run.get("agentInstanceId") != client.instance
                or run.get("actualState") not in ACTIVE_RUNTIME_STATES
                or not run.get("sourceHealth")
                or not run.get("firstObservedAt")
            ):
                continue
            try:
                item = SourceRun.model_validate(run)
            except ValidationError:
                # Isolate malformed samples. Their last accepted status expires on Platform.
                continue
            current[item.runId] = item

        for retired in self._sent.keys() - current.keys():
            del self._sent[retired]
        changes = []
        for run_id, item in current.items():
            prior = self._sent.get(run_id)
            if prior and prior[0] == item.sourceHealth.transition() and now < prior[1]:
                continue
            changes.append(item)

        for group in batched(changes, 64):
            self._sequence += 1
            payload = [
                {
                    **item.model_dump(mode="json", exclude={"sourceHealth"}),
                    **item.sourceHealth.model_dump(mode="json"),
                    "sequence": self._sequence,
                }
                for item in group
            ]
            accepted = client.source_health(payload)
            for item in group:
                # The first sample may race the initial RUNNING receipt. Recheck that
                # run next tick, using the latest Runtime state, never a stale replay.
                if str(item.runId) in accepted:
                    self._sent[item.runId] = item.sourceHealth.transition(), now + REFRESH_SECONDS


async def monitor_sources(
    client: PlatformClient, runtime: RuntimeClient, registered: asyncio.Event
) -> None:
    reporter = SourceReporter()
    delay = POLL_SECONDS
    while True:
        await registered.wait()
        token = trace_id.set(uuid4().hex)
        try:
            runs = await asyncio.to_thread(runtime.list_runs)
            if registered.is_set():
                await asyncio.to_thread(reporter.publish, client, runs, monotonic())
            delay = POLL_SECONDS
        except (
            OSError,
            http.client.HTTPException,
            RejectedRequest,
            RuntimeUnavailable,
            ValueError,
        ) as exc:
            if delay == POLL_SECONDS:
                LOG.warning(
                    "Source health unavailable node=%s error=%s status=%s",
                    client.settings.node_id,
                    type(exc).__name__,
                    getattr(exc, "status", "-"),
                )
            # No retry queue. After an outage the next sample includes the most
            # recent interruption and recovery even if both happened while offline.
            delay = min(REFRESH_SECONDS, delay * 2)
            if isinstance(exc, RejectedRequest):
                delay = max(delay, min(60, exc.retry_after))
        finally:
            trace_id.reset(token)
        await asyncio.sleep(delay)
