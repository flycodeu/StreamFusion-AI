"""One coordinating process per local node work directory."""

import atexit
import errno
import os
import sys
from pathlib import Path


class AgentAlreadyRunning(RuntimeError):
    pass


def claim_work_directory(directory: Path) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / "node-agent.lock"
    fd = os.open(path, os.O_RDWR | os.O_CREAT, 0o600)
    try:
        if sys.platform == "win32":
            import msvcrt

            msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
        else:
            import fcntl

            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError as exc:
        os.close(fd)
        if exc.errno in {errno.EACCES, errno.EAGAIN, errno.EDEADLK}:
            raise AgentAlreadyRunning(f"节点工作目录已有 Agent 在运行：{directory}") from exc
        raise

    # Cancelling a sync coroutine doesn't stop an in-flight SQLite or HTTP thread.
    # Retain ownership through interpreter shutdown. The kernel also releases it on a crash.
    atexit.register(os.close, fd)
