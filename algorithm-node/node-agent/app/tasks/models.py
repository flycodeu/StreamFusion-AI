"""Django ORM models for node-agent MySQL task, run, history, and platform-source tables."""

from __future__ import annotations

from django.db import models

from app.tasks.local.models import LocalTask

__all__ = [
    "InferencePolicy",
    "LocalTask",
    "PlatformSource",
    "TaskConfig",
    "TaskHistoryRecord",
    "TaskRun",
]


class InferencePolicy(models.Model):
    """One confirmed node policy, plus a durable intent while a reply is outstanding."""

    id = models.PositiveSmallIntegerField(primary_key=True, default=1)
    version = models.PositiveBigIntegerField(default=0)
    default_limit = models.PositiveSmallIntegerField(default=5)
    overrides = models.JSONField(default=dict)
    protected = models.JSONField(default=dict)
    pending = models.JSONField(default=dict)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        db_table = "node_inference_policy"
        verbose_name = "推理配置"
        verbose_name_plural = "推理配置"


class PlatformSource(models.Model):
    source_key = models.CharField(max_length=64, primary_key=True)
    node_id = models.CharField(max_length=128)
    address = models.CharField(max_length=512)
    first_connected_at = models.DateTimeField()
    last_sync_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "platform_source"
        verbose_name = "平台来源"
        verbose_name_plural = "平台来源"
        indexes = [
            models.Index(
                fields=["-first_connected_at", "source_key"],
                name="idx_platform_source_conn",
            )
        ]


class TaskConfig(models.Model):
    assignment_id = models.CharField(max_length=64)
    version = models.BigIntegerField()
    task_id = models.CharField(max_length=64)
    instance = models.CharField(max_length=64, db_index=True)
    digest = models.CharField(max_length=64)
    spec = models.TextField()
    created_at = models.DateTimeField(auto_now_add=True)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        db_table = "task_config"
        verbose_name = "任务收件箱"
        verbose_name_plural = "任务收件箱"
        constraints = [
            models.UniqueConstraint(
                fields=["assignment_id", "version"],
                name="uq_task_config_assign_ver",
            )
        ]
        indexes = [
            models.Index(fields=["task_id"], name="idx_task_config_task_id"),
        ]


class TaskRun(models.Model):
    assignment_id = models.CharField(max_length=64)
    version = models.BigIntegerField()
    task_id = models.CharField(max_length=64)
    epoch = models.BigIntegerField()
    sha256 = models.CharField(max_length=64)
    instance = models.CharField(max_length=64, db_index=True)
    run_id = models.CharField(max_length=128, db_index=True)
    actual_state = models.CharField(max_length=32)
    phase = models.CharField(max_length=32)
    worker_pid = models.IntegerField(null=True, blank=True)
    lease_until = models.CharField(max_length=64, null=True, blank=True)
    last_renewed_at = models.FloatField(default=0.0)
    reason_code = models.CharField(max_length=64, null=True, blank=True)
    message = models.CharField(max_length=512, null=True, blank=True)
    reported_running = models.BooleanField(default=False)
    reported_terminal = models.BooleanField(default=False)
    updated_at = models.DateTimeField()

    class Meta:
        db_table = "task_run"
        verbose_name = "任务运行状态"
        verbose_name_plural = "任务运行状态"
        constraints = [
            models.UniqueConstraint(
                fields=["assignment_id", "version"],
                name="uq_task_run_assign_ver",
            )
        ]


class TaskHistoryRecord(models.Model):
    source = models.CharField(max_length=64)
    assignment_id = models.CharField(max_length=64)
    version = models.BigIntegerField()
    task_id = models.CharField(max_length=64)
    epoch = models.BigIntegerField()
    digest = models.CharField(max_length=64)
    spec = models.TextField()
    received_at = models.DateTimeField()
    state = models.CharField(max_length=32)
    stopped_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "task_history"
        verbose_name = "平台任务执行记录"
        verbose_name_plural = "平台任务执行记录"
        constraints = [
            models.UniqueConstraint(
                fields=["source", "assignment_id", "version"],
                name="uq_task_history_src_assign_ver",
            )
        ]
        indexes = [
            models.Index(
                fields=["-received_at", "source", "assignment_id", "version"],
                name="idx_task_history_received",
            ),
            models.Index(fields=["task_id"], name="idx_task_history_task_id"),
        ]
