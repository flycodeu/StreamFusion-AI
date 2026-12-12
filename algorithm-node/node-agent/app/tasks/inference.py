"""Persist node-local inference limits and reconcile confirmed Runtime policy revisions."""

from __future__ import annotations

import json
import logging
from threading import Lock
from typing import Annotated, Any

from django.contrib.admin.models import CHANGE, LogEntry
from django.db import transaction
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from app.core.errors import BadRequestError, ConflictError
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.db import db_session
from app.tasks.models import InferencePolicy

AUDIT = logging.getLogger("streamfusion.audit")
# Agent owns the work directory exclusively. Never hold a DB transaction over HTTP.
_POLICY_LOCK = Lock()
Limit = Annotated[int, Field(ge=1, le=256, strict=True)]
Code = Annotated[str, Field(pattern=r"^[a-zA-Z0-9_.-]{1,64}$")]
Identity = Annotated[str, Field(pattern=r"^[0-9a-f]{64}:[0-9a-f]{64}$")]


class PolicyUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: int = Field(ge=0, le=2**63 - 1, strict=True)
    defaultLimit: Limit
    overrides: dict[Code, Limit] = Field(max_length=256)


class Policy(PolicyUpdate):
    protected: dict[Code, Annotated[list[Identity], Field(max_length=256)]] = Field(
        default_factory=dict, max_length=256
    )

    def public(self) -> dict[str, Any]:
        return self.model_dump(exclude={"protected"})


def _confirmed(row: InferencePolicy) -> Policy:
    return Policy(
        version=row.version,
        defaultLimit=row.default_limit,
        overrides=row.overrides,
        protected=row.protected,
    )


def _active(snapshot: dict[str, Any]) -> Policy:
    try:
        return Policy.model_validate(snapshot.get("policy"))
    except ValidationError:
        raise RuntimeUnavailable("invalid Runtime inference policy") from None


def _current() -> InferencePolicy:
    return InferencePolicy.objects.filter(pk=1).first() or InferencePolicy()


def _confirm(row: InferencePolicy, active: Policy) -> None:
    # The Runtime removes released identities even when the configuration version is unchanged.
    if row.version == active.version:
        # A lost update may never have reached Runtime. Retire released reservations but keep
        # the staged revision so a second save can supersede it without reusing its version.
        if row.protected != active.protected:
            row.protected = active.protected
            row.save(update_fields=["protected", "updated_at"])
        return
    row.version = active.version
    row.default_limit = active.defaultLimit
    row.overrides = active.overrides
    row.protected = active.protected
    row.pending = {}
    row.save()


def _reconcile(row: InferencePolicy, rt: RuntimeClient, snapshot: dict[str, Any]) -> dict[str, Any]:
    active = _active(snapshot)
    saved = _confirmed(row)
    if row.pending:
        proposed = Policy.model_validate(row.pending)
        if active.public() == proposed.public():
            _confirm(row, active)
            return snapshot
    if active.version < saved.version:
        snapshot = rt.apply_inference_policy(saved.model_dump())
        active = _active(snapshot)
    if active.public() != saved.public():
        raise RuntimeUnavailable("Runtime inference policy version conflict")
    _confirm(row, active)
    return snapshot


def ensure_inference_policy(rt: RuntimeClient) -> None:
    """Fence starts until a restarted Runtime has the last confirmed limits."""
    with _POLICY_LOCK, db_session():
        row = _current()
        if row.version or row.pending:
            try:
                _reconcile(row, rt, rt.inference_snapshot())
            except RuntimeRejected as exc:
                # A policy sync failure must never trigger the node-capacity cooldown.
                raise RuntimeUnavailable("Runtime policy synchronization failed") from exc


def _next_policy(change: PolicyUpdate, snapshot: dict[str, Any]) -> Policy:
    installed = set(snapshot.get("installedModels", []))
    if change.overrides.keys() - installed:
        raise BadRequestError("仅可为本节点已安装的模型设置上限，请刷新后重试")
    protected: dict[str, list[str]] = {}
    for instance in snapshot.get("instances", []):
        code = instance["modelCode"]
        limit = change.overrides.get(code, change.defaultLimit)
        identities = {run["identity"] for run in instance["runs"]}
        if len(identities) > limit:
            protected[code] = sorted(identities)
    # During cold recovery the original tasks have not necessarily rejoined yet. Changing
    # another model must not silently remove their right to resume under a reduced limit.
    for code, original in _active(snapshot).protected.items():
        limit = change.overrides.get(code, change.defaultLimit)
        if len(original) > limit and not set(original).issubset(protected.get(code, [])):
            raise ConflictError("模型任务正在恢复，请稍后刷新再保存")
    return Policy(
        version=change.version + 1,
        defaultLimit=change.defaultLimit,
        overrides=change.overrides,
        protected=protected,
    )


def _stage(row: InferencePolicy, next_policy: Policy, actor: int) -> None:
    with transaction.atomic():
        before = _confirmed(row).public()
        row.pending = next_policy.model_dump()
        row.save()
        message = json.dumps(
            {"before": before, "requested": next_policy.public()}, ensure_ascii=False
        )
        LogEntry.objects.log_actions(actor, [row], CHANGE, message)
    AUDIT.info("action=inference.change actor=%s version=%s", actor, next_policy.version)


def _response(
    row: InferencePolicy, snapshot: dict[str, Any] | None, error: str | None = None
) -> dict[str, Any]:
    saved = Policy.model_validate(row.pending) if row.pending else _confirmed(row)
    applied = snapshot is not None and saved.public() == _active(snapshot).public()
    if not applied and row.pending and not error:
        error = "Runtime 尚未确认新配置，请核对生效版本后重新保存"
    return {
        "savedPolicy": saved.public(),
        "runtime": snapshot,
        "applied": applied,
        "error": error,
    }


def inference_status(rt: RuntimeClient) -> dict[str, Any]:
    row = _current()
    try:
        snapshot = rt.inference_snapshot()
        _active(snapshot)
    except RuntimeUnavailable:
        return _response(row, None, "Runtime 暂不可用，无法核实生效版本")
    return _response(row, snapshot)


def save_policy(rt: RuntimeClient, change: PolicyUpdate, actor: int) -> dict[str, Any]:
    with _POLICY_LOCK:
        row = _current()
        snapshot = _reconcile(row, rt, rt.inference_snapshot())
        if change.version != row.pending.get("version", row.version):
            raise ConflictError("推理配置已被修改，请刷新后重试")
        if change.model_dump() == _confirmed(row).public():
            return _response(row, snapshot)
        proposed = _next_policy(change, snapshot)
        previous_pending = row.pending
        _stage(row, proposed, actor)
        try:
            snapshot = rt.apply_inference_policy(proposed.model_dump())
        except RuntimeRejected as exc:
            # Rejecting this request does not resolve a previous request whose reply was lost.
            row.pending = previous_pending
            row.save(update_fields=["pending", "updated_at"])
            if exc.status == 409:
                raise ConflictError("模型占用或版本发生变化，请刷新后重新确认") from None
            raise
        except RuntimeUnavailable:
            # A lost response is not proof of failure. Check before any retry.
            try:
                snapshot = rt.inference_snapshot()
            except RuntimeUnavailable:
                return _response(row, None, "已保存，等待 Runtime 确认是否生效")
        active = _active(snapshot)
        if active.public() != proposed.public():
            return _response(row, snapshot, "Runtime 尚未确认，正在核对生效版本")
        _confirm(row, active)
        return _response(row, snapshot)
