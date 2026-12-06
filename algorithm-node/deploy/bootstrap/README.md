# 节点软件与后台服务

安装入口为算法目录的 `init.sh` 和 `init.ps1`。Ubuntu/Debian 服务器可通过 apt 准备系统依赖，uv 根据各自的锁文件安装 Agent 和 Runtime。Windows 本地准备 uv。ZLM 优先使用已部署的服务或软件目录中的二进制；需要源码构建时，Windows 还需要 CMake 和 Visual Studio C++ 工具链。

## 软件放在哪里

| 相对 `algorithm-node` 的位置 | 用途 |
|---|---|
| `software/packages.json` | 随代码维护的下载地址和 SHA256 |
| `software/packages/` | 在线下载缓存，也可提前放入与清单文件名和摘要一致的离线材料 |
| `software/ffmpeg/bin/` | ffmpeg、ffprobe |
| `software/gstreamer/` | 完整运行时，含 bin、插件和动态库 |
| `software/zlm/`、`software/seaweedfs/` | MediaServer 和 weed 可执行文件及所需库，程序也可位于各自的 bin 下 |

指定的媒体工具路径优先，其次查项目软件目录和进程 PATH。Linux 可复用发行版安装的 FFmpeg/GStreamer。Windows 可自动安装清单中的 x64 版本。GStreamer 检查 RTSP 输入和 H.264 解码插件。

批量交付已验证的便携包时，可在 `software/packages/` 放入 `软件名-系统-架构.zip`，并在同名文件加 `.sha256` 后缀的文本中写入其 SHA256。例如 `zlm-linux-x64.zip` 和 `zlm-linux-x64.zip.sha256`。归档根目录应直接包含可执行文件或 `bin/`。Linux 动态库及插件要与目标系统兼容。大包和展开的程序由部署方分发。

## 服务复用与访问

初始化检查 ZLM 版本接口、SeaweedFS S3 响应以及两个 Python 服务的健康身份。原生 ZLM/weed 使用其他端口时，会同时检查对应进程的监听地址；本机 Docker 部署会检查容器发布的端口。已有远端服务可在所选 Agent 配置文件中填写 `SF_AGENT_ZLM_HOST`、`SF_AGENT_ZLM_HTTP_PORT` 或 `SF_AGENT_S3_HOST`、`SF_AGENT_S3_PORT`。已有服务继续使用原有启停方式。

新装 ZLM 和 SeaweedFS 默认监听所有 IPv4 网卡，换服务器无需填写 IP。客户端用服务器的业务网 IP 或域名访问 ZLM 的 HTTP 8088、RTSP 8554 和 S3 的 HTTP 8333。按业务网段放行这三个端口。SeaweedFS 4.48 的 S3 gRPC 也绑定同一网卡，默认端口 18333 应限制在节点内部。Master、Volume、Filer 和 Runtime 默认监听回环地址。复用已有服务时，初始化日志会提示仅监听本机的端口。

如需指定 S3 密钥，首次初始化前在 Agent 的所选环境文件（如 `node-agent/.env.prod`）同时填写 `SF_AGENT_S3_ACCESS_KEY` 和 `SF_AGENT_S3_SECRET_KEY`。两项留空会生成一对随机密钥，日志打印保存位置。重复初始化沿用已保存的凭据；已有外部服务由原部署管理密钥。默认桶为 `node-evidence`，可通过 `SF_AGENT_S3_BUCKET` 指定。读取私有图片使用签名请求或有效的预签名链接。

新装服务的配置位于 Linux 的 `/var/lib/streamfusion/bootstrap/` 或 Windows 的 `.run/services/bootstrap/`。其中 `zlm.ini` 和 `s3.json` 保存本机生成的凭据，备份时一并保护。SeaweedFS 数据位于同级 `seaweedfs/`，更新代码或软件包时保留该目录。

无人值守首次创建管理员时，通过进程环境提供 `DJANGO_SUPERUSER_PASSWORD`（8–12 位）。已安装节点丢失 `s3.json` 时，恢复备份或填写原 S3 密钥对后重新初始化。

## 启停与诊断

Linux 可按实例操作。新装四个组件的实例名为 `zlm`、`seaweedfs`、`runtime` 和 `node-agent`。

```bash
systemctl status streamfusion-node@node-agent
journalctl -u streamfusion-node@zlm -n 60 --no-pager
sudo systemctl restart streamfusion-node@runtime
sudo systemctl disable --now streamfusion-node@seaweedfs
```

Windows 在任务计划程序中查看 `streamfusion-node@组件名`，或使用 `Get-ScheduledTask`、`Start-ScheduledTask`、`Stop-ScheduledTask`。托管进程的启动输出记录在 `.run/services/bootstrap/组件名.log`。初始化日志显示“复用”时，服务的日志和重启操作仍归原部署管理。
