export interface PlatformTaskItem {
  assignmentId: string
  version: number
  taskId: string
  taskName?: string
  instance: string
  digest: string
  digestShort: string
  scenario: string
  desiredState: string
  actualState: string
  phase?: string
  runId?: string | null
  workerPid?: number | null
  previewMode?: 'OFF' | 'ON_DEMAND' | 'ALWAYS'
  previewRawEnabled?: boolean
  leaseUntil?: string | null
  reasonCode?: string | null
  message?: string | null
  traceId?: string | null
  specJson: string
}

export interface UnifiedRow {
  rowKey: string
  origin: 'LOCAL' | 'PLATFORM'
  localId?: number
  assignmentId?: string
  name: string
  taskId: string
  sourceDisplay: string
  version: number
  scenario: string
  desiredState: string
  actualState: string
  phase?: string
  runId?: string | null
  workerPid?: number | null
  previewMode?: string
  previewRawEnabled?: boolean
  leaseUntil?: string | null
  reasonCode?: string | null
  traceId?: string | null
  digestShort: string
  specJson: string
}

export const RUN_STATE = {
  PREPARING: 'PREPARING',
  CONNECTING: 'CONNECTING',
  RUNNING: 'RUNNING',
  DEGRADED: 'DEGRADED',
  RECONNECTING: 'RECONNECTING',
  STOPPING: 'STOPPING',
  STOPPED: 'STOPPED',
  FAILED: 'FAILED',
  PENDING_START: 'PENDING_START',
} as const

export const RUN_PHASE = {
  COMPLETED: 'COMPLETED',
  PENDING_START: 'PENDING_START',
} as const

export const ACTIVE_PREVIEW_STATES = new Set<string>([
  RUN_STATE.RUNNING,
  RUN_STATE.CONNECTING,
  RUN_STATE.RECONNECTING,
  RUN_STATE.DEGRADED,
])

export function runStateLabel(state: string, phase?: string): string {
  if (state === RUN_STATE.STOPPED && phase === RUN_PHASE.COMPLETED) return '已完成'
  switch (state) {
    case RUN_STATE.RUNNING:
      return '运行中'
    case RUN_STATE.CONNECTING:
      return '连接中'
    case RUN_STATE.PREPARING:
      return '启动中'
    case RUN_STATE.RECONNECTING:
      return '正在重连'
    case RUN_STATE.DEGRADED:
      return '降级运行'
    case RUN_STATE.STOPPING:
      return '停止中'
    case RUN_STATE.STOPPED:
      return '已停止'
    case RUN_STATE.FAILED:
      return '运行异常'
    case 'REJECTED':
      return '启动被拒绝'
    case RUN_STATE.PENDING_START:
      return '待启动'
    default:
      return '状态未知'
  }
}

export function runStateTone(state: string): 'success' | 'primary' | 'warning' | 'danger' | 'info' {
  switch (state) {
    case RUN_STATE.RUNNING:
      return 'success'
    case RUN_STATE.CONNECTING:
    case RUN_STATE.PREPARING:
      return 'primary'
    case RUN_STATE.RECONNECTING:
    case RUN_STATE.DEGRADED:
      return 'warning'
    case RUN_STATE.FAILED:
    case 'REJECTED':
      return 'danger'
    default:
      return 'info'
  }
}

export function platformTaskName(item: Pick<PlatformTaskItem, 'taskName' | 'taskId'>): string {
  const name = item.taskName?.trim()
  return name && name !== String(item.taskId) ? name : `平台任务 #${item.taskId}`
}

export function desiredStateLabel(state: string): string {
  if (state === 'RUNNING' || state === '已接收（期望运行）') return '运行中'
  if (state === 'STOPPED') return '已停止'
  return '未知'
}

export function requestHint(row: Pick<UnifiedRow, 'desiredState' | 'actualState' | 'phase'>): string {
  if (row.phase === RUN_PHASE.COMPLETED && row.actualState === RUN_STATE.STOPPED) return ''
  const desired = desiredStateLabel(row.desiredState)
  if (desired === '运行中' && row.actualState !== RUN_STATE.RUNNING) return '已请求启动'
  if (desired === '已停止' && row.actualState !== RUN_STATE.STOPPED) return '已请求停止'
  return ''
}

export function failureAdvice(reasonCode: string | null | undefined, source = ''): string {
  switch (reasonCode) {
    case 'STREAM_OPEN_FAILED': {
      const name = /^[\p{L}\p{N} #._·()-]{1,40}$/u.test(source) ? source : ''
      return `无法打开${name}画面，请检查视频源。`
    }
    case 'STREAM_FORBIDDEN':
      return '无法访问视频源，请联系管理员检查相机权限。'
    case 'MODEL_CAPACITY_EXCEEDED':
      return '模型可用名额已满，请联系管理员调整。'
    case 'CAPACITY_EXCEEDED':
      return '节点运行的任务已达上限，请联系管理员调整。'
    case 'INSUFFICIENT_VRAM':
      return '节点显存不足，请联系管理员释放资源。'
    case 'WORKER_STALLED':
      return '任务长时间没有响应，请联系管理员检查。'
    case 'WORKER_CRASHED':
      return '任务意外中断，请刷新查看是否恢复。'
    case 'RUNTIME_UNAVAILABLE':
      return '检测服务暂时无法连接，请稍后刷新查看状态。'
    case 'PLUGIN_MISSING':
    case 'MODEL_MISSING':
      return '当前节点缺少检测所需的文件，请联系管理员补齐。'
    case 'INVALID_SPEC':
    case 'DUPLICATE_BINDING_ID':
      return '任务设置有误，请检查检测场景和模型设置。'
    default:
      return '请刷新查看任务状态。若仍有异常，请将排查信息发给管理员。'
  }
}
