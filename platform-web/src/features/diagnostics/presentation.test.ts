import { describe, expect, it } from 'vitest'
import { parseEvent } from './api/api'
import { eventReason, eventResult } from './presentation'
import { moduleNames, actionNames } from '../audit/labels'
import { changeNames, auditChanges } from '../audit/presentation'
import { reasonLabel } from '../camera/status/model/model'

const base = {
  occurredAt: '2026-10-14T12:00:00Z',
  kind: 'REQUEST',
  level: 'WARN',
  status: 409,
  stack: [],
}
describe('diagnostic and audit labels', () => {
  it('preserves IDs as strings and distinguishes a successful request from a camera result', () => {
    const request = parseEvent({ ...base, status: 201, level: 'INFO' })
    expect(eventResult(request)).toBe('请求成功')
    const check = parseEvent({
      ...base,
      kind: 'CAMERA_CHECK',
      state: 'COMPLETED',
      result: 'FAILED',
      planId: '9223372036854775806',
      reasonCode: 'RTSP_TIMEOUT',
    })
    expect(eventResult(check)).toBe('检查异常')
    expect(eventReason(check)).toBe('连接相机超时，请稍后重新检查')
    expect(check.reasonCode).toBe('RTSP_TIMEOUT')
    expect(check.planId).toBe('9223372036854775806')
    expect(eventResult({ ...check, state: 'QUEUED', result: null })).toBe('等待执行')
  })
  it('explains plan conflicts and keeps technical codes outside ordinary labels', () => {
    expect(eventReason(parseEvent({ ...base, reasonCode: 'PLAN_PROFILE_MISSING' }))).toBe(
      '部分设备没有可检查的视频',
    )
    expect(eventReason(parseEvent({ ...base, errorCode: 'CONFLICT' }))).toBe('操作与当前状态冲突')
    expect(eventReason(parseEvent({ ...base, reasonCode: 'PLAN_TARGET_NOT_CHECKABLE' }))).toBe(
      reasonLabel('PLAN_TARGET_NOT_CHECKABLE'),
    )
  })
  it('does not mislabel media or old unlayered events as connection results', () => {
    const media = parseEvent({
      ...base,
      kind: 'CAMERA_CHECK',
      state: 'COMPLETED',
      result: 'FAILED',
      reasonCode: 'MEDIA_NO_FRAMES',
    })
    expect(eventResult(media)).toBe('检查异常')
    expect(eventResult({ ...media, result: 'ACCESSIBLE' })).toBe('检查通过')
    expect(eventResult({ ...media, state: 'FUTURE_STATE', result: null })).toBe('FUTURE_STATE')
    expect(eventResult({ ...media, state: null, result: null })).toBe('状态未确认')
  })
  it('labels the scenario, category and task operations written to the audit log', () => {
    expect(moduleNames.ALGO_SCENARIO).toBe('算法场景')
    expect(actionNames.SCENARIO_CREATE).toBe('新建算法场景')
    expect(actionNames.SCENARIO_UPDATE).toBe('修改算法场景')
    for (const [prefix, actions] of Object.entries({
      SCENARIO: ['ENABLE', 'DISABLE', 'DELETE'],
      SCENARIO_CATEGORY: ['CREATE', 'UPDATE', 'DELETE'],
      TASK: ['CREATE', 'DRAFT', 'PUBLISH', 'START', 'STOP', 'DELETE'],
    })) {
      for (const action of actions)
        expect(actionNames[`${prefix}_${action}`]).toMatch(/[\u4e00-\u9fff]/)
    }
  })
  it('covers camera modules, operations and safe change fields', () => {
    for (const name of [
      'CAMERA',
      'CAMERA_DEVICE',
      'CAMERA_PROFILE',
      'CAMERA_SOURCE',
      'CAMERA_GROUP',
      'CAMERA_SCOPE',
      'CAMERA_STATUS_PLAN',
    ])
      expect(moduleNames[name]).toMatch(/[\u4e00-\u9fff]/)
    for (const name of [
      'CAMERA_CREATE',
      'CAMERA_DEVICE_MOVE',
      'CAMERA_PROFILE_UPDATE',
      'CAMERA_STATUS_PLAN_CREATE',
      'CAMERA_STATUS_PLAN_STOP',
      'CAMERA_STATUS_PLAN_DELETE',
    ])
      expect(actionNames[name]).toMatch(/[\u4e00-\u9fff]/)
    expect(changeNames.intervalMinutes).toBe('检测间隔（分钟）')
    const changes = auditChanges({
      changes: {
        afterState: 'ACTIVE',
        beforeLifecycle: 'DISABLED',
        enabled: 'true',
        name: 'ACTIVE',
      },
      relations: {},
    })
    expect(changes.map((item) => item.value)).toEqual(['运行中', '已停用', '是', 'ACTIVE'])
  })
  it('rejects malformed rows', () => {
    expect(() => parseEvent({ ...base, durationMs: '12' })).toThrow()
  })
})
