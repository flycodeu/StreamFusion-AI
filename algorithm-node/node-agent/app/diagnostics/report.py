"""Read-only interpreter and settings report for doctor.ps1."""

import json
import sys

import django
from pydantic import ValidationError

from app.config.profile import command_environment
from app.config.settings import Settings


def main() -> None:
    try:
        settings = Settings.for_command(command_environment())
    except ValidationError as exc:
        fields = [str(error["loc"][0]) for error in exc.errors(include_input=False)]
        print("Invalid settings fields: " + ", ".join(fields))
        raise SystemExit(1) from None
    print(
        json.dumps(
            {
                "python": sys.version.split()[0],
                "executable": sys.executable,
                "django": django.get_version(),
                "host": settings.host,
                "port": settings.port,
                "work_dir": str(settings.work_dir),
                "settings": "valid",
                **(
                    {"environment": settings.environment} if settings.environment != "local" else {}
                ),
            }
        )
    )
