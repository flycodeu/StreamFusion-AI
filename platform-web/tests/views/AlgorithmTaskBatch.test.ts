// @vitest-environment vue-renderer
import { expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { renderer, node, nodes, text } from '../support/renderer'
import TaskPage from '../../src/features/algorithm/tasks/TaskPage.vue'
import { fresh } from '../../src/features/algorithm/tasks/model'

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
vi.mock('../../src/features/algorithm/tasks/TaskResultsDrawer.vue', () => ({
  default: { render: () => null },
}))
vi.mock('../../src/features/algorithm/tasks/TaskEditor.vue', () => ({
  default: { render: () => null },
}))
vi.mock('../../src/components/feedback/RequestError.vue', () => ({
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
    'ElDropdown',
    'ElDropdownItem',
    'ElDropdownMenu',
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
          return () => h(name, attrs, name === 'ElTableColumn' ? undefined : slots.default?.())
        },
      }),
    ]),
  )
  return { ...components, ElMessageBox: { confirm: api.confirm }, vLoading: {} }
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
    await vi.waitFor(() => expect(find('ElButton', '详情')).toBeDefined())
    await (find('ElButton', '详情').props.onClick as () => Promise<void>)()
    await vi.dynamicImportSettled()
    expect(api.detail).toHaveBeenCalledExactlyOnceWith('1')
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
    ;(find('本页全选').props.onChange as (b: boolean) => void)(true)
    await nextTick()
    await (find('批量删除（2）').props.onClick as () => Promise<void>)()
    await nextTick()
    expect(text(root)).toContain('连接中断')
    await (find('重试失败项').props.onClick as () => Promise<void>)()
    await nextTick()
    expect(first).toHaveBeenCalledExactlyOnceWith('/1', 'DELETE', undefined, '0')
    expect(second).toHaveBeenCalledTimes(2)
    expect(text(root)).not.toContain('连接中断')
  } finally {
    app.unmount()
  }
})
