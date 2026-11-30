import type { ScopeCamera } from '../../api/camera-scopes/types'
import type { GroupNode } from '../camera-groups/tree'

export interface ScopeTreeNode {
  key: string
  groupId: string
  deviceId?: string
  groupIds?: string[]
  kind: 'group' | 'camera' | 'action'
  name: string
  path: string
  cameraCount: number | null
  lifecycle?: string
  children: ScopeTreeNode[]
}

export interface GroupPageState {
  page: number
  total: number
  loading: boolean
  error: unknown
}

export function mergeDeviceEntries(
  current: ReadonlyMap<string, ScopeCamera>,
  items: ScopeCamera[],
): Map<string, ScopeCamera> {
  const next = new Map(current)
  for (const item of items) {
    const key = item.deviceId
    next.set(key, item)
  }
  return next
}

export function indexGroupMaps(roots: GroupNode[]): {
  groupById: Map<string, GroupNode>
} {
  const groupById = new Map<string, GroupNode>()
  const visit = (items: GroupNode[]) => {
    for (const item of items) {
      groupById.set(item.groupId, item)
      visit(item.children)
    }
  }
  visit(roots)
  return { groupById }
}

export function groupDevicesByGroup(
  cameras: Iterable<ScopeCamera>,
  groupById: ReadonlyMap<string, GroupNode>,
): { byGroup: Map<string, ScopeCamera[]>; ungrouped: ScopeCamera[] } {
  const byGroup = new Map<string, ScopeCamera[]>()
  const ungrouped: ScopeCamera[] = []
  for (const cam of cameras) {
    const knownGroups = [...new Set(cam.groupIds)].filter((id) => groupById.has(id))
    for (const gid of knownGroups) {
      const list = byGroup.get(gid) ?? []
      list.push(cam)
      byGroup.set(gid, list)
    }
    if (!knownGroups.length) {
      ungrouped.push(cam)
    }
  }
  return { byGroup, ungrouped }
}

function pageActions(
  groupId: string,
  path: string,
  groupPages: Record<string, GroupPageState>,
): ScopeTreeNode[] {
  const page = groupPages[groupId]
  if (page && !page.loading && !page.error && page.page * 100 >= page.total) return []
  return [
    {
      key: `action:${groupId}`,
      groupId,
      kind: 'action',
      path,
      name: page?.error
        ? '读取失败，重试'
        : page?.loading
          ? '加载中…'
          : page
            ? '加载更多相机'
            : '加载相机',
      cameraCount: 0,
      children: [],
    },
  ]
}

export function buildScopeTreeNodes(
  roots: GroupNode[],
  grouped: { byGroup: ReadonlyMap<string, ScopeCamera[]>; ungrouped: ScopeCamera[] },
  groupPages: Record<string, GroupPageState>,
): ScopeTreeNode[] {
  const build = (items: GroupNode[]): ScopeTreeNode[] =>
    items.map((node) => {
      const childGroups = build(node.children)
      const directCameras = (grouped.byGroup.get(node.groupId) ?? []).map((cam): ScopeTreeNode => ({
        key: `device:${node.groupId}:${cam.deviceId}`,
        groupId: node.groupId,
        deviceId: cam.deviceId,
        groupIds: cam.groupIds,
        kind: 'camera',
        name: cam.name,
        path: `${node.path} / ${cam.name}`,
        cameraCount: 0,
        lifecycle: cam.lifecycle,
        children: [],
      }))
      return {
        key: node.groupId,
        groupId: node.groupId,
        kind: 'group',
        name: node.name,
        path: node.path,
        cameraCount: node.visibleDeviceCount ?? null,
        children: [
          ...childGroups,
          ...directCameras,
          ...pageActions(node.groupId, node.path, groupPages),
        ],
      }
    })

  const result = build(roots)
  for (const cam of grouped.ungrouped) {
    result.push({
      key: `device:${cam.deviceId}`,
      groupId: cam.groupId ?? '',
      deviceId: cam.deviceId,
      groupIds: cam.groupIds,
      kind: 'camera',
      name: cam.name,
      path: cam.path ? `${cam.path} / ${cam.name}` : cam.name,
      cameraCount: 0,
      lifecycle: cam.lifecycle,
      children: [],
    })
  }
  if (groupPages['']) result.push(...pageActions('', '', groupPages))
  return result
}

export function isGroupCoveredBy(
  groupId: string | null | undefined,
  selectedGroupSet: ReadonlySet<string>,
  groupById: ReadonlyMap<string, GroupNode>,
  allMode: boolean,
): boolean {
  if (allMode) return true
  if (!groupId) return false
  let current = groupById.get(groupId)
  for (let depth = 0; current && depth < 16; depth++) {
    if (selectedGroupSet.has(current.groupId)) return true
    current = current.parentId ? groupById.get(current.parentId) : undefined
  }
  return false
}

function collectDescendantGroupIds(
  groupId: string,
  groupById: ReadonlyMap<string, GroupNode>,
): string[] {
  const result: string[] = []
  const visit = (node: GroupNode | undefined) => {
    if (!node) return
    result.push(node.groupId)
    for (const child of node.children) visit(child)
  }
  visit(groupById.get(groupId))
  return result
}

export function computeGroupCheckState(
  groupId: string,
  options: {
    allMode: boolean
    selectedGroupSet: ReadonlySet<string>
    selectedDeviceSet: ReadonlySet<string>
    groupById: ReadonlyMap<string, GroupNode>
    byGroup: ReadonlyMap<string, ScopeCamera[]>
  },
): { checked: boolean; indeterminate: boolean } {
  if (
    options.allMode ||
    isGroupCoveredBy(groupId, options.selectedGroupSet, options.groupById, options.allMode)
  ) {
    return { checked: true, indeterminate: false }
  }
  const gids = collectDescendantGroupIds(groupId, options.groupById)
  const cams = new Map<string, ScopeCamera>()
  for (const gid of gids) {
    for (const cam of options.byGroup.get(gid) ?? []) cams.set(cam.deviceId, cam)
  }
  const anyDirectDevice = [...cams.values()].some((cam) =>
    options.selectedDeviceSet.has(cam.deviceId),
  )
  const anySubgroupSelected = gids.some((gid) => options.selectedGroupSet.has(gid))
  return {
    checked: false,
    indeterminate: anySubgroupSelected || anyDirectDevice,
  }
}
