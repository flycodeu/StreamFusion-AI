import { describe, expect, it, vi } from 'vitest'
import type { MenuRoute } from '../../features/auth/api/types'
import { buildMenuRoutes, fixedPaths, isSecurityAlertsPage, validMenuPath } from './routes'
import { createPageResolver } from './views'
import type { PageLoader } from './views'

const cameraPage: PageLoader = async () => ({ default: { name: 'CameraManage' } })
const resolve = createPageResolver({ '../../views/camera/manage.vue': cameraPage })

function page(values: Partial<MenuRoute> = {}): MenuRoute {
  return {
    id: '100',
    name: '相机管理',
    type: 'PAGE',
    icon: 'camera',
    visible: true,
    routeName: 'camera:manage',
    path: '/camera/manage',
    componentKey: null,
    moduleKey: 'camera',
    children: [],
    ...values,
  }
}

function directory(children: MenuRoute[], values: Partial<MenuRoute> = {}): MenuRoute {
  return page({
    id: '10',
    name: '设备管理',
    type: 'DIRECTORY',
    routeName: null,
    path: null,
    moduleKey: null,
    children,
    ...values,
  })
}

describe('backend menu route assembly', () => {
  it('keeps the status PAGE independent from camera management under the same module grant', () => {
    const statusPage: PageLoader = async () => ({ default: { name: 'CameraStatus' } })
    const resolver = createPageResolver({
      '../../views/camera/Manage.vue': cameraPage,
      '../../views/camera/Status.vue': statusPage,
    })
    const result = buildMenuRoutes(
      [
        directory([
          page({ componentKey: '/camera/Manage' }),
          page({
            id: '1106',
            name: '相机状态',
            routeName: 'CameraStatus',
            path: '/camera/status',
            componentKey: '/camera/Status',
          }),
        ]),
      ],
      ['camera'],
      { resolve: resolver },
    )
    expect(result.records).toHaveLength(2)
    expect(result.records[1]).toMatchObject({
      path: '/camera/status',
      name: 'page:CameraStatus',
      component: statusPage,
      meta: { moduleKey: 'camera', componentPath: '/camera/Status', configurationError: false },
    })
    expect(result.navigation[0]?.children).toHaveLength(2)
    expect(result.records[1]?.redirect).toBeUndefined()
  })
  it('merges legacy camera group navigation while preserving old links and PAGE grants', () => {
    const camera = page({ componentKey: '/camera/Manage' })
    const groups = page({
      id: '1103',
      name: '视频分组',
      path: '/camera/groups',
      routeName: 'CameraGroups',
      componentKey: '/camera-group/Manage',
    })
    const both = buildMenuRoutes([directory([camera, groups])], ['camera'], {
      resolve: () => cameraPage,
    })
    expect(both.navigation[0]?.children).toHaveLength(1)
    expect(both.records).toHaveLength(2)
    expect(both.records[1]?.redirect).toEqual({ name: 'page:camera:manage' })
    const onlyGroup = buildMenuRoutes([directory([groups])], ['camera'], {
      resolve: () => cameraPage,
    })
    expect(onlyGroup.navigation[0]?.children[0]).toMatchObject({
      title: '相机管理',
      path: '/camera/groups',
    })
    expect(onlyGroup.records[0]?.redirect).toBeUndefined()
    const hiddenCamera = buildMenuRoutes(
      [directory([{ ...camera, visible: false }, groups])],
      ['camera'],
      { resolve: () => cameraPage },
    )
    expect(hiddenCamera.navigation[0]?.children[0]?.path).toBe('/camera/groups')
  })
  it('preserves server navigation order without classifying translated directory titles', () => {
    const menus = [
      directory([page()], { id: '1100', name: '视频管理' }),
      directory([page({ id: '201', routeName: 'newBusiness', path: '/business/new' })], {
        id: '200',
        name: '系统管理',
      }),
      directory([page({ id: '301', routeName: 'settings', path: '/settings/manage' })], {
        id: '300',
        name: '基础设置',
      }),
      directory([page({ id: '401', routeName: 'monitor', path: '/monitor/manage' })], {
        id: '400',
        name: '运行面板',
      }),
    ]
    expect(
      buildMenuRoutes(menus, ['camera'], { resolve }).navigation.map((item) => item.id),
    ).toEqual(['1100', '200', '300', '400'])
  })

  it.each(['/public', '/Public/file', '/node_modules', '/NODE_MODULES/vue'])(
    'rejects reserved static root %s',
    (path) => {
      expect(validMenuPath(path)).toBe(false)
    },
  )
  it('creates a new module route from its path and key with no frontend registration', () => {
    const result = buildMenuRoutes([directory([page()])], ['camera'], { resolve })
    expect(result.records).toHaveLength(1)
    expect(result.records[0]).toMatchObject({
      path: '/camera/manage',
      name: 'page:camera:manage',
      sensitive: true,
      component: cameraPage,
      meta: {
        menuId: '100',
        moduleKey: 'camera',
        breadcrumbs: ['设备管理', '相机管理'],
        componentPath: '/camera/manage',
        configurationError: false,
      },
    })
    expect(result.navigation).toEqual([
      {
        id: '10',
        title: '设备管理',
        icon: 'camera',
        children: [
          { id: '100', title: '相机管理', icon: 'camera', path: '/camera/manage', children: [] },
        ],
      },
    ])
  })

  it('resolves the component without requiring the URL to match the filename', () => {
    const departmentResolve = createPageResolver({
      '../../views/system/Department.vue': cameraPage,
    })
    const result = buildMenuRoutes(
      [
        page({
          path: '/system/departments',
          routeName: 'departments',
          componentKey: '/system/Department',
          moduleKey: 'departments',
        }),
      ],
      ['departments'],
      { resolve: departmentResolve },
    )
    expect(result.records[0]).toMatchObject({
      path: '/system/departments',
      component: cameraPage,
      meta: { componentPath: '/system/Department', configurationError: false },
    })
  })

  it.each([
    ...fixedPaths,
    '/LOGIN',
    '/login/child',
    '/home/child',
    '/profile/child',
    '/api/camera',
    '/auth/me',
    '/actuator/health',
    '/assets/icon',
    '/src/main',
    '//example.invalid/manage',
    'https://example.invalid/manage',
    '/camera/../manage',
    '/camera/%2e%2e/manage',
    '/camera/%252fmanage',
    '/camera/\\manage',
    '/camera/manage?all=true',
    '/camera/manage#details',
    '/camera/manage.vue',
    '/camera//manage',
    '/camera/manage/',
    `/camera/${'a'.repeat(201)}`,
  ])('cannot replace a fixed route or register an unsafe path: %s', (path) => {
    expect(validMenuPath(path)).toBe(false)
    expect(buildMenuRoutes([page({ path })], ['camera'], { resolve })).toEqual({
      records: [],
      navigation: [],
    })
  })

  it('retains authorized hidden page routes while excluding their navigation entries', () => {
    const result = buildMenuRoutes([page({ visible: false })], ['camera'], { resolve })
    expect(result.records).toHaveLength(1)
    expect(result.navigation).toEqual([])
  })

  it('retains routes under hidden directories and removes their whole navigation branch', () => {
    const result = buildMenuRoutes(
      [directory([directory([page()], { id: '11', name: '相机' })], { visible: false })],
      ['camera'],
      { resolve },
    )
    expect(result.records).toHaveLength(1)
    expect(result.records[0]?.meta?.breadcrumbs).toEqual(['设备管理', '相机', '相机管理'])
    expect(result.navigation).toEqual([])
  })

  it.each([null, '', 'Camera', 'users'])(
    'omits a page without its exact module grant: %s',
    (key) => {
      const resolver = vi.fn(resolve)
      expect(
        buildMenuRoutes([directory([page({ moduleKey: key })])], ['camera'], { resolve: resolver }),
      ).toEqual({
        records: [],
        navigation: [],
      })
      expect(resolver).not.toHaveBeenCalled()
    },
  )

  it('removes authorized-looking menu entries when the session has no module grants', () => {
    expect(buildMenuRoutes([page()], [], { resolve })).toEqual({ records: [], navigation: [] })
  })

  it.each([null, '', '123camera', 'camera.manage', 'camera/manage', `A${'a'.repeat(64)}`])(
    'rejects an invalid or missing unique route key: %s',
    (routeName) => {
      expect(buildMenuRoutes([page({ routeName })], ['camera'], { resolve })).toEqual({
        records: [],
        navigation: [],
      })
    },
  )

  it.each([
    { id: '101', path: '/camera/other', routeName: 'CAMERA:MANAGE' },
    { id: '101', path: '/CAMERA/MANAGE', routeName: 'camera:other' },
  ])('keeps the first route when key or URL collides case-insensitively', (duplicate) => {
    const result = buildMenuRoutes([page(), directory([page(duplicate)])], ['camera'], { resolve })
    expect(result.records).toHaveLength(1)
    expect(result.records[0]?.meta?.menuId).toBe('100')
    expect(result.navigation).toHaveLength(1)
    expect(result.navigation[0]?.id).toBe('100')
  })

  it('does not let an unauthorized entry reserve a legitimate key or URL', () => {
    const result = buildMenuRoutes([page({ id: '99', moduleKey: 'users' }), page()], ['camera'], {
      resolve,
    })
    expect(result.records).toHaveLength(1)
    expect(result.records[0]?.meta?.menuId).toBe('100')
  })

  it.each(['/camera/missing', '/camera/../private'])(
    'keeps a configured but unresolved page visible as a configuration error: %s',
    (componentKey) => {
      const result = buildMenuRoutes([page({ componentKey })], ['camera'], { resolve })
      expect(result.records).toHaveLength(1)
      expect(result.records[0]?.meta?.configurationError).toBe(true)
      expect(result.records[0]?.component).toBeTypeOf('function')
      expect(result.records[0]?.component).not.toBe(cameraPage)
      expect(result.navigation[0]?.path).toBe('/camera/manage')
    },
  )
})

describe('security alerts navigation', () => {
  const audit = page({
    id: '1006',
    name: '操作记录',
    routeName: 'audit',
    path: '/monitor/Audit',
    componentKey: '/monitor/Audit',
    moduleKey: 'audit',
  })
  const explicit = page({
    id: '2010',
    name: '安全告警',
    routeName: 'MonitorSecurityAlerts',
    path: '/monitor/security-alerts',
    componentKey: '/monitor/SecurityAlerts',
    moduleKey: 'audit',
  })
  const securityPage: PageLoader = async () => ({ default: { name: 'MonitorSecurityAlerts' } })
  const options = {
    isSuperAdmin: true,
    resolve: createPageResolver({
      '../../views/monitor/Audit.vue': cameraPage,
      '../../views/monitor/SecurityAlerts.vue': securityPage,
    }),
  }

  it('identifies the built-in path and component when a menu is typed manually', () => {
    expect(isSecurityAlertsPage('/MONITOR/Security-Alerts', null)).toBe(true)
    expect(isSecurityAlertsPage('/audit/custom', explicit.componentKey)).toBe(true)
    expect(isSecurityAlertsPage(audit.path, audit.componentKey)).toBe(false)
  })

  it('adds the alert route beside the authorized audit page without changing the server menu', () => {
    const dirs = [directory([audit, page()], { name: '监控面板' })]
    const result = buildMenuRoutes(dirs, ['audit', 'camera'], options)
    expect(result.navigation[0]?.children.map((item) => item.path)).toEqual([
      '/monitor/Audit',
      '/monitor/security-alerts',
      '/camera/manage',
    ])
    expect(result.records.find((record) => record.path === explicit.path)).toMatchObject({
      name: 'page:MonitorSecurityAlerts',
      component: securityPage,
      meta: { moduleKey: 'audit', breadcrumbs: ['监控面板', '安全告警'] },
    })
    expect(dirs[0]?.children).toHaveLength(2)
  })

  it('requires a super administrator and the effective audit page', () => {
    const menus = [directory([audit])]
    expect(
      buildMenuRoutes(menus, ['audit'], { ...options, isSuperAdmin: false }).records,
    ).toHaveLength(1)
    expect(buildMenuRoutes(menus, [], options).records).toHaveLength(0)
    expect(buildMenuRoutes([], ['audit'], options).records).toHaveLength(0)
    expect(buildMenuRoutes([explicit], ['audit'], { ...options, isSuperAdmin: false })).toEqual({
      records: [],
      navigation: [],
    })
  })

  it('keeps the authorized route usable when its menu entry or directory is hidden', () => {
    const hiddenPage = directory([{ ...audit, visible: false }])
    const hiddenDirectory = directory([audit], { visible: false })
    for (const menu of [hiddenPage, hiddenDirectory]) {
      const result = buildMenuRoutes([menu], ['audit'], options)
      expect(result.navigation).toEqual([])
      expect(result.records.map((record) => record.path)).toContain(explicit.path)
    }
  })

  it('avoids duplicates for an explicitly configured alert page and preserves valid route keys', () => {
    const aliases = [
      { ...explicit, path: '/audit/alerts', routeName: 'CustomAlerts' },
      { ...explicit, path: '/audit/custom', componentKey: '/monitor/Diagnostics' },
    ]
    for (const alias of aliases) {
      const result = buildMenuRoutes([directory([audit, alias])], ['audit'], options)
      expect(result.navigation[0]?.children.map((item) => item.path)).toEqual([
        audit.path,
        alias.path,
      ])
      expect(result.records.map((record) => record.path)).toEqual([audit.path, alias.path])
    }
  })
})
