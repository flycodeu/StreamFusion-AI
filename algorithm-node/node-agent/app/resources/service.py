import logging
import time
from threading import Condition, Event, Lock, Thread
from typing import Any

from app.config.settings import Settings
from app.resources.snapshot import SnapshotCollector

LOG = logging.getLogger("streamfusion.resources")
# The GPU probe can take 4 s and Runtime health another 0.5 s.
_SAMPLE_WAIT = 6.0


class Resources:
    def __init__(self, config: Settings, interval_seconds: float = 3.0) -> None:
        self.interval_seconds = interval_seconds
        self._collector = SnapshotCollector(config)
        self._published = Condition()
        self._collect_lock = Lock()
        self._stop = Event()
        self._thread: Thread | None = None
        self._last = 0.0
        self._failed = False
        self._result: dict[str, Any] = {}

    def start(self) -> None:
        with self._published:
            if self._thread is not None and self._thread.is_alive():
                if self._stop.is_set():
                    raise RuntimeError("资源采样线程仍在停止")
                return
            self._stop.clear()
            self._thread = Thread(target=self._loop, name="node-resources-sampler", daemon=True)
            self._thread.start()

    def stop(self) -> None:
        with self._published:
            self._stop.set()
            thread = self._thread
            self._published.notify_all()
        if thread is not None:
            thread.join(timeout=_SAMPLE_WAIT)

    def _loop(self) -> None:
        while not self._stop.is_set():
            try:
                self._collect_once(self._result)
            except Exception as exc:
                LOG.warning("Resource sampling failed error=%s", type(exc).__name__)
                with self._published:
                    self._failed = True
                    self._published.notify_all()
            self._stop.wait(self.interval_seconds)

    def _collect_once(self, seen: dict[str, Any]) -> dict[str, Any]:
        with self._collect_lock:
            if self._result is not seen:
                return self._result
            result = self._collector.collect()
            with self._published:
                self._result, self._last, self._failed = result, time.monotonic(), False
                self._published.notify_all()
            return result

    def latest_runtime_healthy(self) -> bool | None:
        with self._published:
            if self._failed or time.monotonic() - self._last > self.interval_seconds + _SAMPLE_WAIT:
                return None
            return self._result.get("runtimeHealthy")

    def latest_snapshot(self) -> dict[str, Any]:
        with self._published:
            if self._failed or not self._result:
                return {}
            if time.monotonic() - self._last > max(15.0, self.interval_seconds + _SAMPLE_WAIT):
                return {}
            return dict(self._result)

    def sample(self, force: bool = False) -> dict[str, Any]:
        with self._published:
            seen = self._result
            age = time.monotonic() - self._last
            if self._thread is not None and self._thread.is_alive():
                # All web requests read from the same periodic producer.
                max_age = self.interval_seconds if force else self.interval_seconds + _SAMPLE_WAIT
                if seen and age < max_age and not self._failed:
                    return seen
                self._published.wait_for(
                    lambda: self._result is not seen or self._failed or self._stop.is_set(),
                    timeout=_SAMPLE_WAIT,
                )
                if self._result is not seen:
                    return self._result
                return {
                    **seen,
                    "runtimeHealthy": None,
                    "samplingError": "采样尚未更新，请查看 Agent 日志",
                }
            if seen and not force and age < 15.0:
                return seen
        # Standalone callers have no background producer. Coalesce concurrent reads.
        return self._collect_once(seen)
