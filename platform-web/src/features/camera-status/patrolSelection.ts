import type { PatrolDevice } from '../../api/camera-status/planTargets'

export function mergePatrolDevices(current: PatrolDevice[], incoming: PatrolDevice[]) {
  return [...new Map([...current, ...incoming].map((item) => [item.deviceId, item])).values()]
}

export function changePatrolSelection(
  current: readonly string[],
  affected: readonly string[],
  checked: boolean,
) {
  const ids = new Set(current)
  for (const id of affected) {
    if (checked) ids.add(id)
    else ids.delete(id)
  }
  return [...ids]
}
