import type { MenuRoute } from '../features/auth/api/types'

export function findMenuPagePath(
  routes: readonly MenuRoute[],
  componentKey: string,
  moduleKey?: string,
  visibleOnly = false,
): string | null {
  for (const route of routes) {
    if (visibleOnly && !route.visible) continue
    if (
      route.type === 'PAGE' &&
      route.componentKey === componentKey &&
      (moduleKey === undefined || route.moduleKey === moduleKey)
    )
      return route.path
    const child = findMenuPagePath(route.children, componentKey, moduleKey, visibleOnly)
    if (child) return child
  }
  return null
}

export function findPreviewPath(routes: readonly MenuRoute[]): string | null {
  return findMenuPagePath(routes, '/preview/Center', 'camera')
}
