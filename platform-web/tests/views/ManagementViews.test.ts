// @vitest-environment vue-renderer
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import type { App, Component } from 'vue'
import { node, renderer } from '../support/renderer'
import type { Host as HostNode } from '../support/renderer'
import type { Department } from '../../src/features/department/api/types'
import type { MenuNode } from '../../src/features/menu/api/types'
import type { Role, RoleMenus } from '../../src/features/role/api/types'
import type { UserCredentialResult, UserDetail } from '../../src/features/user/api/types'
import type { AuditDetail, AuditEntry } from '../../src/features/audit/api/types'
import type { IpBlock } from '../../src/features/security/api/types'
import { clearIdentity, setIdentity } from '../../src/session/state'
import DepartmentView from '../../src/views/system/Department.vue'
import MenuView from '../../src/views/system/Menu.vue'
import RoleView from '../../src/views/system/Role.vue'
import UserView from '../../src/views/system/User.vue'
import AuditView from '../../src/views/monitor/Audit.vue'
import LoginRecordTable from '../../src/features/login-records/LoginRecordTable.vue'
import IpBlockPanel from '../../src/features/security/IpBlockPanel.vue'

const api = vi.hoisted(() => ({
  getDepartments: vi.fn(),
  createDepartment: vi.fn(),
  updateDepartment: vi.fn(),
  deleteDepartment: vi.fn(),
  getMenus: vi.fn(),
  deleteMenu: vi.fn(),
  getRoles: vi.fn(),
  createRole: vi.fn(),
  changeRoleStatus: vi.fn(),
  deleteRole: vi.fn(),
  getRoleMenus: vi.fn(),
  setRoleMenus: vi.fn(),
  getUsers: vi.fn(),
  getUser: vi.fn(),
  createUser: vi.fn(),
  updateUser: vi.fn(),
  getRoleOptions: vi.fn(),
  changeUserStatus: vi.fn(),
  getDepartmentOptions: vi.fn(),
  deleteUser: vi.fn(),
  forceLogoutUser: vi.fn(),
  resetUserPassword: vi.fn(),
  getAuditPage: vi.fn(),
  getAuditDetail: vi.fn(),
  getLoginRecords: vi.fn(),
  getIpBlocks: vi.fn(),
  unblockIp: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  confirm: vi.fn(),
  refreshIdentity: vi.fn(),
  replaceRoute: vi.fn(),
}))
vi.mock('../../src/features/department/api/api', () => api)
vi.mock('../../src/features/menu/api/api', () => api)
vi.mock('../../src/features/role/api/api', () => api)
vi.mock('../../src/features/user/api/api', () => api)
vi.mock('../../src/features/audit/api/api', () => api)
vi.mock('../../src/features/login-records/api/api', () => api)
vi.mock('../../src/features/security/api/api', () => api)
vi.mock('../../src/session/session', () => ({ refreshIdentity: api.refreshIdentity }))
vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-router')>()),
  useRoute: () => ({ path: '/system/Menu', query: {}, hash: '' }),
  useRouter: () => ({ replace: api.replaceRoute }),
}))
vi.mock('../../src/components/table/ColumnPicker.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs }) {
        return () => h('ColumnPicker', attrs)
      },
    }),
  }
})
vi.mock('../../src/components/icons/IconPicker.vue', () => ({ default: { render: () => null } }))
vi.mock('element-plus', async () => {
  const { defineComponent, h, inject, provide } = await import('vue')
  const controls = [
    'ElButton',
    'ElForm',
    'ElFormItem',
    'ElInput',
    'ElInputNumber',
    'ElOption',
    'ElPagination',
    'ElSelect',
    'ElSwitch',
    'ElTag',
    'ElTreeSelect',
    'ElCheckbox',
    'ElDatePicker',
    'ElDescriptions',
    'ElDescriptionsItem',
    'ElEmpty',
    'ElTabPane',
    'ElTabs',
    'ElDropdownMenu',
    'ElDropdownItem',
  ]
  const stubs = Object.fromEntries(
    controls.map((name) => [
      name,
      defineComponent({
        inheritAttrs: false,
        setup(_, { attrs, slots }) {
          return () => h(name, attrs, slots.default?.())
        },
      }),
    ]),
  )
  return {
    ...stubs,
    ElDropdown: defineComponent({
      setup(_, { slots }) {
        return () => h('ElDropdown', [slots.default?.(), slots.dropdown?.()])
      },
    }),
    vLoading: {},
    ElMessageBox: { confirm: api.confirm },
    ElMessage: { success: api.success, warning: api.warning },
    ElDrawer: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () => (attrs.modelValue ? h('ElDrawer', attrs, slots.default?.()) : null)
      },
    }),
    ElDialog: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () =>
          attrs.modelValue ? h('ElDialog', attrs, [slots.default?.(), slots.footer?.()]) : null
      },
    }),
    ElTable: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        provide('tableRows', () => attrs.data as unknown[])
        return () => h('ElTable', attrs, slots.default?.())
      },
    }),
    ElTableColumn: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        const rows = inject<() => unknown[]>('tableRows', () => [])
        return () =>
          h(
            'ElTableColumn',
            attrs,
            rows().map((row) => slots.default?.({ row })),
          )
      },
    }),
    ElTree: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, expose }) {
        let selected: string[] = []
        expose({
          setCheckedKeys: (ids: string[]) => {
            selected = ids
          },
          getCheckedKeys: () => selected,
        })
        return () => h('ElTree', attrs)
      },
    }),
  }
})

const apps: App[] = []
async function flush() {
  for (let i = 0; i < 5; i++) {
    await Promise.resolve()
    await nextTick()
  }
}
async function mount(component: Component) {
  const root = node('root')
  const app = renderer.createApp(component)
  apps.push(app)
  app.mount(root)
  await flush()
  return root
}
function findAll(root: HostNode, type: string): HostNode[] {
  return [root, ...root.children.flatMap((child) => findAll(child, type))].filter(
    (item) => item.type === type,
  )
}
function content(root: HostNode): string {
  return root.text + root.children.map(content).join('')
}
function button(root: HostNode, label: string, index = 0): HostNode {
  const found = findAll(root, 'ElButton').filter((item) => content(item) === label)[index]
  expect(found, label).toBeDefined()
  return found!
}
async function click(target: HostNode) {
  expect(target.props.disabled).not.toBe(true)
  await (target.props.onClick as () => unknown)()
  await flush()
}
async function input(target: HostNode, value: string | number) {
  ;(target.props['onUpdate:modelValue'] as (value: string | number) => void)(value)
  await flush()
}
function field(root: HostNode, label: string): HostNode {
  return findAll(root, 'ElFormItem')
    .filter((item) => item.props.label === label)
    .at(-1)!
}
function department(id: string, name: string, children: Department[] = []): Department {
  return { id, name, parentId: null, sortOrder: 0, memberCount: 0, version: '0', children }
}
function role(id: string): Role {
  return {
    id,
    name: `角色${id}`,
    code: `ROLE_${id}`,
    description: null,
    status: 'ENABLED',
    version: '0',
  }
}
function user(id: string): UserDetail {
  return {
    id,
    username: `user${id}`,
    nickname: null,
    avatarKey: null,
    status: 1,
    lockedUntil: null,
    loginRestricted: false,
    departments: [],
    roles: [],
    version: '0',
    phone: null,
    email: null,
    gender: 0,
    mustChangePassword: false,
  }
}
function menu(id: string): MenuNode {
  return {
    id,
    parentId: null,
    name: `菜单${id}`,
    type: 'DIRECTORY',
    icon: null,
    sortOrder: 0,
    visible: true,
    enabled: true,
    version: '0',
    page: null,
    children: [],
  }
}
function audit(id = '1'): AuditEntry {
  return {
    id,
    actorId: '1001',
    username: 'operator',
    nickname: '运维',
    module: 'USER',
    targetId: '2',
    action: 'LOGIN',
    result: 'DENIED',
    reasonCode: 'ACCOUNT_COOLING_DOWN',
    traceId: 'a'.repeat(32),
    createdAt: '2026-09-26T00:00:00Z',
    actor: null,
    target: null,
  }
}
function auditDetail(id = '1'): AuditDetail {
  return { record: audit(id), sourceIp: '127.0.0.1', changes: {}, relations: {} }
}
function ipBlock(id = '1'): IpBlock {
  return {
    id,
    sourceIp: `192.0.2.${id}`,
    status: 'BLOCKED',
    reasonCode: 'LOGIN_FAILURE_THRESHOLD',
    failedAttempts: 20,
    windowSeconds: 600,
    blockedAt: '2026-09-26T00:00:00Z',
    unblockedAt: null,
    unblockedBy: null,
    unblockedByReference: null,
    version: '0',
  }
}
function signInAsSuperAdmin(id = '1001') {
  setIdentity({ user: user(id), modules: ['audit'], roles: [], routes: [], isSuperAdmin: true })
}
function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((done) => {
    resolve = done
  })
  return { promise, resolve }
}
beforeEach(() => {
  vi.resetAllMocks()
  clearIdentity()
  const stored = new Map<string, string>()
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => stored.get(key) ?? null,
    setItem: (key: string, value: string) => stored.set(key, value),
  })
  api.confirm.mockResolvedValue(undefined)
  api.getDepartments.mockResolvedValue([])
  api.getMenus.mockResolvedValue([])
  api.getRoles.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
  api.setRoleMenus.mockResolvedValue(undefined)
  api.getUsers.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
  api.getDepartmentOptions.mockResolvedValue([])
  api.getRoleOptions.mockResolvedValue([])
  api.getAuditPage.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
  api.getLoginRecords.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
  api.getIpBlocks.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
})
afterEach(() => {
  apps.splice(0).forEach((app) => app.unmount())
  vi.unstubAllGlobals()
})

describe('management page interactions', () => {
  it('keeps protected account operations disabled inside the compact menu', async () => {
    signInAsSuperAdmin('1')
    const target = user('1')
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    const root = await mount(UserView)
    for (const label of ['停用账号', '强制登出', '删除用户']) {
      expect(
        findAll(root, 'ElDropdownItem').find((item) => content(item) === label)?.props.disabled,
      ).toBe(true)
    }
    expect(
      findAll(root, 'ElDropdownItem').find((item) => content(item) === '登录记录')?.props.disabled,
    ).toBe(false)
  })

  it('copies only the selected temporary password and clears the result when closed', async () => {
    const target = user('2')
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    api.resetUserPassword.mockResolvedValue({ ...target, temporaryPassword: 'TestOnly123!' })
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const root = await mount(UserView)
    ;(findAll(root, 'ElTable')[0]!.props.onSelectionChange as (rows: UserDetail[]) => void)([
      target,
    ])
    await flush()
    await click(button(root, '批量重置密码'))
    expect(api.confirm).toHaveBeenCalledWith(
      expect.any(String),
      '重置密码',
      expect.objectContaining({ confirmButtonClass: 'el-button--danger' }),
    )
    await click(button(root, '复制'))
    expect(writeText).toHaveBeenCalledExactlyOnceWith('TestOnly123!')
    expect(api.success).toHaveBeenCalledWith('已复制初始密码')
    const result = findAll(root, 'ElDialog').find((item) => item.props.title === '密码重置结果')!
    ;(result.props.onClosed as () => void)()
    await flush()
    expect(content(root)).not.toContain('TestOnly123!')
  })

  it('keeps the password available for manual copying when the clipboard is denied', async () => {
    const target = user('2')
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    api.resetUserPassword.mockResolvedValue({ ...target, temporaryPassword: 'TestOnly123!' })
    vi.stubGlobal('navigator', {
      clipboard: { writeText: vi.fn().mockRejectedValue(new Error('denied')) },
    })
    const root = await mount(UserView)
    ;(findAll(root, 'ElTable')[0]!.props.onSelectionChange as (rows: UserDetail[]) => void)([
      target,
    ])
    await flush()
    await click(button(root, '批量重置密码'))
    await click(button(root, '复制'))
    expect(content(root)).toContain('TestOnly123!')
    expect(api.success).not.toHaveBeenCalledWith('已复制初始密码')
    expect(api.warning).toHaveBeenCalledWith('复制失败，请选中密码手动复制')
  })

  it('confirms forced logout once and refreshes the list', async () => {
    const target = user('2')
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    api.forceLogoutUser.mockResolvedValue({ ...target, version: '1' })
    const root = await mount(UserView)
    const confirmation = deferred<unknown>()
    api.confirm.mockReturnValue(confirmation.promise)
    const control = findAll(root, 'ElDropdownItem').find((item) => content(item) === '强制登出')!
    const handle = control.props.onClick as () => Promise<void>
    const pending = handle()
    await handle()
    expect(api.confirm).toHaveBeenCalledTimes(1)
    expect(api.forceLogoutUser).not.toHaveBeenCalled()
    confirmation.resolve(undefined)
    await pending
    expect(api.forceLogoutUser).toHaveBeenCalledExactlyOnceWith(target)
    expect(api.success).toHaveBeenCalledWith('已强制登出')
    expect(api.getUsers).toHaveBeenCalledTimes(2)
  })

  it('does not force logout after the acting identity changes during confirmation', async () => {
    api.getUsers.mockResolvedValue({ items: [user('2')], total: 1, page: 1, size: 20 })
    const root = await mount(UserView)
    const confirmation = deferred<unknown>()
    api.confirm.mockReturnValue(confirmation.promise)
    const control = findAll(root, 'ElDropdownItem').find((item) => content(item) === '强制登出')!
    const pending = (control.props.onClick as () => Promise<void>)()
    clearIdentity()
    confirmation.resolve(undefined)
    await pending
    expect(api.forceLogoutUser).not.toHaveBeenCalled()
  })

  it('shows required role fields and rejects invalid codes before sending a create request', async () => {
    const root = await mount(RoleView)
    await click(button(root, '新建角色'))
    await click(button(root, '保存'))
    expect(field(root, '角色名称').props.error).toBe('请输入角色名称')
    expect(field(root, '角色编码').props.error).toBe('请输入角色编码')
    await input(findAll(field(root, '角色名称'), 'ElInput')[0]!, '运营')
    await input(findAll(field(root, '角色编码'), 'ElInput')[0]!, 'invalid-code')
    await click(button(root, '保存'))
    expect(field(root, '角色编码').props.error).toContain('大写字母')
    expect(api.createRole).not.toHaveBeenCalled()
    await input(findAll(field(root, '角色编码'), 'ElInput')[0]!, 'OPERATIONS')
    await click(button(root, '保存'))
    expect(api.createRole).toHaveBeenCalledExactlyOnceWith({
      code: 'OPERATIONS',
      name: '运营',
      description: null,
    })
  })

  it('shows an empty department name instead of silently ignoring save', async () => {
    const root = await mount(DepartmentView)
    await click(button(root, '新建部门'))
    await click(button(root, '保存'))
    expect(field(root, '部门名称').props.error).toBe('请输入部门名称')
    expect(api.createDepartment).not.toHaveBeenCalled()
  })

  it('locks a pending save dialog against dismissal or further edits', async () => {
    const pending = deferred<Role>()
    api.createRole.mockReturnValue(pending.promise)
    const root = await mount(RoleView)
    await click(button(root, '新建角色'))
    await input(findAll(field(root, '角色名称'), 'ElInput')[0]!, '运营')
    await input(findAll(field(root, '角色编码'), 'ElInput')[0]!, 'OPERATIONS')
    const saving = (button(root, '保存').props.onClick as () => Promise<void>)()
    await flush()
    const dialog = findAll(root, 'ElDialog')[0]!
    expect(dialog.props['close-on-click-modal']).toBe(false)
    expect(dialog.props['close-on-press-escape']).toBe(false)
    expect(dialog.props['show-close']).toBe(false)
    expect(findAll(dialog, 'ElForm')[0]!.props.disabled).toBe(true)
    expect(button(dialog, '取消').props.disabled).toBe(true)
    pending.resolve(role('1'))
    await saving
    await flush()
    expect(findAll(root, 'ElDialog')).toHaveLength(0)
  })

  it.each([1, 2])(
    'refreshes a filtered user list after disabling its last row on page %s',
    async (initialPage) => {
      const target = user('21')
      api.getUsers.mockResolvedValue({
        items: [target],
        total: 21,
        page: initialPage,
        size: 20,
      })
      api.changeUserStatus.mockResolvedValue({ ...target, status: 2, version: '1' })
      const root = await mount(UserView)
      await input(findAll(field(root, '状态'), 'ElSelect')[0]!, 1)
      const pagination = findAll(root, 'ElPagination')[0]!
      ;(pagination.props['onUpdate:currentPage'] as (value: number) => void)(initialPage)
      api.getUsers.mockClear().mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
      await click(findAll(root, 'ElDropdownItem').find((item) => content(item) === '停用账号')!)
      await flush()
      expect(api.changeUserStatus).toHaveBeenCalledExactlyOnceWith(target, false)
      expect(api.getUsers).toHaveBeenCalledExactlyOnceWith({
        page: 1,
        size: 20,
        keyword: undefined,
        status: 1,
      })
      expect(findAll(root, 'ElTable')[0]!.props.data).toEqual([])
      expect(findAll(root, 'ElPagination')[0]!.props.total).toBe(0)
    },
  )

  it('submits a role status change once and returns from an emptied filtered last page', async () => {
    const target = role('21')
    api.getRoles.mockResolvedValue({ items: [target], total: 21, page: 2, size: 20 })
    const pending = deferred<Role>()
    api.changeRoleStatus.mockReturnValue(pending.promise)
    const root = await mount(RoleView)
    await input(findAll(field(root, '状态'), 'ElSelect')[0]!, 'ENABLED')
    ;(findAll(root, 'ElPagination')[0]!.props['onUpdate:currentPage'] as (value: number) => void)(2)
    api.getRoles.mockClear().mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
    const handler = button(root, '停用').props.onClick as () => Promise<void>
    const changing = handler()
    await handler()
    await flush()
    expect(button(root, '停用').props.loading).toBe(true)
    expect(api.changeRoleStatus).toHaveBeenCalledExactlyOnceWith(target, false)
    pending.resolve({ ...target, status: 'DISABLED', version: '1' })
    await changing
    expect(api.getRoles).toHaveBeenCalledExactlyOnceWith({
      page: 1,
      size: 20,
      keyword: undefined,
      status: 'ENABLED',
    })
  })

  it('does not load another user list after leaving during a status change', async () => {
    const target = user('2')
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    const pending = deferred<UserDetail>()
    api.changeUserStatus.mockReturnValue(pending.promise)
    const root = await mount(UserView)
    api.getUsers.mockClear()
    const changing = (
      findAll(root, 'ElDropdownItem').find((item) => content(item) === '停用账号')!.props
        .onClick as () => Promise<void>
    )()
    apps.pop()!.unmount()
    pending.resolve({ ...target, status: 2 })
    await changing
    expect(api.getUsers).not.toHaveBeenCalled()
  })

  it('returns to the previous page after deleting its last role', async () => {
    api.getRoles.mockResolvedValue({ items: [role('21')], total: 21, page: 2, size: 20 })
    const root = await mount(RoleView)
    const pagination = findAll(root, 'ElPagination')[0]!
    ;(pagination.props['onUpdate:currentPage'] as (value: number) => void)(2)
    await flush()
    api.getRoles.mockClear()
    await click(button(root, '删除'))
    expect(api.deleteRole).toHaveBeenCalledExactlyOnceWith(role('21'))
    expect(api.getRoles).toHaveBeenCalledExactlyOnceWith({
      page: 1,
      size: 20,
      keyword: undefined,
      status: undefined,
    })
  })

  it.each([
    { name: 'user', component: UserView, entry: user, load: api.getUsers, remove: api.deleteUser },
    { name: 'role', component: RoleView, entry: role, load: api.getRoles, remove: api.deleteRole },
  ])(
    'keeps the current $name page when an older deletion finishes after navigation',
    async ({ component, entry, load, remove }) => {
      load.mockResolvedValue({ items: [entry('21')], total: 41, page: 2, size: 20 })
      const pending = deferred<void>()
      remove.mockReturnValue(pending.promise)
      const root = await mount(component)
      const pagination = findAll(root, 'ElPagination')[0]!
      const setPage = pagination.props['onUpdate:currentPage'] as (value: number) => void
      setPage(2)
      const control =
        component === UserView
          ? findAll(root, 'ElDropdownItem').find((item) => content(item) === '删除用户')!
          : button(root, '删除')
      const removing = (control.props.onClick as () => Promise<void>)()
      await flush()
      expect(remove).toHaveBeenCalledOnce()

      setPage(3)
      load.mockResolvedValue({ items: [entry('41')], total: 41, page: 3, size: 20 })
      await (pagination.props.onChange as () => Promise<void>)()
      load.mockClear()
      pending.resolve()
      await removing
      await flush()

      expect(load).toHaveBeenCalledExactlyOnceWith({
        page: 3,
        size: 20,
        keyword: undefined,
        status: undefined,
      })
      expect(findAll(root, 'ElPagination')[0]!.props['current-page']).toBe(3)
      expect(findAll(root, 'ElTable')[0]!.props.data).toEqual([entry('41')])
    },
  )

  it('uses the full department tree for delete protection and parent choices after searching', async () => {
    const child = department('2', '研发')
    const complete = department('1', '公司', [child])
    const filtered = { ...complete, children: [] }
    api.getDepartments.mockImplementation((keyword?: string) =>
      Promise.resolve(keyword ? [filtered] : [complete]),
    )
    const root = await mount(DepartmentView)
    await input(findAll(root, 'ElInput')[0]!, '公司')
    await (findAll(root, 'ElForm')[0]!.props.onSubmit as (event: unknown) => Promise<void>)({
      preventDefault() {},
    })
    await flush()
    expect(button(root, '删除').props.disabled).toBe(true)
    expect(findAll(root, 'ElTableColumn').some((c) => c.props.type === 'selection')).toBe(false)
    expect(findAll(root, 'ElButton').filter((b) => content(b) === '编辑')).toHaveLength(1)
    await click(button(root, '编辑'))
    const parent = field(root, '上级部门')
    expect(findAll(parent, 'ElOption').map((item) => item.props.value)).toEqual([])
  })

  it('requests only menu roots and preserves hidden-child delete protection when filtering', async () => {
    const rootMenu = { ...menu('1'), name: '监控面板', hasChildren: true }
    api.getMenus.mockResolvedValue([rootMenu])
    const root = await mount(MenuView)
    expect(api.getMenus).toHaveBeenCalledExactlyOnceWith({ lazy: true })
    expect(findAll(root, 'ElTable')[0]!.props.defaultExpandAll).toBeUndefined()
    expect(findAll(root, 'ElTable')[0]!.props.lazy).toBe(true)
    await input(findAll(root, 'ElInput')[0]!, '监控')
    api.getMenus.mockClear()
    await (findAll(root, 'ElForm')[0]!.props.onSubmit as (event: unknown) => Promise<void>)({
      preventDefault() {},
    })
    await flush()
    expect(api.getMenus).toHaveBeenCalledExactlyOnceWith({ name: '监控', lazy: true })
    expect(button(root, '删除').props.disabled).toBe(true)
  })

  it('loads direct menu children using the applied filters and permits retry after failure', async () => {
    const rootMenu = { ...menu('1'), hasChildren: true }
    api.getMenus.mockResolvedValue([rootMenu])
    const root = await mount(MenuView)
    await input(findAll(root, 'ElInput')[0]!, '尚未提交的筛选')
    const loadChildren = findAll(root, 'ElTable')[0]!.props.load as (
      row: MenuNode,
      tree: { loading: boolean },
      resolve: (rows: MenuNode[]) => void,
    ) => Promise<void>
    const tree = { loading: true },
      resolve = vi.fn()
    api.getMenus.mockRejectedValueOnce(new Error('offline'))
    await loadChildren(rootMenu, tree, resolve)
    expect(tree.loading).toBe(false)
    expect(resolve).not.toHaveBeenCalled()
    await flush()
    expect(content(root)).toContain('操作未完成')
    const child = { ...menu('2'), parentId: '1' }
    api.getMenus.mockResolvedValueOnce([child])
    await loadChildren(rootMenu, tree, resolve)
    expect(api.getMenus).toHaveBeenLastCalledWith({ lazy: true, parentId: '1' })
    expect(resolve).toHaveBeenCalledExactlyOnceWith([child])
    await flush()
    expect(content(root)).not.toContain('操作未完成')
  })

  it('discards children from a previous menu refresh and loads parent choices only for editing', async () => {
    const rootMenu = { ...menu('1'), hasChildren: true }
    api.getMenus.mockResolvedValue([rootMenu])
    const root = await mount(MenuView)
    const table = findAll(root, 'ElTable')[0]!
    const request = deferred<MenuNode[]>(),
      resolve = vi.fn()
    api.getMenus.mockReturnValueOnce(request.promise)
    const loading = (
      table.props.load as (row: MenuNode, tree: object, resolve: unknown) => Promise<void>
    )(rootMenu, { loading: true }, resolve)
    await click(button(root, '刷新'))
    request.resolve([menu('2')])
    await loading
    expect(resolve).not.toHaveBeenCalled()
    api.getMenus.mockClear().mockResolvedValue([rootMenu])
    expect(findAll(root, 'ElTableColumn').some((c) => c.props.type === 'selection')).toBe(false)
    expect(findAll(root, 'ElButton').filter((b) => content(b) === '编辑')).toHaveLength(1)
    await click(button(root, '编辑'))
    expect(api.getMenus).toHaveBeenCalledExactlyOnceWith({ type: 'DIRECTORY' })
  })

  it('creates users with roles in the same form and cancels without writing', async () => {
    api.getRoleOptions.mockResolvedValue([{ id: '2', code: 'OPS', name: '运维' }])
    api.createUser.mockResolvedValue({ ...user('10'), temporaryPassword: 'TestOnly123!' })
    const root = await mount(UserView)
    await click(button(root, '新建用户'))
    await input(findAll(field(root, '账号'), 'ElInput')[0]!, 'Worker01')
    const roles = findAll(field(root, '角色'), 'ElSelect')[0]!
    ;(roles.props['onUpdate:modelValue'] as (ids: string[]) => void)(['2'])
    await flush()
    await click(button(root, '取消'))
    expect(api.createUser).not.toHaveBeenCalled()
    api.getRoleOptions.mockResolvedValue([{ id: '3', code: 'AUDIT', name: '审计' }])
    api.getDepartmentOptions.mockResolvedValue([{ id: '1', name: '技术部', parentId: null }])
    await click(button(root, '新建用户'))
    expect(api.getRoleOptions).toHaveBeenCalledTimes(2)
    expect(api.getDepartmentOptions).toHaveBeenCalledTimes(2)
    expect(findAll(field(root, '角色'), 'ElOption').map((option) => option.props.value)).toEqual([
      '3',
    ])
    expect(findAll(field(root, '所属部门'), 'ElTreeSelect')[0]!.props.data).toEqual([
      expect.objectContaining({ id: '1', name: '技术部' }),
    ])
    await input(findAll(field(root, '账号'), 'ElInput')[0]!, 'Worker02')
    ;(
      findAll(field(root, '角色'), 'ElSelect')[0]!.props['onUpdate:modelValue'] as (
        ids: string[],
      ) => void
    )(['3'])
    await click(button(root, '保存'))
    expect(api.createUser).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({
        username: 'Worker02',
        roleIds: ['3'],
        departmentIds: [],
      }),
    )
  })

  it('preserves unavailable assigned roles and retains the edit draft on save failure', async () => {
    const target = { ...user('2'), roles: [{ id: '9', code: 'OLD', name: '历史角色' }] }
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    api.getUser.mockResolvedValue(target)
    api.updateUser.mockRejectedValueOnce(new Error('conflict'))
    const root = await mount(UserView)
    expect(findAll(root, 'ElButton').some((item) => content(item) === '角色')).toBe(false)
    await click(button(root, '编辑', 1))
    expect(findAll(field(root, '角色'), 'ElSelect')[0]!.props.modelValue).toEqual(['9'])
    expect(findAll(field(root, '角色'), 'ElOption')[0]!.props.label).toContain('历史角色')
    await input(findAll(field(root, '昵称'), 'ElInput')[0]!, '新昵称')
    await click(button(root, '保存'))
    expect(api.updateUser).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({
        id: '2',
        nickname: '新昵称',
        roleIds: ['9'],
        version: '0',
      }),
    )
    expect(findAll(field(root, '昵称'), 'ElInput')[0]!.props.modelValue).toBe('新昵称')
  })

  it('locks own super administrator role while editing relations in the user form', async () => {
    signInAsSuperAdmin('1')
    const target = { ...user('1'), roles: [{ id: '1', code: 'SUPER_ADMIN', name: '超级管理员' }] }
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    api.getUser.mockResolvedValue(target)
    const root = await mount(UserView)
    await click(button(root, '编辑', 1))
    const roleField = field(root, '角色')
    expect(findAll(roleField, 'ElOption')[0]!.props.disabled).toBe(true)
    ;(findAll(roleField, 'ElSelect')[0]!.props['onUpdate:modelValue'] as (ids: string[]) => void)(
      [],
    )
    await flush()
    expect(findAll(roleField, 'ElSelect')[0]!.props.modelValue).toEqual(['1'])
    expect(findAll(field(root, '昵称'), 'ElInput')[0]!.props.disabled).toBe(true)
  })

  it('rechecks current route permission after saving own roles and omits protected departments', async () => {
    setIdentity({ user: user('1'), modules: ['user'], roles: [], routes: [], isSuperAdmin: false })
    const target = { ...user('1'), roles: [{ id: '2', code: 'OPS', name: '运维' }] }
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    api.getUser.mockResolvedValue(target)
    const root = await mount(UserView)
    await click(button(root, '编辑', 1))
    expect(findAll(field(root, '所属部门'), 'ElTreeSelect')[0]!.props.disabled).toBe(true)
    await click(button(root, '保存'))
    expect(api.updateUser).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({
        id: '1',
        departmentIds: undefined,
        roleIds: ['2'],
      }),
    )
    expect(api.refreshIdentity).toHaveBeenCalledOnce()
    expect(api.replaceRoute).toHaveBeenCalledOnce()
  })

  it('keeps row editing without a duplicate selector for roles', async () => {
    api.getRoles.mockResolvedValue({ items: [role('2')], total: 1, page: 1, size: 20 })
    const root = await mount(RoleView)
    expect(findAll(root, 'ElTableColumn').some((c) => c.props.type === 'selection')).toBe(false)
    expect(findAll(root, 'ElButton').filter((b) => content(b) === '编辑')).toHaveLength(1)
  })

  it('keeps the latest chosen role and its menus together when responses arrive out of order', async () => {
    const first = deferred<RoleMenus>()
    const second = deferred<RoleMenus>()
    api.getRoles.mockResolvedValue({ items: [role('1'), role('2')], total: 2, page: 1, size: 20 })
    api.getRoleMenus.mockImplementation((id: string) =>
      id === '1' ? first.promise : second.promise,
    )
    const root = await mount(RoleView)
    const a = (button(root, '配置页面', 0).props.onClick as () => Promise<void>)()
    const b = (button(root, '配置页面', 1).props.onClick as () => Promise<void>)()
    second.resolve({
      roleId: '2',
      version: '22',
      selectedPageIds: ['202'],
      tree: [{ id: '202', name: '页面2', type: 'PAGE', enabled: true, children: [] }],
    })
    await b
    first.resolve({
      roleId: '1',
      version: '11',
      selectedPageIds: ['101'],
      tree: [{ id: '101', name: '页面1', type: 'PAGE', enabled: true, children: [] }],
    })
    await a
    await flush()
    expect(findAll(root, 'ElDialog')[0]!.props.title).toBe('配置页面 · 角色2')
    await click(button(root, '保存'))
    expect(api.setRoleMenus).toHaveBeenCalledExactlyOnceWith('2', '22', ['202'])
  })

  it('disables superAdminOnly menu nodes and strips them when saving role menus', async () => {
    api.getRoles.mockResolvedValue({ items: [role('2')], total: 1, page: 1, size: 20 })
    api.getRoleMenus.mockResolvedValue({
      roleId: '2',
      version: '22',
      selectedPageIds: ['202', '1015'],
      tree: [
        {
          id: '1001',
          name: '系统管理',
          type: 'DIRECTORY',
          enabled: true,
          superAdminOnly: false,
          children: [
            {
              id: '202',
              name: '用户管理',
              type: 'PAGE',
              enabled: true,
              superAdminOnly: false,
              children: [],
            },
            {
              id: '1015',
              name: '安全设置',
              type: 'PAGE',
              enabled: true,
              superAdminOnly: true,
              children: [],
            },
          ],
        },
      ],
    })
    const root = await mount(RoleView)
    await click(button(root, '配置页面', 0))
    const treeData = findAll(root, 'ElTree')[0]!.props.data as Array<{
      id: string
      disabled: boolean
      children: Array<{ id: string; disabled: boolean; superAdminOnly: boolean }>
    }>
    expect(treeData[0]!.disabled).toBe(false)
    expect(treeData[0]!.children[0]!.disabled).toBe(false)
    expect(treeData[0]!.children[1]!.superAdminOnly).toBe(true)
    expect(treeData[0]!.children[1]!.disabled).toBe(true)
    await click(button(root, '保存'))
    expect(api.setRoleMenus).toHaveBeenCalledExactlyOnceWith('2', '22', ['202'])
  })

  const deleteCases = [
    {
      name: 'role',
      component: RoleView,
      seed: () =>
        api.getRoles.mockResolvedValue({ items: [role('1')], total: 1, page: 1, size: 20 }),
      remove: api.deleteRole,
    },
    {
      name: 'department',
      component: DepartmentView,
      seed: () => api.getDepartments.mockResolvedValue([department('1', '测试部门')]),
      remove: api.deleteDepartment,
    },
    {
      name: 'menu',
      component: MenuView,
      seed: () => api.getMenus.mockResolvedValue([menu('1')]),
      remove: api.deleteMenu,
    },
    {
      name: 'user',
      component: UserView,
      seed: () =>
        api.getUsers.mockResolvedValue({ items: [user('1')], total: 1, page: 1, size: 20 }),
      remove: api.deleteUser,
    },
  ]
  for (const reason of ['unmounted', 'identity-changed']) {
    it.each(deleteCases)(
      `does not delete $name after the page is ${reason} during confirmation`,
      async ({ component, seed, remove }) => {
        seed()
        const confirmation = deferred<unknown>()
        api.confirm.mockReturnValue(confirmation.promise)
        const root = await mount(component)
        const control =
          component === UserView
            ? findAll(root, 'ElDropdownItem').find((item) => content(item) === '删除用户')!
            : button(root, '删除')
        const removing = (control.props.onClick as () => Promise<void>)()
        if (reason === 'unmounted') apps.pop()!.unmount()
        else clearIdentity()
        confirmation.resolve(undefined)
        await removing
        expect(remove).not.toHaveBeenCalled()
      },
    )
  }

  it('does not open a second delete confirmation while one is pending', async () => {
    api.getRoles.mockResolvedValue({ items: [role('1')], total: 1, page: 1, size: 20 })
    const confirmation = deferred<unknown>()
    api.confirm.mockReturnValue(confirmation.promise)
    const root = await mount(RoleView)
    const handler = button(root, '删除').props.onClick as () => Promise<void>
    const first = handler()
    await handler()
    expect(api.confirm).toHaveBeenCalledTimes(1)
    confirmation.resolve(undefined)
    await first
    expect(api.deleteRole).toHaveBeenCalledTimes(1)
  })

  it('does not reset passwords after the account changes during confirmation', async () => {
    const target = user('2')
    api.getUsers.mockResolvedValue({ items: [target], total: 1, page: 1, size: 20 })
    const confirmation = deferred<unknown>()
    api.confirm.mockReturnValue(confirmation.promise)
    const root = await mount(UserView)
    ;(findAll(root, 'ElTable')[0]!.props.onSelectionChange as (rows: UserDetail[]) => void)([
      target,
    ])
    await flush()
    const resetting = (button(root, '批量重置密码').props.onClick as () => Promise<void>)()
    clearIdentity()
    confirmation.resolve(undefined)
    await resetting
    expect(api.resetUserPassword).not.toHaveBeenCalled()
  })

  it('stops a batch reset before the next account after leaving the page', async () => {
    const targets = [user('2'), user('3')]
    api.getUsers.mockResolvedValue({ items: targets, total: 2, page: 1, size: 20 })
    const first = deferred<UserCredentialResult>()
    api.resetUserPassword.mockReturnValue(first.promise)
    const root = await mount(UserView)
    ;(findAll(root, 'ElTable')[0]!.props.onSelectionChange as (rows: UserDetail[]) => void)(targets)
    await flush()
    const resetting = (button(root, '批量重置密码').props.onClick as () => Promise<void>)()
    await flush()
    expect(api.resetUserPassword).toHaveBeenCalledTimes(1)
    apps.pop()!.unmount()
    first.resolve({ ...targets[0]!, temporaryPassword: 'TestCredential123!' })
    await resetting
    expect(api.resetUserPassword).toHaveBeenCalledTimes(1)
  })

  it('keeps the latest requested user form when detail requests finish out of order', async () => {
    api.getUsers.mockResolvedValue({ items: [user('1'), user('2')], total: 2, page: 1, size: 20 })
    const first = deferred<UserDetail>()
    const second = deferred<UserDetail>()
    api.getUser.mockImplementation((id: string) => (id === '1' ? first.promise : second.promise))
    const root = await mount(UserView)
    const a = (button(root, '编辑', 1).props.onClick as () => Promise<void>)()
    const b = (button(root, '编辑', 2).props.onClick as () => Promise<void>)()
    second.resolve(user('2'))
    await b
    first.resolve(user('1'))
    await a
    await flush()
    expect(findAll(field(root, '账号'), 'ElInput')[0]!.props.modelValue).toBe('user2')
  })

  it.each([
    { name: 'audit trace ID', component: AuditView, key: 'trace', label: '请求标识' },
    { name: 'login end time', component: LoginRecordTable, key: 'endedAt', label: '结束时间' },
  ])(
    'persists the optional $name column after reopening the page',
    async ({ component, key, label }) => {
      const root = await mount(component)
      const picker = findAll(root, 'ColumnPicker')[0]!
      ;(picker.props['onUpdate:modelValue'] as (columns: string[]) => void)([
        ...(picker.props.modelValue as string[]),
        key,
      ])
      await flush()
      apps.pop()!.unmount()
      const reopened = await mount(component)
      expect(findAll(reopened, 'ColumnPicker')[0]!.props.modelValue).toContain(key)
      expect(
        findAll(reopened, 'ElTableColumn').some((column) => column.props.label === label),
      ).toBe(true)
    },
  )
})

describe('audit and IP block recovery', () => {
  it('shows audit diagnostic JSON without requiring clipboard access or diagnostic privileges', async () => {
    const detail = auditDetail()
    api.getAuditPage.mockResolvedValue({ items: [detail.record], total: 1, page: 1, size: 20 })
    api.getAuditDetail.mockResolvedValue(detail)
    const root = await mount(AuditView)
    await click(button(root, '详情'))
    const json = findAll(root, 'pre').find((item) => item.props['aria-label'] === '审计排查 JSON')!
    expect(JSON.parse(content(json))).toEqual(detail)
    expect(content(root)).toContain('查看排查 JSON')
    expect(api.getAuditDetail).toHaveBeenCalledTimes(1)
  })

  it('retries failed audit details in the same drawer and shows readable reasons', async () => {
    api.getAuditPage.mockResolvedValue({ items: [audit()], total: 1, page: 1, size: 20 })
    api.getAuditDetail
      .mockRejectedValueOnce(new Error('temporarily unavailable'))
      .mockResolvedValueOnce(auditDetail())
    const root = await mount(AuditView)
    expect(findAll(root, 'ElTableColumn').some((column) => column.props.type === 'selection')).toBe(
      false,
    )
    await click(button(root, '详情'))
    expect(findAll(root, 'ElDrawer')).toHaveLength(1)
    await click(button(root, '重新加载详情'))
    expect(api.getAuditDetail.mock.calls).toEqual([['1'], ['1']])
    expect(api.getAuditPage).toHaveBeenCalledTimes(1)
    expect(content(findAll(root, 'ElDrawer')[0]!)).toContain('连续登录失败，账号暂时锁定')
    expect(findAll(root, 'ElButton').some((item) => content(item) === '重新加载详情')).toBe(false)
  })

  it.each([
    { name: 'audit', component: AuditView, read: api.getAuditPage, item: () => audit() },
    { name: 'IP block', component: IpBlockPanel, read: api.getIpBlocks, item: () => ipBlock() },
  ])(
    'ignores a pending $name list after the account changes',
    async ({ component, read, item }) => {
      signInAsSuperAdmin()
      const pending = deferred<unknown>()
      read.mockReturnValue(pending.promise)
      const root = await mount(component)
      clearIdentity()
      signInAsSuperAdmin('1002')
      pending.resolve({ items: [item()], total: 1, page: 1, size: 20 })
      await flush()
      expect(
        findAll(root, 'ElTable').every((table) => !(table.props.data as unknown[]).length),
      ).toBe(true)
    },
  )

  it('ignores pending audit detail after the account changes', async () => {
    signInAsSuperAdmin()
    api.getAuditPage.mockResolvedValue({ items: [audit()], total: 1, page: 1, size: 20 })
    const pending = deferred<AuditDetail>()
    api.getAuditDetail.mockReturnValue(pending.promise)
    const root = await mount(AuditView)
    const opening = (button(root, '详情').props.onClick as () => Promise<void>)()
    clearIdentity()
    signInAsSuperAdmin('1002')
    pending.resolve(auditDetail())
    await opening
    await flush()
    expect(findAll(root, 'ElDescriptions')).toHaveLength(0)
  })

  it('shows release user names with their sources and marks missing names explicitly', async () => {
    signInAsSuperAdmin()
    const released = { ...ipBlock(), status: 'RELEASED' as const, unblockedBy: '1001' }
    const snapshot = {
      id: '1001',
      type: 'USER',
      name: '原运维',
      code: 'operator',
      source: 'SNAPSHOT' as const,
    }
    api.getIpBlocks.mockResolvedValue({
      items: [
        { ...released, unblockedByReference: snapshot },
        {
          ...released,
          id: '2',
          unblockedByReference: { ...snapshot, name: '现运维', source: 'CURRENT' },
        },
        {
          ...released,
          id: '3',
          unblockedByReference: { ...snapshot, name: null, code: null, source: 'MISSING' },
        },
        { ...released, id: '4', unblockedByReference: null },
      ],
      total: 4,
      page: 1,
      size: 20,
    })
    const root = await mount(IpBlockPanel)
    const column = findAll(root, 'ElTableColumn').find((item) => item.props.label === '解封人')!
    expect(content(column)).toContain('原运维（operator）')
    expect(content(column)).toContain('操作时名称')
    expect(content(column)).toContain('现运维（operator）')
    expect(content(column)).toContain('当前名称')
    expect(content(column)).toContain('已删除或未知对象（ID 1001）')
    expect(content(column)).toContain('账号 ID 1001（无名称记录）')
  })

  it.each(['unmounted', 'identity-changed'])(
    'does not unblock after the page is %s during confirmation',
    async (reason) => {
      signInAsSuperAdmin()
      api.getIpBlocks.mockResolvedValue({ items: [ipBlock()], total: 1, page: 1, size: 20 })
      const confirmation = deferred<unknown>()
      api.confirm.mockReturnValue(confirmation.promise)
      const root = await mount(IpBlockPanel)
      const releasing = (button(root, '解除封禁').props.onClick as () => Promise<void>)()
      if (reason === 'unmounted') apps.pop()!.unmount()
      else {
        clearIdentity()
        signInAsSuperAdmin('1002')
      }
      confirmation.resolve(undefined)
      await releasing
      expect(api.unblockIp).not.toHaveBeenCalled()
    },
  )

  it('ignores an unblock completion after the account changes', async () => {
    signInAsSuperAdmin()
    api.getIpBlocks.mockResolvedValue({ items: [ipBlock()], total: 1, page: 1, size: 20 })
    const pending = deferred<IpBlock>()
    api.unblockIp.mockReturnValue(pending.promise)
    const root = await mount(IpBlockPanel)
    api.getIpBlocks.mockClear()
    const releasing = (button(root, '解除封禁').props.onClick as () => Promise<void>)()
    await flush()
    expect(api.unblockIp).toHaveBeenCalledTimes(1)
    clearIdentity()
    signInAsSuperAdmin('1002')
    pending.resolve({ ...ipBlock(), status: 'RELEASED' })
    await releasing
    expect(api.success).not.toHaveBeenCalled()
    expect(api.getIpBlocks).not.toHaveBeenCalled()
  })

  it.each(['unchanged', 'page', 'filter'])(
    'only returns from an emptied blocked page if the displayed list is unchanged (%s)',
    async (navigation) => {
      signInAsSuperAdmin()
      api.getIpBlocks.mockResolvedValue({ items: [ipBlock()], total: 21, page: 2, size: 20 })
      const pending = deferred<IpBlock>()
      api.unblockIp.mockReturnValue(pending.promise)
      const root = await mount(IpBlockPanel)
      const pagination = findAll(root, 'ElPagination')[0]!
      ;(pagination.props['onUpdate:currentPage'] as (page: number) => void)(2)
      const releasing = (button(root, '解除封禁').props.onClick as () => Promise<void>)()
      await flush()
      const expectedPage = navigation === 'unchanged' ? 1 : navigation === 'page' ? 3 : 2
      const sourceIp = navigation === 'filter' ? '192.0.2.2' : undefined
      if (navigation !== 'unchanged') {
        if (sourceIp) await input(findAll(field(root, '来源IP'), 'ElInput')[0]!, sourceIp)
        api.getIpBlocks.mockResolvedValue({
          items: [ipBlock('2')],
          total: 41,
          page: expectedPage,
          size: 20,
        })
        ;(pagination.props['onUpdate:currentPage'] as (page: number) => void)(expectedPage)
        await (pagination.props.onChange as () => Promise<void>)()
      }
      api.getIpBlocks
        .mockClear()
        .mockResolvedValue({ items: [], total: 0, page: expectedPage, size: 20 })
      pending.resolve({ ...ipBlock(), status: 'RELEASED' })
      await releasing
      expect(api.getIpBlocks).toHaveBeenCalledExactlyOnceWith(
        { page: expectedPage, size: 20, sourceIp, status: 'BLOCKED' },
        expect.any(AbortSignal),
      )
    },
  )
})
