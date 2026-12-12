import { ApiRequestError } from '../../../lib/http/error'
import {
  formatResolution,
  runModeLabel,
  scheduleModeLabel,
  statusLabel,
  type Task,
  type Draft,
  type Scene,
} from './model'

export function outcomeUnknown(error: unknown): boolean {
  return (
    error instanceof ApiRequestError &&
    (['REQUEST_TIMEOUT', 'NETWORK_ERROR', 'REQUEST_CANCELLED', 'INVALID_RESPONSE'].includes(
      error.code,
    ) ||
      [502, 503, 504].includes(error.status ?? 0))
  )
}

export function taskStatus(state: string, publishedVersion?: string): string {
  if (state === 'STOPPED' && publishedVersion === '0') return '草稿，尚未启动'
  switch (state) {
    case 'PENDING_SYNC':
      return '等待接收设置'
    case 'REJECTED':
      return '启动未通过'
    case 'WAITING_NODE':
      return '检测尚未开始'
    case 'LOST':
      return '无法确认运行状态'
    case 'LEASE_EXPIRED':
      return '执行期限已到，未收到停止确认'
    case 'ACCEPTED':
      return '已接收设置'
  }
  const label = statusLabel(state)
  return typeof label === 'string' && label !== state ? label : '状态待确认'
}

export function taskListStatus(task: Task): string {
  if (task.actualState === 'WAITING_NODE') {
    if (task.reason === 'SCENARIO_DISABLED') return '场景已停用'
    if (task.reason === 'SOURCE_UNAVAILABLE') return '相机画面不可用'
    if (task.reason === 'SOURCE_CONFIGURATION_CHANGED') return '相机设置已更新'
    if (task.reason === 'RECORDING_NOT_AUTHORIZED') return '点位未授权录像'
    if (!task.reason || task.reason === 'NO_COMPATIBLE_NODE') return '等待处理设备'
  }
  return taskStatus(task.actualState, task.publishedVersion)
}

export function requestedAction(task: Task): string {
  if (task.desiredState === 'RUNNING' && task.actualState !== 'RUNNING') return '已请求启动'
  if (task.desiredState === 'STOPPED' && task.actualState !== 'STOPPED') return '已请求停止'
  return ''
}

export function taskHint(task: Task): string {
  switch (task.reason) {
    case 'SCENARIO_DISABLED':
      return '所选的检测场景已停用，请更换可用场景。'
    case 'SOURCE_UNAVAILABLE':
      return '暂时无法获取相机画面。'
    case 'SOURCE_CONFIGURATION_CHANGED':
      return '相机设置已更新，请检查画面。'
    case 'RECORDING_NOT_AUTHORIZED':
      return '请联系超级管理员核对点位录像授权，或将任务和场景的前后录像时长设为 0 秒后重新发布。'
    case 'NO_COMPATIBLE_NODE':
      return '正在等待可用的处理设备。'
  }
  switch (task.actualState) {
    case 'LOST':
      return '暂时无法联系处理设备，请稍后刷新状态。'
    case 'FAILED':
    case 'REJECTED':
      return '请检查任务设置，仍无法运行时请联系管理员。'
    case 'WAITING_NODE':
      return '请稍后刷新状态，若仍未开始请联系管理员。'
  }
  return ''
}

export function pendingSettings(task: Task): boolean {
  return (
    task.publishedVersion !== '0' &&
    task.desiredState === 'RUNNING' &&
    task.appliedVersion !== task.publishedVersion
  )
}

export function applicationLabel(task: Task): string {
  if (!pendingSettings(task)) return ''
  return ['PENDING_SYNC', 'STARTING', 'RUNNING', 'ACCEPTED'].includes(task.actualState)
    ? '新设置正在应用'
    : '新设置尚未确认生效'
}

// Compare only the fields included in the published summary. The draft can change independently.
export function publishedSettings(task: Task, draft: Draft, scenes: Scene[]) {
  const names = new Map(scenes.map((scene) => [scene.id, scene.name]))
  const draftScenes = draft.scenarios.map((b) => names.get(b.scenarioId))
  const lines = [
    ['任务名称', task.name, draft.name],
    ['运行方式', runModeLabel(task.runMode), runModeLabel(draft.runMode)],
    [
      '检测场景',
      task.scenarios?.every(Boolean) ? task.scenarios.join('、') || '未选择' : undefined,
      draftScenes.every(Boolean) ? draftScenes.join('、') || '未选择' : '—',
    ],
    ['检测计划模式', scheduleModeLabel(task.scheduleMode), scheduleModeLabel(draft.schedule.mode)],
    [
      '分析分辨率',
      task.inferenceResolution === undefined ? '—' : formatResolution(task.inferenceResolution),
      formatResolution(draft.inferenceResolution),
    ],
  ]
  return lines.map(([label, published, saved]) => {
    const comparable = Boolean(published && published !== '—' && saved && saved !== '—')
    return {
      label,
      published: published || '—',
      saved: saved || '—',
      comparable,
      changed: comparable && published !== saved,
    }
  })
}
