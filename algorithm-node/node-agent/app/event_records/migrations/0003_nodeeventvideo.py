import django.db.models.deletion
from django.db import migrations, models


class Migration(migrations.Migration):
    dependencies = [
        ("event_records", "0002_result_revisions"),
    ]

    operations = [
        migrations.CreateModel(
            name="NodeEventVideo",
            fields=[
                (
                    "event",
                    models.OneToOneField(
                        on_delete=django.db.models.deletion.CASCADE,
                        primary_key=True,
                        related_name="video",
                        serialize=False,
                        to="event_records.nodeeventrecord",
                    ),
                ),
                ("evidence_id", models.CharField(max_length=36, unique=True)),
                ("manifest", models.JSONField()),
                ("missing_reason", models.CharField(blank=True, default="", max_length=64)),
                ("bucket", models.CharField(max_length=128)),
                ("state", models.CharField(max_length=16)),
                ("retry_count", models.PositiveSmallIntegerField(default=0)),
                ("next_retry_at", models.DateTimeField(null=True)),
                ("last_error", models.CharField(blank=True, default="", max_length=64)),
                ("created_at", models.DateTimeField(auto_now_add=True)),
                ("acked_at", models.DateTimeField(null=True)),
            ],
            options={
                "db_table": "node_event_video",
                "verbose_name": "节点事件录像",
                "verbose_name_plural": "节点事件录像",
                "indexes": [
                    models.Index(fields=["state", "next_retry_at"], name="idx_evt_video_outbox")
                ],
            },
        ),
    ]
