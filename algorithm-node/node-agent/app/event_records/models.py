"""Django ORM models for durable node event outbox and SeaweedFS dual-image records."""

from __future__ import annotations

from django.db import models


class NodeEventRecord(models.Model):
    event_id = models.CharField(max_length=36, primary_key=True)
    source_type = models.CharField(max_length=16, default="PLATFORM")
    assignment_id = models.CharField(max_length=64)
    task_version = models.BigIntegerField()
    run_id = models.CharField(max_length=128, db_index=True)
    origin_key = models.CharField(max_length=64, default="", blank=True)
    result_protocol = models.PositiveSmallIntegerField(default=1)
    result_revision = models.PositiveSmallIntegerField(default=1)
    result_metadata = models.JSONField(default=dict, blank=True)
    binding_id = models.CharField(max_length=64)
    scenario_code = models.CharField(max_length=64)
    subject_key = models.CharField(max_length=64, blank=True, default="")
    observed_at = models.DateTimeField()
    model_digest = models.CharField(max_length=64, blank=True, default="")
    confidence = models.FloatField(default=0.0)
    reason_code = models.CharField(max_length=64, blank=True, default="")
    save_raw_image = models.BooleanField(default=False)
    save_annotated_image = models.BooleanField(default=False)
    evidence_ref = models.CharField(max_length=36, null=True, blank=True)
    frozen_payload = models.TextField(null=True, blank=True)
    platform_state = models.CharField(max_length=24, default="PENDING_EVIDENCE")
    retry_count = models.IntegerField(default=0)
    next_retry_at = models.DateTimeField(null=True, blank=True)
    last_error = models.CharField(max_length=512, null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)
    acked_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "node_event_record"
        verbose_name = "节点事件记录"
        verbose_name_plural = "节点事件记录"
        indexes = [
            models.Index(fields=["platform_state", "next_retry_at"], name="idx_evt_rec_outbox"),
            models.Index(fields=["assignment_id", "task_version"], name="idx_evt_rec_assign"),
            models.Index(fields=["-observed_at"], name="idx_evt_rec_obs"),
            models.Index(
                fields=["origin_key", "result_protocol", "platform_state", "next_retry_at"],
                name="idx_evt_rec_destination",
            ),
        ]


class ResultRunOrigin(models.Model):
    """Immutable route and protocol of a platform run; survives fencing and inbox cleanup."""

    run_id = models.CharField(max_length=128, primary_key=True)
    source_key = models.CharField(max_length=64)
    instance = models.CharField(max_length=64)
    assignment_id = models.CharField(max_length=64)
    task_version = models.BigIntegerField()
    task_id = models.CharField(max_length=64)
    camera_id = models.CharField(max_length=64)
    epoch = models.BigIntegerField()
    protocol = models.PositiveSmallIntegerField()
    running_confirmed = models.BooleanField(default=False)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        db_table = "node_result_run_origin"


class NodeEventVideo(models.Model):
    """One immutable clip per alarm, with a separate upload and receipt lifecycle."""

    event = models.OneToOneField(
        NodeEventRecord, on_delete=models.CASCADE, primary_key=True, related_name="video"
    )
    evidence_id = models.CharField(max_length=36, unique=True)
    manifest = models.JSONField()
    missing_reason = models.CharField(max_length=64, blank=True, default="")
    bucket = models.CharField(max_length=128)
    state = models.CharField(max_length=16)
    retry_count = models.PositiveSmallIntegerField(default=0)
    next_retry_at = models.DateTimeField(null=True)
    last_error = models.CharField(max_length=64, blank=True, default="")
    created_at = models.DateTimeField(auto_now_add=True)
    acked_at = models.DateTimeField(null=True)

    class Meta:
        db_table = "node_event_video"
        verbose_name = "节点事件录像"
        verbose_name_plural = "节点事件录像"
        indexes = [models.Index(fields=["state", "next_retry_at"], name="idx_evt_video_outbox")]


class NodeEventImage(models.Model):
    image_id = models.CharField(max_length=36, primary_key=True)
    event = models.ForeignKey(
        NodeEventRecord,
        on_delete=models.CASCADE,
        related_name="images",
        db_column="event_id",
    )
    kind = models.CharField(max_length=24)
    staging_path = models.CharField(max_length=512)
    bucket = models.CharField(max_length=128)
    object_key = models.CharField(max_length=256)
    size_bytes = models.BigIntegerField()
    sha256 = models.CharField(max_length=64)
    storage_state = models.CharField(max_length=24, default="STAGED")
    retry_count = models.IntegerField(default=0)
    next_retry_at = models.DateTimeField(null=True, blank=True)
    last_error = models.CharField(max_length=512, null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)
    verified_at = models.DateTimeField(null=True, blank=True)
    reclaimed_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        db_table = "node_event_image"
        verbose_name = "节点事件图片"
        verbose_name_plural = "节点事件图片"
        constraints = [
            models.UniqueConstraint(fields=["event", "kind"], name="uq_node_evt_img_kind"),
        ]
        indexes = [
            models.Index(fields=["storage_state", "next_retry_at"], name="idx_evt_img_queue"),
        ]
