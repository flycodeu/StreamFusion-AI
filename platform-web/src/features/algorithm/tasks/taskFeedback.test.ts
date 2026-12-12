import { expect, it, vi } from 'vitest'
import { ApiRequestError } from '../../../lib/http/error'
import { binding, fresh, schedule, type Scene, type Task } from './model'
import { startupIssue } from './taskEditorHelpers'
import {
  applicationLabel,
  outcomeUnknown,
  publishedSettings,
  requestedAction,
  taskHint,
  taskListStatus,
  taskStatus,
} from './taskFeedback'

const task: Task = {
  id: '1',
  name: '东门',
  cameraId: '1',
  cameraName: '东门相机',
  version: '2',
  publishedVersion: '1',
  appliedVersion: null,
  desiredState: 'RUNNING',
  actualState: 'WAITING_NODE',
  reason: null,
  observedAt: null,
  runMode: 'PRODUCTION',
}
const scene: Scene = {
  id: '3',
  name: '安全帽检测',
  enabled: true,
  defaults: null,
  scenarioCode: 'helmet',
  parameterRevision: null,
}

it('只在实际运行时显示运行中，等待原因按场景解释', () => {
  expect(taskStatus(task.actualState)).toBe('检测尚未开始')
  expect(requestedAction(task)).toBe('已请求启动')
  expect(taskListStatus(task)).toBe('等待处理设备')
  expect(taskListStatus({ ...task, reason: 'NO_COMPATIBLE_NODE' })).toBe('等待处理设备')
  expect(taskListStatus({ ...task, reason: 'SCENARIO_DISABLED' })).toBe('场景已停用')
  expect(taskListStatus({ ...task, reason: 'SOURCE_UNAVAILABLE' })).toBe('相机画面不可用')
  const denied = { ...task, reason: 'RECORDING_NOT_AUTHORIZED' }
  expect(taskListStatus(denied)).toBe('点位未授权录像')
  expect(taskHint(denied)).toContain('前后录像时长设为 0 秒')
  expect(taskListStatus({ ...task, reason: 'UNKNOWN' })).toBe('检测尚未开始')
  expect(taskListStatus({ ...task, actualState: 'RUNNING' })).toBe('运行中')
  expect(taskHint({ ...task, reason: 'SCENARIO_DISABLED' })).toContain('更换可用场景')
  expect(taskHint({ ...task, reason: 'SOURCE_UNAVAILABLE' })).toContain('无法获取相机画面')
  expect(taskHint({ ...task, reason: 'NO_COMPATIBLE_NODE' })).toContain('等待可用的处理设备')
  expect(taskHint({ ...task, reason: 'OTHER_INTERNAL_CODE' })).not.toContain('OTHER_INTERNAL_CODE')
  expect(taskStatus('UNKNOWN_SERVICE_CODE')).toBe('状态待确认')
  expect(taskStatus('RUNNING')).toBe('运行中')
  expect(taskStatus('STOPPED', '0')).toBe('草稿，尚未启动')
  expect(taskStatus('STOPPED', '1')).toBe('已停止')
  expect(taskStatus('LEASE_EXPIRED')).toBe('执行期限已到，未收到停止确认')
  expect(requestedAction({ ...task, desiredState: 'STOPPED', actualState: 'LEASE_EXPIRED' })).toBe(
    '已请求停止',
  )
  expect(applicationLabel({ ...task, actualState: 'PENDING_SYNC' })).toBe('新设置正在应用')
  expect(applicationLabel({ ...task, actualState: 'STOPPED', desiredState: 'STOPPED' })).toBe('')
  expect(applicationLabel({ ...task, actualState: 'RUNNING', appliedVersion: '1' })).toBe('')
})

it('对照已发布信息和草稿，不推测缺失的发布参数', () => {
  const lines = publishedSettings(task, { ...fresh(), name: task.name, runMode: 'SHADOW' }, [])
  expect(lines.map((line) => line.label)).toEqual([
    '任务名称',
    '运行方式',
    '检测场景',
    '检测计划模式',
    '分析分辨率',
  ])
  expect(lines.filter((line) => !line.comparable).map((line) => line.label)).toEqual([
    '检测场景',
    '检测计划模式',
    '分析分辨率',
  ])
  expect(lines.filter((line) => line.changed)).toEqual([
    { label: '运行方式', published: '正式运行', saved: '试运行', comparable: true, changed: true },
  ])
})

it('区分原画质、未返回的画质和不可见的场景名称', () => {
  const draft = { ...fresh(), name: task.name, scenarios: [binding(scene)] }
  const published = {
    ...task,
    scenarios: [scene.name],
    scheduleMode: draft.schedule.mode,
    inferenceResolution: null,
  }
  const same = publishedSettings(published, draft, [scene])
  expect(same.every((line) => line.comparable && !line.changed)).toBe(true)
  const unavailable = publishedSettings(published, draft, []).find(
    (line) => line.label === '检测场景',
  )
  expect(unavailable).toMatchObject({ changed: false, comparable: false })
})
it('启动校验使用对应场景的生效值，指出时间差并提供定位', () => {
  const b = binding(scene)
  const draft = {
    ...fresh(),
    schedule: { ...schedule('PATROL'), observeSeconds: 5 },
    scenarios: [b],
  }
  const locate = vi.fn()
  const issue = startupIssue(
    'scenarios[0].holdSeconds',
    draft,
    { '3': scene },
    [{ id: b.taskScenarioId, params: { holdSeconds: 8 }, hitRule: null, overlapFraction: null }],
    locate,
  )
  expect(issue.message).toContain('安全帽检测')
  expect(issue.message).toContain('还差 3 秒')
  expect(issue.message).not.toContain('holdSeconds')
  issue.action?.()
  expect(locate).toHaveBeenCalledWith('schedule')
  for (const path of [
    'scenarios[0].sampling',
    'scenarios[0].unknown',
    'scenarios[9].holdSeconds',
    'targetNodeId',
    'streamProfileId',
    'referenceFrame',
    'scenarios',
    'other',
  ]) {
    const mapped = startupIssue(path, draft, { '3': scene }, [], locate)
    expect(mapped.message).not.toContain(path)
    mapped.action?.()
  }
  expect(locate).toHaveBeenCalledWith('scenarios', 0)
  expect(locate).toHaveBeenCalledWith('more')
  expect(locate).toHaveBeenCalledWith('profile')
  expect(locate).toHaveBeenCalledWith('canvas')
})

it('区分结果未知和明确拒绝', () => {
  expect(outcomeUnknown(new ApiRequestError('REQUEST_TIMEOUT', ''))).toBe(true)
  expect(outcomeUnknown(new ApiRequestError('NETWORK_ERROR', ''))).toBe(true)
  expect(outcomeUnknown(new ApiRequestError('HTTP_502', '', { status: 502 }))).toBe(true)
  expect(outcomeUnknown(new ApiRequestError('VERSION_CONFLICT', '', { status: 409 }))).toBe(false)
})
