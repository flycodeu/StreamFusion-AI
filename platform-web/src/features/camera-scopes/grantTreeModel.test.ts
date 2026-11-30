import { describe, expect, it } from 'vitest'
import type { CameraGroup } from '../../api/camera-groups/types'
import type { ScopeCamera } from '../../api/camera-scopes/types'
import { groupTree } from '../camera-groups/tree'
import {
  buildScopeTreeNodes,
  computeGroupCheckState,
  groupDevicesByGroup,
  indexGroupMaps,
  isGroupCoveredBy,
  mergeDeviceEntries,
} from './grantTreeModel'

function makeGroup(
  id: string,
  name: string,
  parentId: string | null = null,
  sortOrder = 0,
): CameraGroup {
  return {
    groupId: id,
    name,
    remark: null,
    parentId,
    sortOrder,
    hasChildren: false,
    version: '0',
    visibleDeviceCount: 2,
    countObservedAt: '2026-10-01T00:00:00Z',
  }
}

function makeCamera(
  overrides: Partial<ScopeCamera> & { deviceId: string; name: string },
): ScopeCamera {
  return {
    groupIds: [],
    groupId: null,
    path: null,
    lifecycle: 'ENABLED',
    ...overrides,
  }
}

describe('grantTreeModel', () => {
  const roots = groupTree([
    makeGroup('10', '园区', null, 0),
    makeGroup('11', '北门', '10', 0),
    makeGroup('12', '南门', '10', 1),
    makeGroup('13', '车道A', '11', 0),
    makeGroup('14', '车道B', '11', 1),
  ])
  const { groupById } = indexGroupMaps(roots)

  it('indexes multi-group devices and and builds paginated tree nodes', () => {
    const merged = mergeDeviceEntries(new Map(), [
      makeCamera({ deviceId: '100', name: 'NVR通道', groupIds: ['11', '12'] }),
      makeCamera({ deviceId: '2', groupIds: ['11'], name: '独立相机', path: '园区 / 北门' }),
      makeCamera({ deviceId: '3', name: '未归档相机' }),
    ])
    const grouped = groupDevicesByGroup(merged.values(), groupById)

    expect(grouped.byGroup.get('11')?.map((c) => c.deviceId)).toEqual(['100', '2'])
    expect(grouped.byGroup.get('12')?.map((c) => c.deviceId)).toEqual(['100'])
    expect(grouped.ungrouped.map((c) => c.deviceId)).toEqual(['3'])

    const nodes = buildScopeTreeNodes(roots, grouped, {
      '11': { page: 1, total: 2, loading: false, error: null },
      '12': { page: 1, total: 150, loading: false, error: null },
    })
    const north = nodes[0]!.children.find((n) => n.groupId === '11')!
    const south = nodes[0]!.children.find((n) => n.groupId === '12')!
    expect(north.children.some((n) => n.kind === 'action')).toBe(false)
    expect(south.children.find((n) => n.kind === 'action')?.name).toBe('加载更多相机')
    expect(nodes.at(-1)?.key).toBe('device:3')
  })

  it('computes ancestor coverage and indeterminate group check states', () => {
    const grouped = groupDevicesByGroup(
      [makeCamera({ deviceId: '90', name: '入口球机', groupIds: ['13'] })],
      groupById,
    )

    expect(isGroupCoveredBy('13', new Set(['10']), groupById, false)).toBe(true)
    expect(isGroupCoveredBy('13', new Set(['12']), groupById, false)).toBe(false)

    const rootState = computeGroupCheckState('10', {
      allMode: false,
      selectedGroupSet: new Set(),
      selectedDeviceSet: new Set(['90']),
      groupById,
      byGroup: grouped.byGroup,
    })
    expect(rootState).toEqual({ checked: false, indeterminate: true })
  })
})
