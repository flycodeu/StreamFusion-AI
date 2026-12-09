import asyncio
from functools import partial
from unittest.mock import Mock

import pytest

from app.config.settings import Settings
from app.event_records.harvester import harvest_runtime_events
from app.event_records.models import NodeEventImage, NodeEventRecord, ResultRunOrigin
from app.event_records.polling import poll_events
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from tests.test_event_pipeline import _delivery


def test_idle_polls_back_off_and_resume_active_interval_after_progress(monkeypatch):
    intervals = []
    notify = Mock()
    steps = Mock(side_effect=[0, 0, 0, 0, 0, OSError(), 1, 0, 0])

    async def measure(seconds):
        intervals.append(seconds)
        if len(intervals) == 9:
            raise asyncio.CancelledError

    monkeypatch.setattr("app.event_records.polling.asyncio.sleep", measure)
    with pytest.raises(asyncio.CancelledError):
        asyncio.run(poll_events("node", steps, on_progress=notify))
    assert intervals == [0.1, 0.2, 0.4, 0.8, 1.0, 1.0, 0.1, 0.1, 0.2]
    notify.assert_called_once_with()


def test_registered_sender_consumes_wakeup_received_during_inflight_scan(monkeypatch):
    # An in-flight empty scan may complete after the collector signals a newly committed OPEN.
    monkeypatch.setattr("app.event_records.polling.ACTIVE_INTERVAL", 60.0)
    monkeypatch.setattr("app.event_records.polling.MAX_IDLE_INTERVAL", 60.0)

    async def run():
        loop = asyncio.get_running_loop()
        registered, wake = asyncio.Event(), asyncio.Event()
        calls = 0

        def step():
            nonlocal calls
            calls += 1
            if calls == 1:
                loop.call_soon_threadsafe(wake.set)
                return 0
            raise asyncio.CancelledError

        sender = asyncio.create_task(poll_events("node", step, registered=registered, wake=wake))
        await asyncio.sleep(0)
        assert calls == 0
        registered.set()
        with pytest.raises(asyncio.CancelledError):
            await asyncio.wait_for(sender, 2)
        assert calls == 2

    asyncio.run(run())


@pytest.mark.django_db
def test_identical_pending_capture_is_idle_but_late_image_and_failed_ack_are_retried(
    tmp_path, django_assert_num_queries
):
    runtime_dir = tmp_path / "evidence-staging"
    settings = Settings(_env_file=None, work_dir=tmp_path)
    delivery = _delivery(runtime_staging=runtime_dir, save_raw=False, raw_bytes=None)
    delivery["reservedImages"] = {item["kind"]: item["imageId"] for item in delivery["images"]}
    intent = {**delivery, "capturePending": True, "images": []}
    ResultRunOrigin.objects.create(
        run_id=delivery["runId"],
        source_key="here",
        instance="worker",
        assignment_id=delivery["assignmentId"],
        task_version=delivery["taskVersion"],
        task_id="1",
        camera_id="1",
        epoch=1,
        protocol=2,
    )
    runtime = Mock(spec=RuntimeClient)
    waiting = {}
    harvest = partial(
        harvest_runtime_events, settings, runtime, upload_images=False, waiting=waiting
    )
    runtime.list_pending_events.return_value = [intent]
    assert harvest() == 1
    with django_assert_num_queries(0):
        assert harvest() == 0
    runtime.ack_event.assert_not_called()
    assert NodeEventImage.objects.get().storage_state == "CAPTURING"
    runtime.list_pending_events.return_value = [delivery]
    runtime.ack_event.side_effect = [RuntimeUnavailable(), False, True]
    assert harvest() == 1
    assert NodeEventImage.objects.get().storage_state == "STAGED"
    with django_assert_num_queries(0):
        assert harvest() == 0
        assert harvest() == 1
    assert NodeEventRecord.objects.count() == 1
    assert waiting == {}
    assert runtime.ack_event.call_count == 3


@pytest.mark.django_db
def test_cached_event_with_changed_metadata_still_goes_through_conflict_handling(tmp_path):
    settings = Settings(_env_file=None, work_dir=tmp_path)
    delivery = _delivery(
        runtime_staging=tmp_path,
        save_raw=False,
        raw_bytes=None,
        save_annotated=False,
        ann_bytes=None,
    )
    delivery["assignmentId"] = "local-1"
    delivery["taskVersion"] = 1
    runtime = Mock(spec=RuntimeClient)
    harvest = partial(harvest_runtime_events, settings, runtime, upload_images=False, waiting={})
    runtime.list_pending_events.return_value = [delivery]
    runtime.ack_event.return_value = False
    assert harvest() == 1
    runtime.list_pending_events.return_value = [{**delivery, "taskVersion": True}]
    assert harvest() == 0
    runtime.ack_event.assert_called_once_with(delivery["eventId"])
    runtime.list_pending_events.return_value = [delivery]
    assert harvest() == 1
    runtime.list_pending_events.return_value = [{**delivery, "bindingId": "different"}]
    runtime.ack_event.return_value = True
    assert harvest() == 0
    assert NodeEventRecord.objects.get().binding_id == delivery["bindingId"]
    assert len(list((tmp_path / "event-quarantine").glob("*.json"))) == 1
