import type { NodeProbeResult, NodeResources, NodeRow } from './api'

export type TagTone = 'success' | 'warning' | 'danger' | 'info' | 'primary'

export function probeFeedback(probe: NodeProbeResult): string {
  if (probe.reachable) {
    const latency = probe.latencyMs == null ? '' : `，用时 ${probe.latencyMs} 毫秒`
    return `连接正常${latency}。`
  }
  if (probe.httpStatus === 401 || probe.httpStatus === 403)
    return '连接被拒绝，请联系管理员核对访问权限。'
  if (probe.httpStatus != null) return '未能确认节点可用，请核对服务地址或联系管理员。'
  return '暂时无法连接，请核对地址和端口，或联系管理员检查网络。'
}

export function lastProbeLabel(node: Pick<NodeRow, 'lastProbeOk'>): string {
  if (node.lastProbeOk == null) return '尚未检查'
  return node.lastProbeOk ? '上次连接正常' : '上次检查未通过，请重新测试连接。'
}

export function formatAddress(node: Pick<NodeRow, 'protocol' | 'host' | 'port'>): string {
  if (!node.host || !node.port) return '待补录'
  const host = node.host.includes(':') && !node.host.startsWith('[') ? `[${node.host}]` : node.host
  return `${node.protocol ?? 'http'}://${host}:${node.port}`
}

export function connectionLabel(state: string): string {
  if (state === 'ONLINE') return '在线'
  if (state === 'OFFLINE') return '离线'
  return '待接入'
}

export function connectionTone(state: string): 'success' | 'danger' | 'info' {
  if (state === 'ONLINE') return 'success'
  if (state === 'OFFLINE') return 'danger'
  return 'info'
}

export function runtimeLabel(state: string | null): string {
  if (state === 'ONLINE') return '检测服务在线'
  if (state === 'UNAVAILABLE') return '检测服务未连接'
  return '检测服务待检查'
}

export function runtimeTone(state: string | null): TagTone {
  if (state === 'ONLINE') return 'success'
  if (state === 'UNAVAILABLE') return 'warning'
  return 'info'
}

export function schedulableLabel(state: string): string {
  if (state === 'DRAINING') return '排空'
  if (state === 'DISABLED') return '禁调'
  return '正常'
}

export function schedulableTone(state: string): TagTone {
  if (state === 'DRAINING') return 'warning'
  if (state === 'DISABLED') return 'danger'
  return 'success'
}

export function admissionLabel(status: string | null): string {
  switch (status) {
    case 'AVAILABLE':
      return '正常'
    case 'DEGRADED':
      return '高负载'
    case 'SATURATED':
      return '已饱和'
    case 'UNAVAILABLE':
      return '不可用'
    default:
      return '待上报'
  }
}

export function admissionTone(status: string | null): TagTone {
  switch (status) {
    case 'AVAILABLE':
      return 'success'
    case 'DEGRADED':
      return 'warning'
    case 'SATURATED':
    case 'UNAVAILABLE':
      return 'danger'
    default:
      return 'info'
  }
}

export function effectiveMaxTasks(
  node: Pick<NodeRow, 'maxTasks' | 'reportedMaxTasks'>,
): number | null {
  if (node.maxTasks != null && node.reportedMaxTasks != null) {
    return Math.min(node.maxTasks, node.reportedMaxTasks)
  }
  return node.maxTasks ?? node.reportedMaxTasks ?? null
}

export function assignedTaskTotal(
  node: Pick<NodeRow, 'acceptedAssignments' | 'assignmentCounts'>,
): number {
  const counts = node.assignmentCounts
  if (!counts) return node.acceptedAssignments
  return counts.pendingSync + counts.accepted + counts.running
}

export function taskLoadText(node: NodeRow): string {
  const running = node.runningTasks ?? '—'
  const assigned = assignedTaskTotal(node)
  const cap = effectiveMaxTasks(node)
  return cap != null
    ? `运行 ${running} · 分配 ${assigned} / ${cap}`
    : `运行 ${running} · 分配 ${assigned}`
}

export function taskLoadPercent(node: NodeRow): number {
  const cap = effectiveMaxTasks(node)
  if (!cap || cap <= 0) return 0
  return Math.min(100, Math.round((assignedTaskTotal(node) * 100) / cap))
}

export function formatGiBFromMiB(mib: number | null | undefined): string {
  if (mib == null || Number.isNaN(mib)) return '—'
  return `${(mib / 1024).toFixed(1)} GiB`
}

export function meterColor(percent: number | null | undefined): string {
  if (percent == null || Number.isNaN(percent)) return 'var(--el-color-info)'
  if (percent >= 90) return 'var(--el-color-danger)'
  if (percent >= 75) return 'var(--el-color-warning)'
  return 'var(--el-color-primary)'
}

export function formatResourceSummary(res: NodeResources | null | undefined): string {
  if (!res) return '资源待上报'
  const cpu = res.cpuPercent != null ? `CPU ${Math.round(res.cpuPercent)}%` : 'CPU —'
  const mem = res.memoryPercent != null ? `内存 ${Math.round(res.memoryPercent)}%` : '内存 —'
  let gpu = '无 GPU'
  if (res.gpuCount != null && res.gpuCount > 0) {
    gpu = res.gpuPercent != null ? `GPU ${Math.round(res.gpuPercent)}%` : `GPU ×${res.gpuCount}`
  }
  return `${cpu} · ${mem} · ${gpu}`
}

export function resourceTooltipText(res: NodeResources | null | undefined): string {
  if (!res) return '尚未收到设备资源信息'
  const parts: string[] = []
  if (res.cpuPercent != null) {
    parts.push(`CPU ${res.cpuPercent.toFixed(1)}%${res.cpuCores ? `（${res.cpuCores} 核）` : ''}`)
  }
  if (res.memoryPercent != null) {
    parts.push(
      `内存 ${res.memoryPercent.toFixed(1)}%（${formatGiBFromMiB(res.memoryUsedMiB)} / ${formatGiBFromMiB(res.memoryTotalMiB)}）`,
    )
  }
  if (res.gpuCount != null && res.gpuCount > 0) {
    const vram =
      res.vramTotalMiB != null
        ? `显存 ${formatGiBFromMiB(res.vramUsedMiB)} / ${formatGiBFromMiB(res.vramTotalMiB)}`
        : ''
    const temp = res.gpuTempC != null ? ` · ${Math.round(res.gpuTempC)}°C` : ''
    parts.push(
      `${res.gpuName || `GPU ×${res.gpuCount}`} ${res.gpuPercent != null ? `${res.gpuPercent.toFixed(1)}%` : ''} ${vram}${temp}`.trim(),
    )
  }
  if (res.diskFreeMiB != null && res.diskTotalMiB != null) {
    parts.push(`磁盘可用 ${formatGiBFromMiB(res.diskFreeMiB)}`)
  }
  return parts.join(' ｜ ') || '暂无资源明细'
}

export function reportLabel(status: string | null): string {
  const labels: Record<string, string> = {
    PENDING: '待上报',
    CURRENT: '已同步',
    STALE: '上报已过期',
    REJECTED: '上报被拒',
  }
  return labels[status ?? ''] ?? '—'
}
