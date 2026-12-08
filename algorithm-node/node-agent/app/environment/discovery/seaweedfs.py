import time

from app.config.settings import Settings
from app.environment.discovery.records import Observation, reachable
from app.storage.seaweedfs import SeaweedFsClient, StorageError


def probe(config: Settings) -> Observation:
    started = time.perf_counter()
    template = (
        f"SF_AGENT_S3_HOST={config.s3_host or '127.0.0.1'}\n"
        f"SF_AGENT_S3_PORT={config.s3_port}\n"
        f"SF_AGENT_S3_BUCKET={config.s3_bucket or 'node-evidence'}\n"
        "# 如启用 S3 鉴权，请确保 AccessKey / SecretKey 与 SeaweedFS s3.json 一致\n"
        "SF_AGENT_S3_ACCESS_KEY=\n"
        "SF_AGENT_S3_SECRET_KEY="
    )
    keys = [
        "SF_AGENT_S3_HOST",
        "SF_AGENT_S3_PORT",
        "SF_AGENT_S3_BUCKET",
        "SF_AGENT_S3_ACCESS_KEY",
        "SF_AGENT_S3_SECRET_KEY",
    ]
    if not config.s3_host:
        local_ok = reachable("127.0.0.1", config.s3_port)
        latency_ms = int(round((time.perf_counter() - started) * 1000))
        if local_ok:
            return Observation(
                "SeaweedFS S3",
                "本机端口已监听（待确认服务）",
                "本机默认端口探测",
                dict(host="127.0.0.1", port=config.s3_port, bucket=config.s3_bucket),
                key="seaweedfs",
                category="storage",
                level="warn",
                latencyMs=latency_ms,
                impact="",
                advice=(
                    f"检测到本机 127.0.0.1:{config.s3_port} 已监听，"
                    "请在 .env 中配置 SF_AGENT_S3_HOST=127.0.0.1 启用"
                ),
                endpoint=f"127.0.0.1:{config.s3_port}",
                envKeys=keys,
                envTemplate=template,
            )
        return Observation(
            "SeaweedFS S3",
            "未配置",
            "Agent 配置",
            key="seaweedfs",
            category="storage",
            level="muted",
            latencyMs=latency_ms,
            impact="",
            advice="",
            endpoint="",
            envKeys=keys,
            envTemplate=template,
        )
    endpoint = f"{config.s3_host}:{config.s3_port}"
    details: dict[str, object] = {
        "host": config.s3_host,
        "port": config.s3_port,
        "bucket": config.s3_bucket,
    }
    ok = reachable(config.s3_host, config.s3_port)
    if not ok:
        latency_ms = int(round((time.perf_counter() - started) * 1000))
        return Observation(
            "SeaweedFS S3",
            "TCP 不可达",
            "Agent 配置",
            details,
            key="seaweedfs",
            category="storage",
            level="error",
            latencyMs=latency_ms,
            impact="",
            advice=f"检查 {endpoint} 连通性",
            endpoint=endpoint,
            envKeys=keys,
            envTemplate=template,
        )

    access_key = config.s3_access_key.get_secret_value() if config.s3_access_key else None
    secret_key = config.s3_secret_key.get_secret_value() if config.s3_secret_key else None
    s3 = SeaweedFsClient(
        host=config.s3_host,
        port=config.s3_port,
        bucket=config.s3_bucket.strip() or "node-evidence",
        access_key=access_key,
        secret_key=secret_key,
        timeout=3.0,
    )
    try:
        status = s3.check_bucket_access()
    except StorageError as exc:
        latency_ms = int(round((time.perf_counter() - started) * 1000))
        details["authStatus"] = str(exc)
        return Observation(
            "SeaweedFS S3",
            "S3 接口异常",
            "Agent 配置",
            details,
            key="seaweedfs",
            category="storage",
            level="error",
            latencyMs=latency_ms,
            impact="告警图片暂时无法归档到 SeaweedFS",
            advice=f"请确认 {endpoint} 运行的是 SeaweedFS S3 网关并检查访问日志",
            endpoint=endpoint,
            envKeys=keys,
            envTemplate=template,
        )

    latency_ms = int(round((time.perf_counter() - started) * 1000))
    details["httpStatus"] = status
    if status in (401, 403):
        details["authStatus"] = "鉴权被拒绝"
        return Observation(
            "SeaweedFS S3",
            f"S3 鉴权失败 ({status})",
            "Agent 配置",
            details,
            key="seaweedfs",
            category="storage",
            level="error",
            latencyMs=latency_ms,
            impact="告警图片无法归档到 SeaweedFS",
            advice=(
                "请核对 node-agent/.env 中的 SF_AGENT_S3_ACCESS_KEY / "
                "SF_AGENT_S3_SECRET_KEY 与 SeaweedFS s3.json 一致，"
                "修改后重启 node-agent，再到「告警记录」页重试上传"
            ),
            endpoint=endpoint,
            envKeys=keys,
            envTemplate=template,
        )
    if status in (200, 404):
        details["authStatus"] = (
            "认证通过（桶就绪）" if status == 200 else "认证通过（桶待自动创建）"
        )
        return Observation(
            "SeaweedFS S3",
            "服务正常" if status == 200 else "服务正常（首次上传将自动建桶）",
            "Agent 配置",
            details,
            key="seaweedfs",
            category="storage",
            level="ok",
            latencyMs=latency_ms,
            impact="",
            advice="",
            endpoint=endpoint,
            envKeys=keys,
            envTemplate=template,
        )
    details["authStatus"] = f"HTTP {status}"
    return Observation(
        "SeaweedFS S3",
        f"S3 接口异常 ({status})",
        "Agent 配置",
        details,
        key="seaweedfs",
        category="storage",
        level="error",
        latencyMs=latency_ms,
        impact="告警图片暂时无法归档到 SeaweedFS",
        advice=f"检查 {endpoint} 的 SeaweedFS S3 服务状态与桶权限",
        endpoint=endpoint,
        envKeys=keys,
        envTemplate=template,
    )
