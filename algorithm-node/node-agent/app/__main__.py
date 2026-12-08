import os

import uvicorn

from app.config.profile import command_environment
from app.config.settings import Settings


def main() -> None:
    environment = command_environment()
    if environment:
        os.environ["SF_NODE_ENV"] = environment
    node = Settings.for_command(environment)
    os.environ["DJANGO_SETTINGS_MODULE"] = "app.console.settings"
    try:
        uvicorn.run(
            "app.console.asgi:application",
            host=node.host,
            port=node.port,
            workers=1,
            lifespan="on",
            log_config=None,
            access_log=False,
            proxy_headers=False,
            timeout_keep_alive=node.http_keepalive_seconds,
            timeout_graceful_shutdown=node.shutdown_grace_seconds,
            ssl_certfile=str(node.tls_cert) if node.tls_cert else None,
            ssl_keyfile=str(node.tls_key) if node.tls_key else None,
        )
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
