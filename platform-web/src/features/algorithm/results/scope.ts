import type { Option, Scope } from './model'

export type TreeItem = Option & { kind: 'GROUP' | 'CAMERA' }

export function ancestry(parent: string | null, groups: ReadonlyMap<string, Option>) {
  const path: string[] = []
  while (parent && !path.includes(parent) && path.length < 16) {
    path.push(parent)
    parent = groups.get(parent)?.parentId ?? null
  }
  return path
}

export function singleScope(item: TreeItem): Scope {
  return {
    scopeMode: 'SELECTED',
    groupIds: item.kind === 'GROUP' ? [item.id] : [],
    cameraIds: item.kind === 'CAMERA' ? [item.id] : [],
  }
}

export function toggleScope(
  scope: Scope,
  item: TreeItem,
  groups: ReadonlyMap<string, Option>,
  parents: ReadonlyMap<string, string | null>,
): Scope {
  const groupIds = new Set(scope.groupIds)
  const cameraIds = new Set(scope.cameraIds)
  if (item.kind === 'CAMERA') {
    if (cameraIds.has(item.id)) cameraIds.delete(item.id)
    else cameraIds.add(item.id)
  } else if (groupIds.has(item.id)) groupIds.delete(item.id)
  else {
    for (const id of groupIds)
      if (ancestry(groups.get(id)?.parentId ?? null, groups).includes(item.id)) groupIds.delete(id)
    for (const id of cameraIds)
      if (ancestry(parents.get(id) ?? null, groups).includes(item.id)) cameraIds.delete(id)
    groupIds.add(item.id)
  }
  return { scopeMode: 'SELECTED', groupIds: [...groupIds], cameraIds: [...cameraIds] }
}
