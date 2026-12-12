"""Single background encoder with a bounded queue per evidence flow."""

import logging
from collections.abc import Callable
from queue import Empty, Full, Queue
from threading import Event, Thread

LOG = logging.getLogger(__name__)


class CaptureWorker:
    def __init__(self, *, max_pending: int = 1) -> None:
        self._jobs: Queue[Callable[[], object]] = Queue(maxsize=max(1, max_pending))
        self._closed = Event()
        self._thread: Thread | None = None

    def submit(self, job: Callable[[], object]) -> bool:
        if self._closed.is_set():
            return False
        if self._thread is None:
            self._thread = Thread(target=self._run, name="trigger-capture", daemon=True)
            self._thread.start()
        try:
            self._jobs.put_nowait(job)
            return True
        except Full:
            return False

    def _run(self) -> None:
        while not self._closed.is_set() or not self._jobs.empty():
            try:
                job = self._jobs.get(timeout=0.1)
            except Empty:
                continue
            try:
                job()
            except Exception:
                LOG.exception("Cannot finish staged capture; recover intent on worker exit")
            finally:
                del job

    def close(self) -> None:
        self._closed.set()
        if self._thread is not None:
            self._thread.join(timeout=5)
