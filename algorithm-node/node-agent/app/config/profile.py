"""Environment selection shared by the entry points of this process."""

import argparse
import os
from pathlib import Path
from typing import Any, Self

from pydantic import PrivateAttr
from pydantic_settings import BaseSettings

PROJECT_DIR = Path(__file__).resolve().parents[2]
ENVIRONMENTS = ("local", "dev", "test", "staging", "prod")


class ProfileSettings(BaseSettings):
    _environment: str = PrivateAttr(default="local")
    _loaded_files: tuple[Path, ...] = PrivateAttr(default=())

    @property
    def environment(self) -> str:
        return self._environment

    @property
    def loaded_files(self) -> tuple[Path, ...]:
        return self._loaded_files

    def __init__(self, *, _environment: str | None = None, **values: Any) -> None:
        # An explicit Pydantic file override also supports isolated tests and embedded callers.
        if "_env_file" in values:
            super().__init__(**values)
            return
        name = os.environ.get("SF_NODE_ENV", "local") if _environment is None else _environment
        if name not in ENVIRONMENTS:
            raise ProfileError("环境名须为 " + "、".join(ENVIRONMENTS))
        files: tuple[Path, ...]
        if name == "local":
            files = (PROJECT_DIR / ".env", PROJECT_DIR / ".env.local")
        else:
            path = PROJECT_DIR / f".env.{name}"
            if not path.is_file():
                raise ProfileError(f"找不到环境配置 {path}，请从本工程的 .env.example 创建并填写。")
            files = (path,)
        super().__init__(_env_file=files, **values)
        self._environment = name
        self._loaded_files = tuple(path for path in files if path.is_file())

    @classmethod
    def for_command(cls, environment: str | None) -> Self:
        try:
            return cls(_environment=environment)
        except ProfileError as exc:
            raise SystemExit(str(exc)) from None


class ProfileError(ValueError):
    pass


def add_environment_argument(parser: argparse.ArgumentParser) -> None:
    parser.add_argument(
        "--env",
        choices=ENVIRONMENTS,
        help="指定运行环境，默认读取进程变量 SF_NODE_ENV 或使用 local",
    )


def command_environment() -> str | None:
    parser = argparse.ArgumentParser()
    add_environment_argument(parser)
    name: str | None = parser.parse_args().env
    return name
