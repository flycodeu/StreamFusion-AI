from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Event, current_thread
from unittest.mock import Mock

import psutil

from app.config.settings import Settings
from app.resources import gpu, processes
from app.resources.service import Resources


def test_background_producer_is_shared_and_failures_expire_health(tmp_path, monkeypatch) -> None:
    sampler = Resources(Settings(_env_file=None, work_dir=tmp_path), interval_seconds=0.1)
    entered, release, failure = Event(), Event(), Event()
    calls = []

    def collect():
        calls.append(current_thread())
        entered.set()
        assert release.wait(3)
        if len(calls) > 1:
            failure.set()
            raise OSError("test probe failed")
        return {"runtimeHealthy": True, "history": [{}]}

    monkeypatch.setattr(sampler._collector, "collect", collect)
    sampler.start()
    try:
        assert entered.wait(2)
        sampler.start()
        with ThreadPoolExecutor(max_workers=8) as pool:
            requests = [pool.submit(sampler.sample, True) for _ in range(8)]
            release.set()
            replies = [request.result(timeout=3) for request in requests]
        assert all(reply is replies[0] for reply in replies)
        assert replies[0]["runtimeHealthy"] is True
        assert failure.wait(2)
        with sampler._published:
            assert sampler._published.wait_for(lambda: sampler._failed, timeout=1)
        assert sampler.latest_runtime_healthy() is None
        assert sampler.sample()["samplingError"]
        assert len(set(calls)) == 1
    finally:
        release.set()
        sampler.stop()
    assert not calls[0].is_alive()


def test_discovery_reuses_socket_scan_but_refreshes_process_measurements(monkeypatch) -> None:
    sockets = Mock(return_value=({"listen": 2}, {}))
    read = Mock(side_effect=lambda targets: [{"window": read.call_count}])
    discover = Mock(return_value=[])
    monkeypatch.setattr(processes, "_socket_inventory", sockets)
    monkeypatch.setattr(processes, "_discover", discover)
    monkeypatch.setattr(processes, "_read_processes", read)
    inventory = processes.ProcessInventory()
    assert inventory.sample(8101) != inventory.sample(8101)
    sockets.assert_called_once()
    discover.assert_called_once()
    inventory.refresh_after = 0
    inventory.sample(8101)
    assert sockets.call_count == 2 and read.call_count == 3


def test_incomplete_gpu_memory_and_disappearing_disk_keep_unknown(monkeypatch) -> None:
    from app.resources import collector

    assert (
        gpu.summarize([{"usedMiB": 100, "totalMiB": 200}, {"totalMiB": 900}])["vramPercent"] is None
    )
    monkeypatch.setattr(psutil, "disk_io_counters", lambda: None)
    read, write, baseline, _ = collector._collect_disk_io((100, 200), 1)
    assert (read, write, baseline) == (None, None, None)


def test_partial_environment_probe_preserves_full_expiry(tmp_path: Path, monkeypatch) -> None:
    from app.environment import service
    from app.environment.discovery.records import Observation

    probes = {
        key: Mock(return_value=Observation(key, "在线", "test", key=key)) for key in ("a", "b")
    }
    clock = [10.0]
    monkeypatch.setattr(service, "perf_counter", lambda: clock[0])
    monkeypatch.setattr(service, "_probe_specs", lambda config: list(probes.items()))
    env = service.Environment(Settings(_env_file=None, work_dir=tmp_path), persist=False)
    env.sample()
    clock[0] = 55
    env.sample(only="b")
    clock[0] = 72
    env.sample()
    assert [p.call_count for p in probes.values()] == [2, 3]


def test_windows_zlm_discovery_reads_only_matching_process_arguments(tmp_path, monkeypatch) -> None:
    from app.environment.discovery import zlm_paths

    other = Mock(info={"name": "python.exe"})
    zlm = Mock(info={"name": "MediaServer.exe"})
    zlm.cmdline.return_value = ["MediaServer", "-c", "config.ini"]
    zlm.cwd.return_value = str(tmp_path)
    all_processes = Mock(return_value=[other, zlm])
    monkeypatch.setattr(psutil, "process_iter", all_processes)
    assert zlm_paths.windows_instances() == [tmp_path / "config.ini"]
    all_processes.assert_called_once_with(["name"])
    other.cmdline.assert_not_called()
    other.exe.assert_not_called()
