"""A long post-roll must not block handover of other alarms or worker exit recovery."""

import json
from pathlib import Path

from app.worker.event_queue import PendingEventQueue


def test_post_roll_does_not_hide_new_alarms_or_final_receipts(tmp_path: Path) -> None:
    queue = PendingEventQueue(tmp_path)
    for i in range(101):
        queue.enqueue({"eventId": str(i), "videoPending": True})
    first = queue.list_pending(limit=100, include_intents=True)
    assert [item["eventId"] for item in first] == [str(i) for i in range(100)]
    queue.enqueue({"eventId": "new-image"})
    second = queue.list_pending(limit=100, include_intents=True)
    assert [item["eventId"] for item in second[:2]] == ["100", "new-image"]
    assert queue.ack("new-image")
    assert not queue.ack("100")
    queue.enqueue({"eventId": "100", "video": {"state": "READY"}})
    assert queue.list_pending(limit=1)[0]["eventId"] == "100"
    assert queue.ack("100")
    # With no further changes, keep retries stable for the Agent's per-page cache.
    assert queue.list_pending(limit=100) == queue.list_pending(limit=100) == first


def test_image_completion_is_offered_while_waiting_for_video(tmp_path: Path) -> None:
    queue = PendingEventQueue(tmp_path)
    queue.enqueue({"eventId": "earlier", "videoPending": True})
    summary = {"eventId": "new", "capturePending": True, "videoPending": True}
    queue.enqueue(summary)
    assert queue.list_pending(limit=2, include_intents=True)[1] == summary
    images = {"eventId": "new", "videoPending": True, "images": [{"imageId": "image"}]}
    queue.enqueue(images)
    assert queue.list_pending(limit=1) == [images]
    assert not queue.ack("new")


def test_full_page_can_defer_an_offered_post_roll_without_losing_its_receipt(
    tmp_path: Path,
) -> None:
    queue = PendingEventQueue(tmp_path, page_size=1)
    pending = {"eventId": "a", "runId": "run", "videoPending": True}
    folder = tmp_path / "run" / "a"
    folder.mkdir(parents=True)
    manifest = folder / "delivery.json"
    manifest.write_text(json.dumps(pending), encoding="utf-8")
    queue.enqueue(pending)
    assert queue.list_pending() == [pending]
    queue.enqueue({"eventId": "b"})
    assert queue.list_pending() == [{"eventId": "b"}]
    assert not queue.ack("a")
    assert manifest.exists()
    final = {"eventId": "a", "runId": "run", "video": {"state": "READY"}}
    manifest.write_text(json.dumps(final), encoding="utf-8")
    queue.enqueue(final)
    assert queue.ack("b")
    assert queue.list_pending() == [final]
    assert queue.ack("a")
    assert not manifest.exists()


def test_exit_refreshes_pending_receipts_beyond_the_disk_scan_limit(tmp_path: Path) -> None:
    queue = PendingEventQueue(tmp_path, page_size=2)
    for event_id in ("a", "b"):
        pending = {"eventId": event_id, "runId": "stopped", "videoPending": True}
        queue.enqueue(pending)
        folder = tmp_path / "stopped" / event_id
        folder.mkdir(parents=True)
        (folder / "delivery.json").write_text(json.dumps(pending), encoding="utf-8")
    # Recovery rewrites the interrupted manifests, making the unrelated backlog older.
    for i in range(6):
        other = {"eventId": str(i), "runId": "other"}
        folder = tmp_path / "other" / str(i)
        folder.mkdir(parents=True)
        (folder / "delivery.json").write_text(json.dumps(other), encoding="utf-8")
        queue.enqueue(other)
    queue.recover_finished_run("stopped")
    recovered = queue.list_pending()
    assert [item["eventId"] for item in recovered] == ["a", "b"]
    for item in recovered:
        assert item["video"]["errorCode"] == "VIDEO_INTERRUPTED"
        assert queue.ack(item["eventId"])
    remaining = set()
    while batch := queue.list_pending():
        for item in batch:
            assert queue.ack(item["eventId"])
            remaining.add(item["eventId"])
    assert remaining == {str(i) for i in range(6)}
