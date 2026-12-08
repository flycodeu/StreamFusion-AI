import type { LocalTaskItem } from './localTypes'

export interface PlatformTaskItem {
  assignmentId: string
  version: number
  taskId: string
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
  specJson: string
}

export interface UnifiedRow {
  rowKey: string
  origin: 'LOCAL' | 'PLATFORM'
  localId?: number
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
  message?: string | null
  digestShort: string
  specJson: string
  rawLocal?: LocalTaskItem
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
      return '重试恢复'
    case RUN_STATE.DEGRADED:
      return '降级运行'
    case RUN_STATE.STOPPING:
      return '停止中'
    case RUN_STATE.STOPPED:
      return '已停止'
    case RUN_STATE.FAILED:
      return '运行异常'
    case RUN_STATE.PENDING_START:
      return '待启动'
    default:
      return state || '待启动'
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
      return 'danger'
    default:
      return 'info'
  }
}

export function failureAdvice(reasonCode: string | null | undefined): string {
  switch (reasonCode) {
    case 'STREAM_FORBIDDEN':
      return '节点未获平台允许接收含鉴权码流，请在平台节点编辑页启用或移除摄像头账密后重试。'
    case 'CAPACITY_EXCEEDED':
      return '节点已达并发软上限或槽位已满，请先停止空闲任务或调大最大并发数。'
    case 'INSUFFICIENT_VRAM':
      return '节点显卡可用显存低于安全阈值，请释放显存占用或调整最小剩余显存参数。'
    case 'WORKER_STALLED':
      return 'Worker 心跳超时已被看门狗熔断，请查看运行日志定位解码或推理阻塞。'
    case 'INVALID_SPEC':
      return '任务参数或快照校验未通过，请检查场景与模型配置后重试。'
    default:
      return 'Worker 进程异常退出且超过重试次数，请查看节点与 Runtime 运行日志。'
  }
}
