// @vitest-environment vue-renderer
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { renderer, node, nodes, text } from '../support/renderer'
import TaskPage from '../../src/features/algorithm/tasks/TaskPage.vue'
import TaskRowActions from '../../src/features/algorithm/tasks/TaskRowActions.vue'
import { ApiRequestError } from '../../src/lib/http/error'
import { fresh } from '../../src/features/algorithm/tasks/model'

beforeEach(() => {
  vi.stubGlobal('document', Object.assign(new EventTarget(), { hidden: false }))
})
afterEach(() => {
  vi.unstubAllGlobals()
})

const api = vi.hoisted(() => ({
  tasks: vi.fn(),
  writer: vi.fn(),
  confirm: vi.fn(),
  detail: vi.fn(),
  runs: vi.fn(),
  versions: vi.fn(),
  nodes: vi.fn(),
}))
vi.mock('../../src/features/algorithm/tasks/api/api', () => api)
vi.mock('../../src/features/algorithm/results/ResultScopeTree.vue', async () => {
  const { h } = await import('vue')
  return { default: (props: Record<string, unknown>) => h('scope-tree', props) }
})
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
vi.mock('../../src/features/algorithm/tasks/TaskResultsDrawer.vue', () => ({
  default: { render: () => null },
}))
vi.mock('../../src/features/algorithm/tasks/TaskEditor.vue', () => ({
  default: { render: () => null },
}))
vi.mock('../../src/features/diagnostics/DiagnosticLink.vue', () => ({
  default: { render: () => null },
}))
vi.mock('../../src/components/ui/FilterBar.vue', () => ({ default: { render: () => null } }))
vi.mock('../../src/components/table/StandardPagination.vue', () => ({
  default: { render: () => null },
}))
vi.mock('element-plus', async () => {
  const { defineComponent, h } = await import('vue')
  const names = [
    'ElAlert',
    'ElButton',
    'ElCheckbox',
    'ElDescriptions',
    'ElDescriptionsItem',
    'ElDialog',
    'ElDrawer',
    'ElEmpty',
    'ElFormItem',
    'ElIcon',
    'ElInput',
    'ElOption',
    'ElSelect',
    'ElSkeleton',
    'ElTable',
    'ElTableColumn',
    'ElTabs',
    'ElTabPane',
    'ElTag',
    'ElTooltip',
    'ElSpace',
  ]
  const components = Object.fromEntries(
    names.map((name) => [
      name,
      defineComponent({
        inheritAttrs: false,
        setup(_, { attrs, slots }) {
          return () =>
            h(
              name,
              attrs,
              name === 'ElTableColumn'
                ? undefined
                : [...(slots.default?.() ?? []), ...(slots.dropdown?.() ?? [])],
            )
        },
      }),
    ]),
  )
  return {
    ...components,
    ElMessage: { info: vi.fn(), success: vi.fn() },
    ElMessageBox: { confirm: api.confirm },
    vLoading: {},
  }
})

it('任务行直接提供停止、编辑、预览和结果', () => {
  const task = {
    id: '9',
    name: '入口',
    cameraId: '1',
    cameraName: '入口相机',
    version: '1',
    publishedVersion: '1',
    appliedVersion: '1',
    desiredState: 'RUNNING',
    actualState: 'RUNNING',
    reason: null,
    observedAt: null,
  }
  const handlers = {
    onPreview: vi.fn(),
    onEdit: vi.fn(),
    onResults: vi.fn(),
    onToggleRun: vi.fn(),
  }
  const app = renderer.createApp(TaskRowActions, {
    task,
    busy: false,
    canPreview: true,
    ...handlers,
  })
  const root = node('root')
  try {
    app.mount(root)
    const click = (label: string) => {
      const item = nodes(root).find((n) => n.type === 'ElButton' && text(n).trim() === label)!
      ;(item.props.onClick as () => void)()
    }
    click('停止')
    expect(handlers.onToggleRun).toHaveBeenCalledWith('stop')
    for (const [label, handler] of [
      ['编辑', handlers.onEdit],
      ['预览', handlers.onPreview],
      ['结果', handlers.onResults],
    ] as const) {
      click(label)
      expect(handler).toHaveBeenCalledOnce()
    }
    expect(text(root)).toBe('停止编辑预览结果')
  } finally {
    app.unmount()
  }
})

it('相机树收起后显示已选相机名称，重新打开可返回全部', async () => {
  api.writer.mockReturnValue(vi.fn())
  api.tasks.mockResolvedValue({ items: [], total: 0, runningCount: 0 })
  const app = renderer.createApp(TaskPage)
  const root = node('root')
  try {
    app.mount(root)
    const selectScope = (selected: boolean) => {
      const tree = nodes(root).find((n) => n.type === 'scope-tree')!
      if (selected) (tree.props.onSelectName as (value: string) => void)('东门入口')
      ;(tree.props['onUpdate:modelValue'] as (value: unknown) => void)({
        scopeMode: selected ? 'SELECTED' : 'ALL_VISIBLE',
        cameraIds: selected ? ['9'] : [],
        groupIds: [],
      })
    }
    const toggle = nodes(root).find((n) => n.props.class === 'scope-toggle')!
    ;(toggle.props.onClick as () => void)()
    await nextTick()
    expect(toggle.props['aria-expanded']).toBe(true)
    selectScope(true)
    await nextTick()
    expect(toggle.props['aria-expanded']).toBe(false)
    expect(text(root)).toContain('东门入口')
    expect(api.tasks).toHaveBeenLastCalledWith(expect.objectContaining({ cameraId: '9' }))
    selectScope(false)
    await nextTick()
    expect(text(root)).toContain('全部相机')
    expect(text(root)).not.toContain('东门入口')
  } finally {
    app.unmount()
  }
})

it('loads diagnostics on demand and can retry them without reopening task details', async () => {
  const task = {
    id: '1',
    name: '一号任务',
    version: '1',
    desiredState: 'STOPPED',
    actualState: 'STOPPED',
    publishedVersion: '1',
    scenarios: [],
  }
  api.tasks.mockResolvedValue({ items: [task], total: 1 })
  api.writer.mockReturnValue(vi.fn())
  api.detail.mockResolvedValue({ task, draft: fresh(), scenes: [] })
  api.runs.mockRejectedValueOnce(new Error('节点数据暂不可用')).mockResolvedValue([])
  api.versions.mockResolvedValue([{ taskVersion: '1', configuration: {} }])
  api.nodes.mockResolvedValue([])
  const app = renderer.createApp(TaskPage)
  const root = node('root')
  const find = (type: string, label?: string) =>
    nodes(root).find((n) => n.type === type && (!label || text(n) === label))!
  const selectTab = async (tab: string) => {
    ;(find('ElTabs').props['onUpdate:modelValue'] as (value: string) => void)(tab)
    await nextTick()
  }
  try {
    app.mount(root)
    await vi.waitFor(() => expect(find('button', '一号任务')).toBeDefined())
    await (find('button', '一号任务').props.onClick as () => Promise<void>)()
    await vi.dynamicImportSettled()
    expect(api.detail).toHaveBeenCalledExactlyOnceWith('1')
    expect(text(root)).toContain('已发布设置')
    expect(text(root)).toContain('草稿设置')
    expect(api.runs).not.toHaveBeenCalled()
    expect(api.versions).not.toHaveBeenCalled()
    expect(api.nodes).not.toHaveBeenCalled()

    await selectTab('advanced')
    await vi.waitFor(() => expect(find('ElButton', '重试加载')).toBeDefined())
    expect(find('ElTabs').props.modelValue).toBe('advanced')
    await (find('ElButton', '重试加载').props.onClick as () => Promise<void>)()
    expect(text(root)).toContain('发布版本 v1')
    await selectTab('config')
    await selectTab('advanced')
    expect(api.runs).toHaveBeenCalledTimes(2)
    expect(api.versions).toHaveBeenCalledTimes(2)
    expect(api.detail).toHaveBeenCalledTimes(1)
  } finally {
    app.unmount()
  }
})

it('retries only failed deletions and keeps the successful receipt', async () => {
  const tasks = ['1', '2'].map((id) => ({
    id,
    name: '任务' + id,
    version: '0',
    actualState: 'STOPPED',
    desiredState: 'DRAFT',
    publishedVersion: '0',
    scenarios: [],
  }))
  api.tasks.mockResolvedValue({ items: tasks, total: 2 })
  const first = vi.fn().mockResolvedValue({ operationId: 'first', actualState: 'STOPPED' })
  const second = vi
    .fn()
    .mockRejectedValueOnce(new Error('连接中断'))
    .mockResolvedValue({ operationId: 'second', actualState: 'STOPPING' })
  api.writer.mockReturnValueOnce(vi.fn()).mockReturnValueOnce(first).mockReturnValueOnce(second)
  api.confirm.mockResolvedValue(true)
  const app = renderer.createApp(TaskPage)
  const root = node('root')
  const find = (label: string) =>
    nodes(root).find((n) => text(n) === label && ['ElButton', 'ElCheckbox'].includes(n.type))!
  try {
    app.mount(root)
    await Promise.resolve()
    await nextTick()
    await vi.waitFor(() => expect(text(root)).toContain('草稿，尚未启动'))
    expect(text(root)).not.toContain('草稿待发布')
    ;(find('本页全选').props.onChange as (b: boolean) => void)(true)
    await nextTick()
    await (find('批量删除（2）').props.onClick as () => Promise<void>)()
    await nextTick()
    expect(text(root)).not.toContain('连接中断')
    expect(text(root)).toContain('暂时无法删除任务')
    await (find('重试失败项').props.onClick as () => Promise<void>)()
    await nextTick()
    expect(first).toHaveBeenCalledExactlyOnceWith('/1', 'DELETE', undefined, '0')
    expect(second).toHaveBeenCalledTimes(2)
    expect(text(root)).not.toContain('暂时无法删除任务')
  } finally {
    app.unmount()
  }
})

it('启动响应中断后只查询状态，明确说明未开始的原因和草稿差异', async () => {
  const task = {
    id: '3',
    name: '东门',
    cameraName: '东门相机',
    version: '3',
    publishedVersion: '1',
    appliedVersion: null,
    desiredState: 'STOPPED',
    actualState: 'STOPPED',
    scenarios: [],
    runMode: 'PRODUCTION',
  }
  const pending = {
    ...task,
    desiredState: 'RUNNING',
    actualState: 'WAITING_NODE',
    reason: 'SCENARIO_DISABLED',
  }
  const write = vi.fn().mockRejectedValue(new ApiRequestError('REQUEST_TIMEOUT', 'raw timeout'))
  api.writer.mockReturnValue(write)
  api.tasks
    .mockResolvedValueOnce({ items: [task], total: 1 })
    .mockResolvedValue({ items: [pending], total: 1 })
  api.detail.mockResolvedValue({
    task: pending,
    draft: { ...fresh(), name: task.name, runMode: 'SHADOW' },
    scenes: [],
  })
  const app = renderer.createApp(TaskPage)
  const root = node('root')
  const button = (label: string) =>
    nodes(root).find((n) => n.type === 'ElButton' && text(n).trim() === label)
  try {
    app.mount(root)
    await vi.waitFor(() => expect(button('启动')).toBeDefined())
    expect(button('启动')!.props.title).toContain('使用上次发布的配置启动')
    await (button('启动')!.props.onClick as () => Promise<void>)()
    await vi.waitFor(() => expect(text(root)).toContain('暂时无法确认这次启动结果'))
    expect(text(root)).not.toContain('草稿已保存')
    await (button('查看任务状态')!.props.onClick as () => Promise<void>)()
    await vi.dynamicImportSettled()
    await vi.waitFor(() => expect(text(root)).toContain('所选的检测场景已停用'))
    expect(text(root)).toContain('已请求启动')
    expect(text(root)).toContain('检测尚未开始')
    expect(text(root)).toMatch(/正式运行试运行\s*有差异/)
    expect(button('编辑')).toBeDefined()
    expect(text(root)).toContain('新设置尚未确认生效')
    expect(text(root)).toContain('无法比较')
    expect(text(root)).not.toContain('任务名称')
    ;(button('查看全部 5 项')!.props.onClick as () => void)()
    await nextTick()
    expect(text(root)).toContain('任务名称')
    expect(text(root)).toContain('检测计划模式')
    ;(button('收起对比')!.props.onClick as () => void)()
    await nextTick()
    expect(text(root)).not.toContain('任务名称')
    expect(button('取消启动')).toBeDefined()
    expect(write).toHaveBeenCalledExactlyOnceWith('/3/start', 'POST', { version: '3' })
    expect(api.detail).toHaveBeenLastCalledWith('3')
  } finally {
    app.unmount()
  }
})

it('任务草稿可直接编辑，卡片和详情都没有启动按钮', async () => {
  const task = {
    id: '4',
    name: '新任务',
    version: '1',
    desiredState: 'DRAFT',
    actualState: 'STOPPED',
    publishedVersion: '0',
    scenarios: [],
  }
  api.tasks.mockResolvedValue({ items: [task], total: 1 })
  api.detail.mockResolvedValue({ task, draft: fresh(), scenes: [] })
  api.writer.mockReturnValue(vi.fn())
  const root = node('root')
  const app = renderer.createApp(TaskPage)
  try {
    app.mount(root)
    await vi.waitFor(() => expect(text(root)).toContain('草稿，尚未启动'))
    const open = nodes(root).find((n) => n.props['aria-label'] === '新任务 · 任务详情')!
    await (open.props.onClick as () => Promise<void>)()
    await vi.dynamicImportSettled()
    const drawer = nodes(root).find((n) => n.type === 'ElDrawer')!
    expect(text(drawer)).toContain('草稿，尚未启动')
    expect(text(drawer)).not.toContain('已发布设置')
    expect(text(drawer)).not.toContain('已停止')
    expect(text(drawer)).not.toContain('无法比较')
    expect(text(drawer)).toContain('草稿设置明细')
    const buttons = nodes(root).filter((n) => n.type === 'ElButton')
    expect(buttons.filter((n) => text(n).trim() === '编辑')).toHaveLength(2)
    expect(buttons.filter((n) => text(n).trim() === '删除任务')).toHaveLength(1)
    expect(buttons.some((n) => text(n).trim() === '启动')).toBe(false)
    expect(buttons.some((n) => text(n).trim() === '预览')).toBe(false)
  } finally {
    app.unmount()
  }
})

it('列表失败只显示一次提示，恢复后区分旧结果与失去权限', async () => {
  const row = {
    id: '1',
    name: '东门检查',
    version: '1',
    desiredState: 'STOPPED',
    actualState: 'STOPPED',
    publishedVersion: '1',
    scenarios: [],
  }
  const failure = new ApiRequestError('HTTP_502', 'Bad Gateway', { status: 502 })
  api.tasks
    .mockRejectedValueOnce(failure)
    .mockResolvedValueOnce({ items: [row], total: 1, runningCount: 0 })
    .mockRejectedValueOnce(failure)
    .mockRejectedValueOnce(new ApiRequestError('FORBIDDEN', 'access denied', { status: 403 }))
  const app = renderer.createApp(TaskPage)
  const root = node('root')
  const click = async (label: string) => {
    const button = nodes(root).find(
      (item) => ['button', 'ElButton'].includes(item.type) && text(item) === label,
    )!
    await (button.props.onClick as () => void)()
  }
  try {
    app.mount(root)
    await vi.waitFor(() => expect(text(root)).toContain('暂时无法加载任务列表'))
    expect(text(root).match(/重新加载/g)).toHaveLength(1)
    expect(text(root)).not.toMatch(/Bad Gateway|暂无算法任务|任务列表加载失败/)
    await click('重新加载')
    await vi.waitFor(() => expect(text(root)).toContain('东门检查'))
    await click('刷新')
    await vi.waitFor(() => expect(text(root)).toContain('上次加载的状态'))
    expect(text(root)).toContain('东门检查')
    await click('重新加载')
    await vi.waitFor(() => expect(text(root)).toContain('没有操作权限'))
    expect(text(root)).not.toContain('东门检查')
  } finally {
    app.unmount()
  }
})
