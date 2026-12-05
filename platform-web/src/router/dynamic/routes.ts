import type { RouteRecordRaw } from 'vue-router'
import type { MenuRoute } from '../../features/auth/api/types'
import { normalizeViewPath, resolvePage, securityAlertsComponentPath } from './views'
import { fixedPaths } from '../fixed'

export { fixedPaths } from '../fixed'
const securityAlertsPath = '/monitor/security-alerts'
const reservedRoots = new Set([
  ...fixedPaths,
  '/api',
  '/auth',
  '/actuator',
  '/assets',
  '/src',
  '/public',
  '/node_modules',
])

export function isSecurityAlertsPage(path: string | null, componentPath: string | null): boolean {
  return componentPath === securityAlertsComponentPath || path?.toLowerCase() === securityAlertsPath
}

export function validMenuPath(path: string | null): path is string {
  if (!path || path.length > 200 || !/^\/[A-Za-z0-9_-]+(?:\/[A-Za-z0-9_-]+)*$/.test(path))
    return false
  const root = `/${path.split('/')[1]}`.toLowerCase()
  return !reservedRoots.has(root)
}

export interface MenuNavigation {
  id: string
  title: string
  icon: string | null
  path?: string
  children: MenuNavigation[]
}

export function buildMenuRoutes(
  menus: MenuRoute[],
  modules: string[],
  {
    resolve = resolvePage,
    isSuperAdmin = false,
  }: {
    resolve?: typeof resolvePage
    isSuperAdmin?: boolean
  } = {},
): { records: RouteRecordRaw[]; navigation: MenuNavigation[] } {
  const records: RouteRecordRaw[] = []
  const paths = new Set<string>()
  const keys = new Set<string>()
  let auditEntry: { id: string; visible: boolean; ancestors: string[] } | undefined
  const visit = (nodes: MenuRoute[], ancestors: string[] = []): MenuNavigation[] =>
    nodes.flatMap((node) => {
      if (node.type === 'DIRECTORY') {
        const children = visit(node.children, [...ancestors, node.name])
        return node.visible && children.length
          ? [{ id: node.id, title: node.name, icon: node.icon, children }]
          : []
      }
      if (
        !validMenuPath(node.path) ||
        !node.routeName ||
        !/^[A-Za-z][A-Za-z0-9_:-]{0,63}$/.test(node.routeName) ||
        !node.moduleKey ||
        !modules.includes(node.moduleKey) ||
        paths.has(node.path.toLowerCase()) ||
        keys.has(node.routeName.toLowerCase())
      )
        return []
      const componentPath = normalizeViewPath(node.componentKey || node.path)
      if (
        isSecurityAlertsPage(node.path, componentPath) &&
        (!isSuperAdmin || node.moduleKey !== 'audit')
      )
        return []
      if (
        (componentPath === '/system/Security' ||
          node.moduleKey === 'watermark' ||
          node.path.toLowerCase() === '/system/security') &&
        (!isSuperAdmin || node.moduleKey !== 'watermark')
      )
        return []
      if (!auditEntry && componentPath === '/monitor/Audit' && node.moduleKey === 'audit') {
        auditEntry = { id: node.id, visible: node.visible, ancestors }
      }
      paths.add(node.path.toLowerCase())
      keys.add(node.routeName.toLowerCase())
      const component = resolve(componentPath)
      records.push({
        path: node.path,
        name: `page:${node.routeName}`,
        sensitive: true,
        component: component ?? (() => import('../../pages/error/RouteUnavailableView.vue')),
        meta: {
          title: node.name,
          menuId: node.id,
          moduleKey: node.moduleKey,
          breadcrumbs: [...ancestors, node.name],
          componentPath,
          configurationError: !component,
        },
      })
      return node.visible
        ? [{ id: node.id, title: node.name, icon: node.icon, path: node.path, children: [] }]
        : []
    })
  const navigation = visit(menus)
  const anchor = auditEntry
  // Security alerts share the authorized audit PAGE; its menu visibility applies to both entries.
  const securityAlerts =
    isSuperAdmin &&
    anchor &&
    !records.some((record) => record.meta?.componentPath === securityAlertsComponentPath)
      ? visit(
          [
            {
              id: 'builtin:security-alerts',
              name: '安全告警',
              type: 'PAGE',
              routeName: 'MonitorSecurityAlerts',
              path: securityAlertsPath,
              componentKey: securityAlertsComponentPath,
              moduleKey: 'audit',
              icon: 'warning',
              visible: anchor.visible,
              children: [],
            },
          ],
          anchor.ancestors,
        )[0]
      : undefined
  // Old installations may still grant the separate group PAGE. Keep its route,
  // but show only one workspace entry when the camera PAGE is also visible.
  const camera = records.find(
    (r) => r.meta?.moduleKey === 'camera' && r.meta?.componentPath === '/camera/Manage',
  )
  const legacy = new Set(
    records
      .filter(
        (r) => r.meta?.moduleKey === 'camera' && r.meta?.componentPath === '/camera-group/Manage',
      )
      .map((r) => String(r.meta?.menuId)),
  )
  const isVisible = (nodes: MenuNavigation[], id: unknown): boolean =>
    nodes.some((n) => n.id === id || isVisible(n.children, id))
  const hasCamera = camera && isVisible(navigation, camera.meta?.menuId)
  const merge = (nodes: MenuNavigation[]): MenuNavigation[] =>
    nodes.flatMap((node) => {
      if (legacy.has(node.id)) return hasCamera ? [] : [{ ...node, title: '相机管理' }]
      if (!node.path) {
        const children = merge(node.children)
        return children.length ? [{ ...node, children }] : []
      }
      return securityAlerts && node.id === anchor?.id ? [node, securityAlerts] : [node]
    })
  if (hasCamera)
    for (const record of records) {
      if (legacy.has(String(record.meta?.menuId))) record.redirect = { name: camera.name }
    }
  return { records, navigation: merge(navigation) }
}
