import configparser
import time

from app.config.settings import Settings
from app.environment.discovery.records import Observation, reachable
from app.environment.discovery.zlm_api import version
from app.environment.discovery.zlm_paths import candidates


def probe(config: Settings) -> Observation:
    started = time.perf_counter()
    local = config.zlm_host in {"127.0.0.1", "localhost", "::1"}
    files = [config.zlm_ini] if config.zlm_ini else candidates(config.zlm_root) if local else []
    result = Observation(
        "ZLMediaKit",
        "未发现",
        "指定配置" if config.zlm_ini else "本机安装目录 / 进程",
        dict(host=config.zlm_host),
        key="zlm",
        category="media",
        level="muted",
        impact="",
        advice="",
        endpoint=config.zlm_host,
        envKeys=[
            "SF_AGENT_ZLM_HOST",
            "SF_AGENT_ZLM_HTTP_PORT",
            "SF_AGENT_ZLM_INI",
            "SF_AGENT_ZLM_SECRET",
        ],
        envTemplate=(
            f"SF_AGENT_ZLM_HOST={config.zlm_host}\n"
            f"SF_AGENT_ZLM_HTTP_PORT={config.zlm_http_port or 80}\n"
            f"SF_AGENT_ZLM_INI={config.zlm_ini or '/opt/zlmediakit/config.ini'}\n"
            "SF_AGENT_ZLM_SECRET=<your-zlm-secret>"
        ),
    )
    ports: dict[str, int] = {}
    secret = config.zlm_secret.get_secret_value() if config.zlm_secret else ""
    if len(files) > 1:
        result.state = "多个候选，请指定 ZLM_INI"
        result.level = "warn"
        result.details["candidates"] = [str(p) for p in files]
        result.advice = "存在多个 config.ini，请配置 SF_AGENT_ZLM_INI"
        result.latencyMs = int(round((time.perf_counter() - started) * 1000))
        return result
    if files:
        parser = configparser.ConfigParser(interpolation=None, strict=False)
        result.details["path"] = str(files[0])
        result.endpoint = str(files[0])
        try:
            with files[0].open(encoding="utf-8-sig") as stream:
                parser.read_file(stream)
            for section, option, key in (
                ("http", "port", "http"),
                ("http", "sslport", "https"),
                ("rtsp", "port", "rtsp"),
                ("rtsp", "sslport", "rtsps"),
                ("rtmp", "port", "rtmp"),
                ("rtc", "port", "rtcUdp"),
            ):
                port = parser.getint(section, option, fallback=0)
                if 0 < port <= 65535:
                    ports[key] = port
            result.state = "已读取配置"
            result.level = "warn"
            if local and not secret:
                secret = parser.get("api", "secret", fallback="")
        except (OSError, ValueError, configparser.Error):
            result.state = "配置读取失败"
            result.level = "error"
            result.advice = f"检查 {files[0]} 权限与格式"
    result.details["configuredPorts"] = ports
    http_port = config.zlm_http_port or ports.get("https" if config.zlm_https else "http")
    if http_port:
        result.endpoint = f"{config.zlm_host}:{http_port}"
        result.details["httpEndpointPort"] = http_port
        result.details["tcpReachable"] = reachable(config.zlm_host, http_port)
        if not files or result.state == "已读取配置":
            result.state = "HTTP 端口可达" if result.details["tcpReachable"] else "HTTP 端口不可达"
            result.level = "warn" if result.details["tcpReachable"] else "error"
        if result.details["tcpReachable"]:
            state, build = version(
                config.zlm_host,
                http_port,
                config.zlm_https,
                secret if local or config.zlm_https else "",
            )
            result.details["apiState"] = state
            if build:
                result.details["version"] = build
                result.versionShort = build[:32]
                result.state = "服务响应正常"
                result.level = "ok"
                result.advice = ""
            else:
                result.advice = "端口已通但 API 鉴权未通过，请核对 SF_AGENT_ZLM_SECRET"
    result.latencyMs = int(round((time.perf_counter() - started) * 1000))
    return result
