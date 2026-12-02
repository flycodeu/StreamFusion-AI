/** 巡检相机选择器树节点构建纯函数：支持分组分页懒加载视图与全局搜索结果树组装。 */
import type { PatrolDevice } from '../api/planTargets'
import type { GroupNode } from '../../groups/tree'
import type { DevicePage } from './usePatrolDevicePages'

export interface PickerNode {
  key: string
  kind: 'all' | 'group' | 'camera' | 'action'
  label: string
  groupId?: string
  camera?: PatrolDevice
  children: PickerNode[]
}

export function cameraPickerNode(camera: PatrolDevice, parent: string): PickerNode {
  return {
    key: `${parent}:${camera.deviceId}`,
    kind: 'camera',
    label: camera.name,
    camera,
    children: [],
  }
}

export function actionPickerNode(groupId: string, label: string, actionable = true): PickerNode {
  return {
    key: `action:${groupId}`,
    kind: 'action',
    label,
    groupId: actionable ? groupId : undefined,
    children: [],
  }
}

export function buildPickerTreeNodes(params: {
  groups: GroupNode[]
  groupIndex: Map<string, GroupNode>
  pages: Map<string, DevicePage>
  searching: boolean
  searchPage: DevicePage
  groupError: unknown
}): PickerNode[] {
  const { groups, groupIndex, pages, searching, searchPage, groupError } = params
  const build = (items: GroupNode[]): PickerNode[] =>
    items.flatMap((group): PickerNode[] => {
      const page = pages.get(group.groupId)
      const cameras = searching
        ? searchPage.items.filter((camera) => camera.groupIds.includes(group.groupId))
        : (page?.items ?? [])
      const children = [
        ...build(group.children),
        ...cameras.map((camera) => cameraPickerNode(camera, group.groupId)),
      ]
      if (searching && !children.length) return []
      if (!searching) {
        if (!page?.page || page.error || page.loading || page.page * 50 < page.total) {
          const label = page?.loading
            ? '正在加载…'
            : page?.error
              ? '加载失败，点击重试'
              : page?.page
                ? `加载更多（${page.items.length} / ${page.total}）`
                : '展开加载相机'
          children.push(actionPickerNode(group.groupId, label))
        } else if (!children.length) {
          children.push(actionPickerNode(group.groupId, '暂无可选相机', false))
        }
      }
      return [
        {
          key: `group:${group.groupId}`,
          kind: 'group',
          label: group.name,
          groupId: group.groupId,
          children,
        },
      ]
    })
  const children = build(groups)
  if (searching) {
    children.push(
      ...searchPage.items
        .filter((camera) => !camera.groupIds.some((id) => groupIndex.has(id)))
        .map((camera) => cameraPickerNode(camera, 'search')),
    )
    if (searchPage.error || searchPage.loading || searchPage.page * 20 < searchPage.total) {
      const label = searchPage.loading
        ? '正在搜索…'
        : searchPage.error
          ? '搜索失败，点击重试'
          : `加载更多（${searchPage.items.length} / ${searchPage.total}）`
      children.push(actionPickerNode('search', label))
    } else if (!children.length) {
      children.push(actionPickerNode('search', '没有匹配的相机', false))
    }
  } else if (!children.length && !groupError) {
    children.push(actionPickerNode('empty', '暂无可选分组', false))
  }
  return [{ key: 'all', kind: 'all', label: '全部相机', children }]
}
