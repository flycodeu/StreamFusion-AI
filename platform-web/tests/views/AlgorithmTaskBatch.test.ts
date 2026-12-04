// @vitest-environment vue-renderer
import { expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { renderer, node, nodes, text } from '../support/renderer'
import TaskPage from '../../src/features/algorithm/tasks/TaskPage.vue'

const api = vi.hoisted(() => ({ tasks: vi.fn(), writer: vi.fn(), confirm: vi.fn() }))
vi.mock('../../src/features/algorithm/tasks/api/api', () => api)
vi.mock('../../src/features/algorithm/tasks/TaskDetailDrawer.vue', () => ({
  default: { render: () => null },
}))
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
    'ElDialog',
    'ElDropdown',
    'ElDropdownItem',
    'ElDropdownMenu',
    'ElEmpty',
    'ElFormItem',
    'ElIcon',
    'ElInput',
    'ElOption',
    'ElSelect',
    'ElTable',
    'ElTableColumn',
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
          return () => h(name, attrs, slots.default?.())
        },
      }),
    ]),
  )
  return { ...components, ElMessageBox: { confirm: api.confirm }, vLoading: {} }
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
