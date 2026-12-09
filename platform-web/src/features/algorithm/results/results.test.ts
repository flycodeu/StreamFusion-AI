import { describe, expect, it } from 'vitest'
import { allVisible, recentWeek, score } from './model'
import { singleScope, toggleScope, type TreeItem } from './scope'

const parent: TreeItem = { id: '1', name: '厂区', parentId: null, kind: 'GROUP' }
const a: TreeItem = { id: '2', name: '东门', parentId: '1', kind: 'GROUP' }
const b: TreeItem = { id: '3', name: '仓库', parentId: null, kind: 'GROUP' }
const cam: TreeItem = { id: '2', name: '通道', parentId: '2', kind: 'CAMERA' }
const groups = new Map([parent, a, b].map((g) => [g.id, g]))
const cameras = new Map([[cam.id, cam.parentId]])

describe('识别结果范围及日期', () => {
  it('按上海当地日期跨年计算含当天的七天', () => {
    expect(recentWeek(new Date('2026-12-31T16:00:00Z'))).toEqual(['2026-12-26', '2027-01-01'])
    expect(recentWeek(new Date('2026-12-31T15:59:59Z'))).toEqual(['2026-12-25', '2026-12-31'])
  })
  it('区分无分数、零分与实际分数', () => {
    expect(score(null)).toBe('无评分')
    expect(score(0)).toBe('0%')
    expect(score(0.94)).toBe('94%')
  })
  it('组与通道 ID 独立，父组涵盖下级，取消最后一项后保留指定范围', () => {
    let scope = singleScope(cam)
    expect(scope).toMatchObject({ groupIds: [], cameraIds: ['2'] })
    scope = toggleScope(scope, b, groups, cameras)
    expect(scope).toMatchObject({ groupIds: ['3'], cameraIds: ['2'] })
    scope = toggleScope(scope, parent, groups, cameras)
    expect(scope).toMatchObject({ groupIds: ['3', '1'], cameraIds: [] })
    scope = toggleScope(scope, parent, groups, cameras)
    expect(toggleScope(scope, b, groups, cameras)).toEqual({
      scopeMode: 'SELECTED',
      groupIds: [],
      cameraIds: [],
    })
    expect(allVisible().scopeMode).toBe('ALL_VISIBLE')
  })
})
