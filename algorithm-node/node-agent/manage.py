"""Django management commands for the selected node environment."""

import argparse
import os
import sys

from django.core.management import execute_from_command_line

from app.config.profile import add_environment_argument

if __name__ == "__main__":
    selector = argparse.ArgumentParser(add_help=False)
    add_environment_argument(selector)
    options, arguments = selector.parse_known_args()
    if arguments[:1] == ["runserver"]:
        raise SystemExit("启动节点请使用 python -m app，可加 --env 选择环境。")
    if options.env:
        os.environ["SF_NODE_ENV"] = options.env
    os.environ.setdefault("DJANGO_SETTINGS_MODULE", "app.console.settings")
    execute_from_command_line([sys.argv[0], *arguments])
