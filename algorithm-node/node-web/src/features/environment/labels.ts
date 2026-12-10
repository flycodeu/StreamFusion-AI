export const GROUP_LABELS: ReadonlyArray<{ key: string; label: string }> = [
  { key: 'runtime', label: '运行核心' },
  { key: 'media', label: '流媒体引擎' },
  { key: 'storage', label: '数据与存储' },
]

export const DETAIL_LABELS: Readonly<Record<string, string>> = {
  host: '地址',
  port: '端口',
  database: '数据库',
  path: '文件路径',
  version: '版本',
  bucket: '存储桶',
  tlsCA: '配置 CA',
  tls: 'TLS',
  error: '诊断',
  configuredPorts: '配置端口',
  tcpReachable: 'TCP 可达',
  httpEndpointPort: '探测端口',
  apiState: '接口状态',
  candidates: '候选配置',
  pythonVersion: 'Python 版本',
  environment: '运行环境',
  workDir: '工作目录',
  writable: '目录可写',
  tlsEnabled: '控制台 HTTPS',
  platformMode: '运行模式',
  nodeId: '节点 ID',
  gpuDetected: 'NVIDIA GPU 数量',
  gpuModel: 'GPU 型号',
  nvidiaDriver: 'NVIDIA 驱动版本',
  cudaVersion: 'CUDA 版本',
  runtimeMode: 'Runtime 模式',
  inferenceDevice: '算法推理设备',
  configuredDevice: '推理设备策略',
  activeProvider: '当前执行后端',
  onnxruntimeVersion: 'ONNX Runtime 版本',
  httpStatus: 'HTTP 状态',
  latencyMs: '探测耗时',
}

export function formatDetailLabel(key: string): string {
  return DETAIL_LABELS[key] ?? key
}

export function formatDetailValue(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—'
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (Array.isArray(value)) return value.map(formatDetailValue).join(' · ') || '—'
  if (typeof value === 'object') {
    return (
      Object.entries(value as Record<string, unknown>)
        .map(([k, v]) => `${k}: ${formatDetailValue(v)}`)
        .join(' · ') || '—'
    )
  }
  return String(value)
}
