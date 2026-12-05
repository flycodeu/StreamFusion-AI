import subprocess
import sys
import time
from pathlib import Path

import pytest

from app.supervision.instance import AgentAlreadyRunning, claim_work_directory


@pytest.mark.parametrize("crash", [False, True])
def test_only_one_process_owns_work_directory_until_exit(tmp_path: Path, crash: bool) -> None:
    script = """
import sys
from pathlib import Path
from app.supervision.instance import claim_work_directory
path = Path(sys.argv[1])
claim_work_directory(path)
(path / "ready").touch()
sys.stdin.readline()
"""
    owner = subprocess.Popen([sys.executable, "-c", script, str(tmp_path)], stdin=subprocess.PIPE)
    try:
        deadline = time.monotonic() + 8
        while not (tmp_path / "ready").exists():
            assert owner.poll() is None and time.monotonic() < deadline
            time.sleep(0.02)
        with pytest.raises(AgentAlreadyRunning):
            claim_work_directory(tmp_path)
        if crash:
            owner.kill()
        owner.communicate(input=None, timeout=5)
    finally:
        if owner.poll() is None:
            owner.kill()
        owner.wait(timeout=5)
    assert (tmp_path / "node-agent.lock").is_file()
    # A fresh process can start even though the lock file is still present.
    subprocess.run(
        [sys.executable, "-c", script, str(tmp_path)],
        input=b"\n",
        timeout=5,
        check=True,
    )


def test_offline_probe_preserves_agent_snapshot(tmp_path: Path, monkeypatch) -> None:
    from app.config.settings import Settings
    from app.environment import service
    from app.environment.discovery.records import Observation

    snapshot = tmp_path / "environment.json"
    snapshot.write_text("agent snapshot", encoding="utf-8")
    row = Observation("Runtime", "在线", "test", key="runtime")
    monkeypatch.setattr(service, "_probe_specs", lambda config: [("runtime", lambda: row)])
    probe = service.Environment(Settings(_env_file=None, work_dir=tmp_path), persist=False)
    assert probe.sample()["environment"] == "local"
    assert snapshot.read_text(encoding="utf-8") == "agent snapshot"
