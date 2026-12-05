"""Use a private work directory and test database without loading host credentials."""

import os
import tempfile
from pathlib import Path
from unittest.mock import patch

from app.config.settings import Settings

_workspace = tempfile.TemporaryDirectory()
with (
    patch.dict(os.environ, {}, clear=True),
    patch("app.config.profile.PROJECT_DIR", Path(_workspace.name)),
):
    _node = Settings(work_dir=Path(_workspace.name))
with patch("app.config.settings.Settings", return_value=_node):
    from app.console.settings import *  # noqa: F403

DATABASES = {"default": {"ENGINE": "django.db.backends.sqlite3", "NAME": ":memory:"}}
PASSWORD_HASHERS = ["django.contrib.auth.hashers.MD5PasswordHasher"]
