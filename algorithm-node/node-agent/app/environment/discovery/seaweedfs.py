import time

from app.config.settings import Settings
from app.environment.discovery.records import Observation, reachable


def probe(config: Settings) -> Observation:
    started = time.perf_counter()
    template = (
        f"SF_AGENT_S3_HOST={config.s3_host or '127.0.0.1'}\n"
        f"SF_AGENT_S3_PORT={config.s3_port}\n"
        f"SF_AGENT_S3_BUCKET={config.s3_bucket or 'streamfusion-node'}"
    )
    keys = ["SF_AGENT_S3_HOST", "SF_AGENT_S3_PORT", "SF_AGENT_S3_BUCKET"]
    if not config.s3_host:
        return Observation(
            "SeaweedFS S3",
            "未配置",
            "Agent 配置",
            key="seaweedfs",
            category="storage",
            level="muted",
            latencyMs=0,
            impact="",
            advice="",
            endpoint="",
            envKeys=keys,
            envTemplate=template,
        )
    ok = reachable(config.s3_host, config.s3_port)
    latency_ms = int(round((time.perf_counter() - started) * 1000))
    return Observation(
        "SeaweedFS S3",
        "TCP 可达" if ok else "TCP 不可达",
        "Agent 配置",
        dict(host=config.s3_host, port=config.s3_port, bucket=config.s3_bucket),
        key="seaweedfs",
        category="storage",
        level="ok" if ok else "error",
        latencyMs=latency_ms,
        impact="",
        advice="" if ok else f"检查 {config.s3_host}:{config.s3_port} 连通性",
        endpoint=f"{config.s3_host}:{config.s3_port}",
        envKeys=keys,
        envTemplate=template,
    )
