"""Ensure only recent dropped business observations reach operational guidance."""

from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from app.sampling.frame_limit import FrameLimit
from app.worker.inference_metrics import RunMetrics
from tests.test_shared_inference import KEY, _binding


def test_recent_drops_decay_across_renewals_and_reset_after_a_shutdown(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    start = datetime.now(UTC)
    now = start

    class Clock:
        @staticmethod
        def now(tz: Any = None) -> datetime:
            return now

    monkeypatch.setattr("app.worker.inference_metrics.datetime", Clock)
    stats = RunMetrics({"a": _binding(), "b": _binding()})

    def sample(second: int, left: int = 0) -> tuple[int, int]:
        nonlocal now
        now = start + timedelta(seconds=second)
        windows = [(start + timedelta(seconds=left), now + timedelta(seconds=45))]
        stats.frame("camera", windows)
        a, b = stats.snapshot(windows)[KEY]
        assert not b["recentReplaced"] and not b["recentExpired"]
        return a["recentReplaced"], a["recentExpired"]

    assert sample(5) == (0, 0)  # startup wait is not queue pressure
    stats.dropped(("a",), expired=False)
    stats.dropped((), expired=False)  # tracking only
    assert sample(30) == (1, 0)
    stats.dropped(("a",), expired=True)
    assert sample(45, 24) == (1, 1)
    assert sample(66, 40) == (0, 1)
    assert sample(75, 71) == (0, 0)
    a = stats.snapshot([])[KEY][0]
    assert (a["replaced"], a["expired"]) == (1, 1)


def test_reconnect_frame_target_and_next_trigger_clear_recent_pressure() -> None:
    start = datetime.now(UTC) - timedelta(seconds=1)
    windows = [(start, start + timedelta(seconds=45))]
    stats = RunMetrics({"a": _binding()})
    limit = FrameLimit(windows[0], 1, ["a"])
    stats.frame("s1", windows, limit)
    stats.dropped(("a",), expired=False)
    assert stats.snapshot(windows)[KEY][0]["recentReplaced"] == 1
    stats.frame("s2", windows, limit)
    assert not stats.snapshot(windows)[KEY][0]["recentReplaced"]
    stats.dropped(("a",), expired=True)
    stats.frame("s2", windows, FrameLimit(windows[0], 1, ["a"]))
    assert not stats.snapshot(windows)[KEY][0]["recentExpired"]
    stats.frame("s2", windows, limit)
    stats.dropped(("a",), expired=False)
    limit.observed("a")
    row = stats.snapshot(windows)[KEY][0]
    assert not row["inWindow"] and not row["recentReplaced"]
    assert (row["replaced"], row["expired"]) == (2, 1)
