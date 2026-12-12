from typing import Any
from unittest.mock import Mock
from uuid import uuid4

import pytest

from app.platform.task_sync.source_health import SourceReporter
from app.platform.transport.client import PlatformClient


def _run() -> dict[str, Any]:
    at = "2026-12-12T00:00:00Z"
    return {
        "agentInstanceId": "current",
        "runId": str(uuid4()),
        "taskId": "991",
        "assignmentId": "244",
        "assignmentEpoch": 2,
        "taskVersion": 3,
        "actualState": "RUNNING",
        "firstObservedAt": at,
        "message": "private text",
        "sourceHealth": {
            "sourceState": "HEALTHY",
            "changedAt": at,
            "lastFrameAt": at,
            "lastObservedAt": at,
            "ignored": "private text",
        },
    }


def _client() -> Mock:
    client = Mock(spec=PlatformClient, instance="current")
    client.source_health.side_effect = lambda rows: {r["runId"] for r in rows}
    return client


def test_changes_are_independent_of_lease_and_frame_rate() -> None:
    reporter, client, run = SourceReporter(), _client(), _run()
    health = run["sourceHealth"]
    reporter.publish(client, [run], 1)
    health["lastFrameAt"] = "2026-12-12T00:00:01Z"
    reporter.publish(client, [run], 2)
    assert client.source_health.call_count == 1
    run["actualState"] = "RECONNECTING"
    health.update(
        sourceState="RECONNECTING",
        reasonCode="SOURCE_DISCONNECTED",
        interruptedAt="2026-12-12T00:00:02Z",
        changedAt="2026-12-12T00:00:02Z",
    )
    reporter.publish(client, [run], 3)
    reporter.publish(client, [run], 4)
    run["actualState"] = "RUNNING"
    health.update(
        sourceState="HEALTHY",
        reasonCode=None,
        recoveredAt="2026-12-12T00:00:04Z",
        changedAt="2026-12-12T00:00:04Z",
        lastFrameAt="2026-12-12T00:00:04Z",
    )
    reporter.publish(client, [run], 5)
    health["lastObservedAt"] = health["lastFrameAt"]
    reporter.publish(client, [run], 5.5)
    health["lastObservedAt"] = "2026-12-12T00:00:05Z"
    reporter.publish(client, [run], 6)
    reporter.publish(client, [run], 16)
    sent = [call.args[0][0] for call in client.source_health.call_args_list]
    assert [r["sourceState"] for r in sent] == [
        "HEALTHY",
        "RECONNECTING",
        "HEALTHY",
        "HEALTHY",
        "HEALTHY",
    ]
    assert [r["sequence"] for r in sent] == [1, 2, 3, 4, 5]
    assert sent[2]["lastObservedAt"] != sent[2]["recoveredAt"]
    assert sent[3]["lastObservedAt"] == sent[3]["recoveredAt"]
    assert sent[-1]["interruptedAt"] == health["interruptedAt"]
    assert "private text" not in str(sent)
    client.report.assert_not_called()


def test_initial_receipt_race_and_recovery_before_network_retry() -> None:
    reporter, client, run = SourceReporter(), _client(), _run()
    client.source_health.side_effect = [set(), {run["runId"]}, OSError(), {run["runId"]}]
    reporter.publish(client, [run], 0)
    reporter.publish(client, [run], 0.5)
    run["sourceHealth"].update(sourceState="RECONNECTING", interruptedAt="2026-12-12T00:00:01Z")
    with pytest.raises(OSError):
        reporter.publish(client, [run], 1)
    run["sourceHealth"].update(sourceState="HEALTHY", recoveredAt="2026-12-12T00:00:02Z")
    reporter.publish(client, [run], 2)
    last = client.source_health.call_args.args[0][0]
    assert last["sourceState"] == "HEALTHY"
    assert last["recoveredAt"] and last["interruptedAt"]
    assert last["sequence"] == 4


def test_only_active_current_platform_runs_sent_in_bounded_batches() -> None:
    reporter, client, run = SourceReporter(), _client(), _run()
    ignored = [
        {**run, "assignmentId": "local-1"},
        {**run, "agentInstanceId": "old"},
        {**run, "firstObservedAt": None},
        {**run, "actualState": "STOPPED"},
        {**run, "sourceHealth": None},
        {**run, "sourceHealth": {**run["sourceHealth"], "reasonCode": "invalid reason"}},
    ]
    valid = [_run() for _ in range(100)]
    reporter.publish(client, ignored + valid, 1)
    assert [len(c.args[0]) for c in client.source_health.call_args_list] == [64, 36]
    reporter.publish(client, ignored, 2)
    assert client.source_health.call_count == 2
    reporter.publish(client, [valid[0]], 3)
    assert client.source_health.call_count == 3
