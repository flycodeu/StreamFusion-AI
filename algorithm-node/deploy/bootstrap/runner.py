"""Recheck sockets at every supervised start, including after host reboot."""

import json
import logging
import os
import subprocess
import sys
from logging.handlers import RotatingFileHandler
from pathlib import Path

from native_services import validate_weed_config
from services import Endpoint, check_free, discover, reuse_message


def launch(spec_file: Path) -> int:
    spec = json.loads(spec_file.read_text(encoding="utf-8"))
    log = logging.getLogger("node-start")
    log.setLevel(logging.INFO)
    if os.name == "nt":
        handler = RotatingFileHandler(
            spec_file.with_suffix(".log"), maxBytes=2_000_000, backupCount=2, encoding="utf-8"
        )
    else:
        handler = logging.StreamHandler()
    log.addHandler(handler)
    target = Endpoint(**spec["endpoint"])
    try:
        existing = discover(target, True, spec["bind"], containers=False)
        if existing:
            log.info("%s", reuse_message(existing))
            return 0
        for host, port in spec["extra_ports"]:
            check_free(host, port)
    except ValueError as exc:
        log.error("[跳过] %s: %s", target.name, exc)
        return 0
    env = dict(os.environ, **spec["env"])
    command = spec["command"]
    if target.name == "seaweedfs":
        validate_weed_config(spec_file.parent / "s3.json")
    os.chdir(spec["cwd"])
    if os.name != "nt":
        os.execve(command[0], command, env)
    with subprocess.Popen(
        command,
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        errors="replace",
        creationflags=subprocess.CREATE_NO_WINDOW,
    ) as child:
        assert child.stdout is not None
        for line in child.stdout:
            log.info("%s", line.rstrip())
        return child.wait()


if __name__ == "__main__":
    sys.exit(launch(Path(sys.argv[1])))
