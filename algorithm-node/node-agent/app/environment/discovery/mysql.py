import time

from django.db import DatabaseError, connection

from app.config.settings import Settings
from app.environment.discovery.records import Observation


def probe(config: Settings) -> Observation:
    started = time.perf_counter()
    endpoint = f"{config.mysql_host}:{config.mysql_port}"
    row = Observation(
        "MySQL",
        "不可用",
        "Agent 配置",
        {
            "host": config.mysql_host,
            "port": config.mysql_port,
            "database": config.mysql_database,
            "tlsCA": bool(config.mysql_ca),
        },
        key="mysql",
        category="storage",
        level="error",
        impact="",
        advice="检查 SF_AGENT_MYSQL_* 配置与库状态",
        endpoint=endpoint,
        envKeys=[
            "SF_AGENT_MYSQL_HOST",
            "SF_AGENT_MYSQL_PORT",
            "SF_AGENT_MYSQL_DATABASE",
            "SF_AGENT_MYSQL_USER",
            "SF_AGENT_MYSQL_PASSWORD",
        ],
        envTemplate=(
            f"SF_AGENT_MYSQL_HOST={config.mysql_host}\n"
            f"SF_AGENT_MYSQL_PORT={config.mysql_port}\n"
            f"SF_AGENT_MYSQL_DATABASE={config.mysql_database}\n"
            f"SF_AGENT_MYSQL_USER={config.mysql_user}\n"
            "SF_AGENT_MYSQL_PASSWORD=<your-mysql-password>"
        ),
    )
    try:
        with connection.cursor() as cursor:
            cursor.execute("SELECT VERSION()")
            version = str(cursor.fetchone()[0])
            row.details["version"] = version
            row.versionShort = version.split("-", 1)[0]
            cursor.execute("SELECT id FROM accounts_nodeuser LIMIT 0")
        row.state = "节点库可读"
        row.level = "ok"
        row.advice = ""
    except (DatabaseError, OSError) as exc:
        row.details["error"] = (
            exc.args[0] if exc.args and isinstance(exc.args[0], int) else type(exc).__name__
        )
    finally:
        connection.close()
    row.latencyMs = int(round((time.perf_counter() - started) * 1000))
    return row
