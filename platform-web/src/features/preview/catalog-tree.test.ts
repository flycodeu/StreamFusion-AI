import { describe, expect, it } from 'vitest'
import type { CameraGroup } from '../../api/camera-groups/types'
import type { PreviewDevice, PreviewChannel } from '../../api/preview/types'
import { buildPreviewTree } from './catalog-tree'

function group(groupId: string, name: string, parentId: string | null = null): CameraGroup {
  return {
    groupId,
    parentId,
    name,
    sortOrder: 0,
    remark: null,
    version: '1',
    hasChildren: false,
    visibleDeviceCount: 0,
    countObservedAt: null,
  }
}
describe('device-first preview tree', () => {
  const device: PreviewDevice = {
    deviceId: '10',
    name: 'NVR',
    channelCount: 16,
    groupIds: ['2', '3'],
  }
  const channel: PreviewChannel = {
    channelId: '21',
    deviceId: '10',
    name: '东门',
    deviceName: 'NVR',
    profiles: [],
  }

  it('renders one unloaded device across overlapping groups without duplicating it', () => {
    const roots = buildPreviewTree(
      [device],
      [group('1', '厂区'), group('2', '线/一', '1'), group('3', '线/一', '1')],
      new Map(),
    )
    const groups = roots[0]!.children
    expect(groups).toHaveLength(1)
    const node = groups[0]!.children[0]!
    expect(node).toMatchObject({ key: 'device:10', kind: 'device', device: { channelCount: 16 } })
    expect(node.children[0]).toMatchObject({ kind: 'action', deviceId: '10' })
  })

  it('adds fetched channels to the same device and keeps the load-more action', () => {
    const roots = buildPreviewTree(
      [device],
      [],
      new Map([['10', { channels: [channel], page: 1, total: 16, loading: false, failed: false }]]),
    )
    expect(roots[0]!.children[0]!.children.map((row) => row.key)).toEqual([
      'channel:21',
      'action:10',
    ])
  })
})
