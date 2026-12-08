"""Django ORM model for node-local standalone tasks."""

from __future__ import annotations

from django.db import models


class LocalTask(models.Model):
    name = models.CharField(max_length=128)
    source_type = models.CharField(max_length=16, default="RTSP")
    source_display = models.CharField(max_length=512)
    source_encrypted = models.TextField()
    version = models.BigIntegerField(default=1)
    desired_state = models.CharField(max_length=16, default="STOPPED", db_index=True)
    config_json = models.TextField()
    created_at = models.DateTimeField(auto_now_add=True)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        app_label = "tasks"
        db_table = "local_task"
        verbose_name = "本地任务"
        verbose_name_plural = "本地任务"
        indexes = [
            models.Index(fields=["-updated_at", "id"], name="idx_local_task_updated"),
        ]
