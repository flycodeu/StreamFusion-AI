import json
import os

import django
from django.conf import settings

from app.config.profile import command_environment
from app.config.settings import Settings
from app.environment.service import Environment

if __name__ == "__main__":
    node = Settings.for_command(command_environment())
    os.environ["SF_NODE_ENV"] = node.environment
    os.environ.setdefault("DJANGO_SETTINGS_MODULE", "app.console.settings")
    django.setup()
    print(
        json.dumps(Environment(settings.NODE, persist=False).sample(), ensure_ascii=False, indent=2)
    )
