"""Admission and metrics for one Runtime. Mutations run on its event loop without awaits."""

from __future__ import annotations

import asyncio
import hashlib
from dataclasses import dataclass, field
from time import monotonic
from typing import Annotated, Any

from pydantic import BaseModel, ConfigDict, Field, ValidationError

from app.config.settings import Settings
from app.core.enums import NON_TERMINAL_RUN_STATES, RuntimeErrorCode
from app.core.errors import BadRequestError, ConflictError, RuntimeDomainError, UpstreamError
from app.core.time_utils import utc_now_iso
from app.model_loading.registry import ModelRegistry, ModelResolutionLimit
from app.worker.protocol import RunStatus, StartRunRequest
from app.worker.spec_models import ParsedTaskSpec

type ModelCode = Annotated[str, Field(pattern=r"^[a-zA-Z0-9_.-]{1,64}$")]
type Identity = Annotated[str, Field(pattern=r"^[a-f0-9]{64}:[a-f0-9]{64}$")]
type Limit = Annotated[int, Field(strict=True, ge=1, le=256)]
type ModelPlan = dict[str, tuple[str, str]]
RECOVERY_SECONDS = 60.0


class InferencePolicy(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    version: int = Field(ge=0, le=2**63 - 1)
    defaultLimit: Limit = 5
    overrides: dict[ModelCode, Limit] = Field(default_factory=dict, max_length=256)
    protected: dict[ModelCode, Annotated[list[Identity], Field(max_length=256)]] = Field(
        default_factory=dict, max_length=256
    )

    def limit(self, code: str) -> int:
        return self.overrides.get(code, self.defaultLimit)


@dataclass
class _Seat:
    identity: str
    bindings: list[dict[str, Any]] = field(default_factory=list)
    sampled_at: str | None = None


@dataclass
class _Instance:
    digest: str
    signature: str
    runs: dict[str, _Seat] = field(default_factory=dict)
    metrics: dict[str, Any] = field(default_factory=dict)

    def clear_if_unsampled(self) -> None:
        if not any(seat.sampled_at for seat in self.runs.values()):
            self.metrics.clear()


def _identity(req: StartRunRequest, code: str, digest: str) -> str:
    # Local run IDs change after a restart. Assignment epochs and task versions do not.
    key = f"{req.taskId}/{req.assignmentId}/{req.assignmentEpoch}/{req.taskVersion}/{code}"
    # A replaced artifact must not wait behind reservations for weights no longer installed.
    return f"{digest}:{hashlib.sha256(key.encode()).hexdigest()}"


_METRICS = (
    "provider",
    "loadCount",
    "calls",
    "failures",
    "waiting",
    "inFlight",
    "queueP95Ms",
    "inferenceP95Ms",
    "throughputFps",
)


class ModelAdmission:
    """One seat per (run, model code). Disk work happens before atomic reservation."""

    def __init__(self, settings: Settings) -> None:
        self._registry = ModelRegistry(settings.effective_models_dir())
        self._max_tasks = settings.max_workers
        self._policy = InferencePolicy(version=0)
        self._instances: dict[str, _Instance] = {}
        self._protected: dict[str, set[str]] = {}
        self._recover_until = 0.0

    async def installed(self) -> set[str]:
        try:
            async with asyncio.timeout(5):
                entries = await asyncio.to_thread(self._registry.scan)
        except (TimeoutError, OSError) as exc:
            raise UpstreamError("Model inventory unavailable") from exc
        return {item.manifest.modelCode for item in entries}

    async def resolve(self, request: StartRunRequest) -> ModelPlan:
        if not request.streamUrl:
            return {}
        try:
            spec = ParsedTaskSpec.model_validate(request.spec)
        except (ValidationError, TypeError):
            return {}  # The Worker reports invalid specifications through its normal exit path.
        try:
            async with asyncio.timeout(5):
                return await asyncio.to_thread(self._resolve, spec)
        except ModelResolutionLimit as exc:
            raise UpstreamError(
                "Model selection exceeded its search budget. Specify model codes."
            ) from exc
        except (TimeoutError, OSError) as exc:
            raise UpstreamError("Model resolution unavailable") from exc

    def _resolve(self, spec: ParsedTaskSpec) -> ModelPlan:
        result: ModelPlan = {}
        for model in self._registry.resolve_bindings(spec.scenarios):
            if model is None:
                return {}  # Do not reserve a subset. Worker reports MODEL_MISSING.
            signature = model.signature
            existing = result.get(model.manifest.modelCode)
            if existing and existing != (model.sha256, signature):
                raise ConflictError("Bindings selected incompatible versions of one model")
            result[model.manifest.modelCode] = (model.sha256, signature)
        return result

    def _current(self, code: str) -> set[str]:
        entry = self._instances.get(code)
        return {seat.identity for seat in entry.runs.values()} if entry else set()

    def _expire(self) -> None:
        if self._recover_until and monotonic() >= self._recover_until:
            for code in tuple(self._protected):
                self._protected[code].intersection_update(self._current(code))
                self._trim(code)
            self._recover_until = 0.0

    def _trim(self, code: str) -> None:
        if len(self._protected.get(code, ())) <= self._policy.limit(code):
            self._protected.pop(code, None)

    def apply(self, policy: InferencePolicy, installed: set[str]) -> None:
        self._expire()
        previous = self._policy
        if policy.version == previous.version:
            if (policy.defaultLimit, policy.overrides) != (
                previous.defaultLimit,
                previous.overrides,
            ):
                raise ConflictError("Different inference settings for the same version")
            return  # An acknowledgement retry must not resurrect a released seat.
        if policy.version < previous.version:
            raise ConflictError("Inference policy is out of date")
        unknown = policy.overrides.keys() - installed - self._instances.keys()
        cold = previous.version == 0 and not self._instances
        if unknown and not cold:
            raise BadRequestError("Unknown model override")
        protected = {code: set(ids) for code, ids in policy.protected.items() if ids}
        for code in self._instances.keys() | self._protected.keys() | protected.keys():
            occupied = self._current(code)
            submitted = protected.get(code, set())
            if cold:
                if len(submitted) > self._max_tasks:
                    raise BadRequestError("Too many recovery reservations")
                continue
            # A delayed policy update can race a handover even after Agent validation.
            recovering = self._protected.get(code, set())
            if len(recovering) > policy.limit(code) and not recovering.issubset(occupied):
                raise ConflictError("Model recovery in progress. Refresh before applying limits.")
            needed = occupied if len(occupied) > policy.limit(code) else set()
            if submitted != needed:
                raise ConflictError("Model occupancy changed. Refresh before applying limits.")
        self._policy = policy
        self._protected = protected
        self._recover_until = monotonic() + RECOVERY_SECONDS if cold and protected else 0
        for code in tuple(protected):
            self._trim(code)

    def reserve(self, request: StartRunRequest, resolved: ModelPlan) -> dict[str, str]:
        self._expire()
        run_id = str(request.runId)
        pending: dict[str, tuple[_Instance, _Seat]] = {}
        for code, (digest, signature) in resolved.items():
            instance = self._instances.get(code) or _Instance(digest, signature)
            if (instance.digest, instance.signature) != (digest, signature):
                raise ConflictError(f"Model {code} changed. Drain the previous instance first.")
            identity = _identity(request, code, digest)
            if run_id in instance.runs:
                continue
            if identity in self._current(code):
                raise ConflictError("This task version already uses the model")
            protected = self._protected.get(code, set())
            if protected and not instance.runs:
                protected = {key for key in protected if key.startswith(digest + ":")}
            occupied = self._current(code) | protected
            limit = self._policy.limit(code)
            if len(occupied) >= limit and identity not in protected:
                raise RuntimeDomainError(
                    RuntimeErrorCode.MODEL_CAPACITY_EXCEEDED,
                    f"模型 {code} 已满（{len(occupied)}/{limit}），请释放名额或提高上限后重启任务",
                    status_code=503,
                )
            pending[code] = instance, _Seat(identity)
        for code, (instance, seat) in pending.items():
            if code in self._protected and not instance.runs:
                self._protected[code] = {
                    key for key in self._protected[code] if key.startswith(instance.digest + ":")
                }
                self._trim(code)
            instance.runs[run_id] = seat
            self._instances[code] = instance
        return {code: info[0] for code, info in resolved.items()}

    def release(self, run_id: str, *, handover: bool = False) -> None:
        self._expire()
        for code, instance in list(self._instances.items()):
            seat = instance.runs.pop(run_id, None)
            if seat and code in self._protected:
                if handover:
                    if not self._recover_until:
                        self._recover_until = monotonic() + RECOVERY_SECONDS
                else:
                    self._protected[code].discard(seat.identity)
                    self._trim(code)
            if not instance.runs:
                self._instances.pop(code)
            elif seat:
                instance.clear_if_unsampled()

    def update(self, run_id: str, msg: dict[str, Any]) -> None:
        models = msg.get("models")
        if not isinstance(models, list):
            return
        if not models:
            for instance in self._instances.values():
                if run_id in instance.runs:
                    instance.runs[run_id].bindings.clear()
                    instance.runs[run_id].sampled_at = None
                    instance.clear_if_unsampled()
            return
        for sample in models:
            if not isinstance(sample, dict):
                continue
            item = self._instances.get(str(sample.get("modelCode")))
            if item is None or sample.get("sha256") != item.digest or run_id not in item.runs:
                continue
            seat = item.runs[run_id]
            seat.sampled_at = utc_now_iso()
            seat.bindings = sample.get("bindings") or []
            item.metrics = {k: sample.get(k) for k in _METRICS}

    def snapshot(self, statuses: list[RunStatus], installed: set[str]) -> dict[str, Any]:
        self._expire()
        runs = {s.runId: s for s in statuses if s.actualState in NON_TERMINAL_RUN_STATES}
        instances = []
        for code, instance in sorted(self._instances.items()):
            limit = self._policy.limit(code)
            count = len(self._current(code) | self._protected.get(code, set()))
            members = []
            for run_id, seat in instance.runs.items():
                if (s := runs.get(run_id)) is None:
                    continue
                members.append(
                    {
                        "runId": run_id,
                        "taskId": s.taskId,
                        "assignmentId": s.assignmentId,
                        "taskVersion": s.taskVersion,
                        "assignmentEpoch": s.assignmentEpoch,
                        "identity": seat.identity,
                        "pid": s.pid,
                        "actualState": s.actualState,
                        "phase": s.phase,
                        "bindings": seat.bindings,
                        "sampledAt": seat.sampled_at,
                    }
                )
            instances.append(
                {
                    "modelCode": code,
                    "sha256": instance.digest,
                    "limit": limit,
                    "occupied": count,
                    "availableSlots": max(0, limit - count),
                    "runs": members,
                    **{k: instance.metrics.get(k) for k in _METRICS},
                }
            )
        return {
            "sampledAt": utc_now_iso(),
            "maxTasks": self._max_tasks,
            "occupied": len(runs),
            "availableSlots": max(0, self._max_tasks - len(runs)),
            "policy": {
                **self._policy.model_dump(),
                "protected": {code: sorted(ids) for code, ids in self._protected.items()},
            },
            "installedModels": sorted(installed),
            "instances": instances,
        }
