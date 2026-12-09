from typing import Any

from django.db import migrations, models


def bind_legacy_reports(apps: Any, schema_editor: Any) -> None:
    records = apps.get_model("event_records", "NodeEventRecord")
    history = apps.get_model("tasks", "TaskHistoryRecord")
    waiting = records.objects.filter(
        source_type="PLATFORM",
        origin_key="",
        platform_state__in=("PENDING_SEND", "PENDING_EVIDENCE"),
    )
    for aid, version in waiting.values_list("assignment_id", "task_version").distinct().iterator():
        keys = list(
            history.objects.filter(assignment_id=aid, version=version)
            .values_list("source", flat=True)
            .distinct()[:2]
        )
        rows = waiting.filter(assignment_id=aid, task_version=version)
        if len(keys) == 1 and keys[0]:
            rows.update(origin_key=keys[0])
        else:
            rows.update(platform_state="FAILED", last_error="ORIGINAL_PLATFORM_UNKNOWN")


class Migration(migrations.Migration):
    dependencies = [
        ("event_records", "0001_initial"),
        ("tasks", "0001_initial"),
    ]

    operations = [
        migrations.CreateModel(
            name="ResultRunOrigin",
            fields=[
                (
                    "run_id",
                    models.CharField(max_length=128, primary_key=True, serialize=False),
                ),
                ("source_key", models.CharField(max_length=64)),
                ("instance", models.CharField(max_length=64)),
                ("assignment_id", models.CharField(max_length=64)),
                ("task_version", models.BigIntegerField()),
                ("task_id", models.CharField(max_length=64)),
                ("camera_id", models.CharField(max_length=64)),
                ("epoch", models.BigIntegerField()),
                ("protocol", models.PositiveSmallIntegerField()),
                ("running_confirmed", models.BooleanField(default=False)),
                ("created_at", models.DateTimeField(auto_now_add=True)),
            ],
            options={
                "db_table": "node_result_run_origin",
            },
        ),
        migrations.AddField(
            model_name="nodeeventrecord",
            name="origin_key",
            field=models.CharField(blank=True, default="", max_length=64),
        ),
        migrations.AddField(
            model_name="nodeeventrecord",
            name="result_metadata",
            field=models.JSONField(blank=True, default=dict),
        ),
        migrations.AddField(
            model_name="nodeeventrecord",
            name="result_protocol",
            field=models.PositiveSmallIntegerField(default=1),
        ),
        migrations.AddField(
            model_name="nodeeventrecord",
            name="result_revision",
            field=models.PositiveSmallIntegerField(default=1),
        ),
        migrations.AddIndex(
            model_name="nodeeventrecord",
            index=models.Index(
                fields=["origin_key", "result_protocol", "platform_state", "next_retry_at"],
                name="idx_evt_rec_destination",
            ),
        ),
        migrations.RunPython(bind_legacy_reports, migrations.RunPython.noop),
    ]
