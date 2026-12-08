from __future__ import annotations

from datetime import UTC, datetime, timedelta

from app.events.engine import EventEngine, EvidencePolicy
from app.inference.types import BoundingBox
from app.sampling.scheduler import BindingSchedule, SamplingScheduler, is_in_windows
from app.scenes.base import SubjectJudgment
from app.scenes.roi import box_hits_regions


def test_media_time_sampling_left_closed_right_open_and_playback_speed_invariance() -> None:
    t0 = datetime(2026, 12, 6, 10, 0, 0, tzinfo=UTC)
    windows = [(t0, t0 + timedelta(seconds=60))]

    sched_a = SamplingScheduler([BindingSchedule("b1", 1.0), BindingSchedule("b5", 0.2)])
    sched_fast = SamplingScheduler([BindingSchedule("b1", 1.0), BindingSchedule("b5", 0.2)])

    # Empty observation window list explicitly means idle (outside window).
    assert not is_in_windows(t0, [])

    # 60s left-closed [0, 60) at 2fps frame stream -> b1 gets 60 samples, b5 gets 12 samples.
    counts_a = {"b1": 0, "b5": 0}
    counts_fast = {"b1": 0, "b5": 0}
    for i in range(120):
        pts = i * 0.5
        ts = t0 + timedelta(seconds=pts)
        d1 = sched_a.evaluate_frame(
            source_session_id="s1", pts_sec=pts, captured_at_utc=ts, windows=windows
        )
        d2 = sched_fast.evaluate_frame(
            source_session_id="s1", pts_sec=pts, captured_at_utc=ts, windows=windows
        )
        assert d1.due_bindings == d2.due_bindings
        for bid in d1.due_bindings:
            counts_a[bid] += 1
        for bid in d2.due_bindings:
            counts_fast[bid] += 1

    # Frame at pts=60.0s is right-open (excluded from [t0, t0+60s)).
    end_dec = sched_a.evaluate_frame(
        source_session_id="s1",
        pts_sec=60.0,
        captured_at_utc=t0 + timedelta(seconds=60),
        windows=windows,
    )
    assert end_dec.due_bindings == ()
    assert counts_a == {"b1": 60, "b5": 12}
    assert counts_fast == counts_a


def test_event_engine_2fps_hold_2s_triggers_on_fifth_frame_and_undetermined_breaks_streak() -> None:
    t0 = datetime(2026, 12, 6, 10, 0, 0, tzinfo=UTC)
    engine = EventEngine(assignment_id="9001", task_version=1, run_id="run-1")
    box = BoundingBox(100.0, 100.0, 220.0, 380.0)
    violation = [SubjectJudgment("track:1", "VIOLATION", "HELMET_NOT_WORN", 0.9, box)]
    undetermined = [SubjectJudgment("track:1", "UNDETERMINED", "HEAD_OCCLUDED", 0.9, box)]
    policy = EvidencePolicy(save_raw_image=True, save_annotated_image=True)

    # First two frames violate (0.0s, 0.5s), frame at 1.0s is UNDETERMINED -> resets streak!
    for idx, j in ((0, violation), (1, violation), (2, undetermined)):
        events = engine.process(
            binding_id="b1",
            scenario_code="helmet_missing",
            source_session_id="sess-1",
            frame_index=idx,
            pts_sec=idx * 0.5,
            observed_at_utc=t0 + timedelta(seconds=idx * 0.5),
            hold_seconds=2.0,
            cooldown_seconds=60.0,
            model_code="m1",
            model_sha256="a" * 64,
            judgments=j,
            evidence_policy=policy,
        )
        assert events == []

    # Fresh violation at t=1.5s triggers after continuous 2.0s (5th qualified frame at t=3.5s).
    triggered_at: list[float] = []
    for k in range(6):
        pts = 1.5 + k * 0.5
        events = engine.process(
            binding_id="b1",
            scenario_code="helmet_missing",
            source_session_id="sess-1",
            frame_index=3 + k,
            pts_sec=pts,
            observed_at_utc=t0 + timedelta(seconds=pts),
            hold_seconds=2.0,
            cooldown_seconds=60.0,
            model_code="m1",
            model_sha256="a" * 64,
            judgments=violation,
            evidence_policy=policy,
        )
        if events:
            triggered_at.append(pts)
    assert triggered_at == [3.5]


def test_empty_binding_regions_means_full_frame_and_exclude_overrides_include() -> None:
    box_outside_door = BoundingBox(10.0, 10.0, 60.0, 100.0)
    box_inside_door = BoundingBox(740.0, 300.0, 840.0, 420.0)
    box_inside_exclude = BoundingBox(580.0, 300.0, 680.0, 420.0)
    assert box_hits_regions(
        box_outside_door, [], hit_rule="BOTTOM_CENTER", frame_width=1280, frame_height=720
    )

    door_regions = [
        {
            "type": "INCLUDE",
            "points": [
                {"x": 0.4, "y": 0.3},
                {"x": 0.7, "y": 0.3},
                {"x": 0.7, "y": 0.8},
                {"x": 0.4, "y": 0.8},
            ],
        },
        {
            "type": "EXCLUDE",
            "points": [
                {"x": 0.45, "y": 0.5},
                {"x": 0.52, "y": 0.5},
                {"x": 0.52, "y": 0.65},
                {"x": 0.45, "y": 0.65},
            ],
        },
    ]
    assert not box_hits_regions(
        box_outside_door, door_regions, hit_rule="BOTTOM_CENTER", frame_width=1280, frame_height=720
    )
    assert box_hits_regions(
        box_inside_door, door_regions, hit_rule="BOTTOM_CENTER", frame_width=1280, frame_height=720
    )
    assert not box_hits_regions(
        box_inside_exclude,
        door_regions,
        hit_rule="BOTTOM_CENTER",
        frame_width=1280,
        frame_height=720,
    )
