import type { CameraGroup } from '../../api/camera-groups/types'
import type { PreviewChannel, PreviewDevice } from '../../api/preview/types'
import { groupTree } from '../camera-groups/tree'
import type { PreviewChildPage } from './usePreviewCatalog'

export type PreviewCatalogNode = {
  key: string
  label: string
  children: PreviewCatalogNode[]
} & (
  | { kind: 'group' }
  | { kind: 'device'; device: PreviewDevice }
  | { kind: 'channel'; channel: PreviewChannel }
  | { kind: 'action'; deviceId: string; loading: boolean }
)

export function buildPreviewTree(
  devices: PreviewDevice[],
  groups: CameraGroup[],
  pages: ReadonlyMap<string, PreviewChildPage>,
): PreviewCatalogNode[] {
  const byGroup = new Map<string, PreviewCatalogNode>()
  const convert = (items: ReturnType<typeof groupTree>): PreviewCatalogNode[] =>
    items.map((group) => {
      const node: PreviewCatalogNode = {
        key: `group:${group.groupId}`,
        label: group.name,
        kind: 'group',
        children: convert(group.children),
      }
      byGroup.set(group.groupId, node)
      return node
    })
  const roots = convert(groupTree(groups))
  const ungrouped: PreviewCatalogNode = {
    key: 'group:ungrouped',
    label: '未分组',
    kind: 'group',
    children: [],
  }
  for (const device of devices) {
    const parent = device.groupIds.map((id) => byGroup.get(id)).find((group) => group) ?? ungrouped
    const page = pages.get(device.deviceId)
    const children: PreviewCatalogNode[] = (page?.channels ?? []).map((channel) => ({
      key: `channel:${channel.channelId}`,
      label: channel.name,
      kind: 'channel',
      channel,
      children: [],
    }))
    if (!page?.page || page.failed || page.channels.length < page.total) {
      const label = page?.loading
        ? '正在加载…'
        : page?.failed
          ? '加载失败，点击重试'
          : page?.page
            ? '加载更多通道'
            : '展开读取通道'
      children.push({
        key: `action:${device.deviceId}`,
        label,
        kind: 'action',
        deviceId: device.deviceId,
        loading: page?.loading ?? false,
        children: [],
      })
    }
    parent.children.push({
      key: `device:${device.deviceId}`,
      label: device.name,
      kind: 'device',
      device,
      children,
    })
  }
  if (ungrouped.children.length) roots.push(ungrouped)
  const prune = (items: PreviewCatalogNode[]): PreviewCatalogNode[] =>
    items.filter((node) => {
      node.children = prune(node.children)
      return node.kind !== 'group' || node.children.length > 0
    })
  return prune(roots)
}
