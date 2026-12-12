// @vitest-environment vue-renderer
import { afterEach, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { node, nodes, renderer, text } from '../../../../tests/support/renderer'
import { fresh, type SourceHealth, type Task } from './model'
import { sourceDisplay, sourceTime } from './sourceHealth'
import TaskPage from './TaskPage.vue'

const api = vi.hoisted(() => ({
  tasks: vi.fn(),
  detail: vi.fn(),
  nodes: vi.fn(async () => []),
  runs: vi.fn(async () => []),
  versions: vi.fn(async () => []),
  writer: () => vi.fn(),
}))
vi.mock('./api/api', () => api)
vi.mock('vue-router', () => ({ useRouter: () => ({}) }))
vi.mock('../results/ResultScopeTree.vue', () => ({ default: () => null }))
vi.mock('../../../components/feedback/RequestError.vue', () => ({ default: () => null }))
vi.mock('../../../components/table/StandardPagination.vue', () => ({ default: () => null }))
vi.mock('../../../components/ui/FilterBar.vue', () => ({ default: () => null }))
vi.mock('../../../components/table/TablePanel.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      setup(_, { slots }) {
        return () => h('panel', [slots.actions?.(), slots.tools?.(), slots.default?.()])
      },
    }),
  }
})
vi.mock('element-plus', async () => {
  const { defineComponent, h } = await import('vue')
  const names = [
    'ElEmpty',
    'ElDropdownMenu',
    'ElDropdownItem',
    'ElTableColumn',
    'ElSkeleton',
    'ElButton',
    'ElTag',
    'ElCheckbox',
    'ElIcon',
    'ElDrawer',
    'ElTooltip',
    'ElTabs',
    'ElTabPane',
    'ElDescriptions',
    'ElDescriptionsItem',
    'ElDropdown',
  ]
  return {
    vLoading: {},
    ElTable: () => null,
    ...Object.fromEntries(
      names.map((name) => [
        name,
        defineComponent({
          setup(_, { slots }) {
            return () => h(name, slots.default?.())
          },
        }),
      ]),
    ),
  }
})

const interruptedAt = '2026-12-12T11:30:00'
const health: SourceHealth = {
  sourceState: 'RECONNECTING',
  reasonCode: 'SOURCE_DISCONNECTED',
  changedAt: interruptedAt,
  lastFrameAt: '2026-12-12T11:29:59',
  lastObservedAt: '2026-12-12T11:29:58',
  interruptedAt,
  recoveredAt: null,
  reportedAt: interruptedAt,
}
const task: Task = {
  id: '7',
  name: '东门检测',
  cameraId: '9',
  cameraName: '东门',
  version: '2',
  publishedVersion: '1',
  appliedVersion: '1',
  desiredState: 'RUNNING',
  actualState: 'RUNNING',
  reason: null,
  observedAt: null,
  sourceHealth: health,
}
const recovered = {
  ...health,
  sourceState: 'HEALTHY' as const,
  reasonCode: null,
  recoveredAt: '2026-12-12T03:30:08.750Z',
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

it('恢复后只认可新会话的有效观察，不用上次告警或旧帧判断检测恢复', () => {
  const display = (h: Partial<SourceHealth>) =>
    sourceDisplay({ ...task, sourceHealth: { ...recovered, ...h } })
  expect(sourceTime(interruptedAt)).toBe(interruptedAt + '+08:00')
  expect(display({})).toMatchObject({ label: '画面已恢复，等待检测', duration: '8 秒' })
  expect(display({ lastObservedAt: null })?.tone).toBe('info')
  expect(display({ lastObservedAt: '2026-12-12T11:30:08.750' })?.tone).toBe('success')
  expect(display({ sourceState: 'UNKNOWN' })?.label).toBe('视频源状态未知')
  expect(display({ sourceState: 'FAILED', reasonCode: 'SOURCE_DECODE_FAILED' })).toMatchObject({
    tone: 'danger',
    reason: '视频解码失败',
  })
  expect(sourceDisplay({ ...task, sourceHealth: null })?.tone).toBe('info')
  for (const actualState of ['LOST', 'STOPPING', 'STOPPED', 'FAILED', 'LEASE_EXPIRED']) {
    expect(sourceDisplay({ ...task, actualState })).toBeUndefined()
  }
})

it('前台批量轮询，抽屉只更新当前任务，后台暂停并保留运行记录和版本', async () => {
  vi.useFakeTimers()
  vi.setSystemTime(new Date('2026-12-12T03:30:01.000Z'))
  const doc = { hidden: false, addEventListener: vi.fn(), removeEventListener: vi.fn() }
  vi.stubGlobal('document', doc)
  let current = task
  api.tasks.mockImplementation(async () => ({ items: [{ ...current }], total: 1, runningCount: 1 }))
  api.detail.mockImplementation(async () => ({ task: { ...current }, draft: fresh(), scenes: [] }))
  const app = renderer.createApp(TaskPage)
  const root = node('root')
  try {
    app.mount(root)
    await vi.advanceTimersByTimeAsync(0)
    expect(text(root)).toContain('视频断流 · 重连中')
    expect(text(root)).toContain('视频源异常 1 路')
    expect(text(root)).toContain('停止')
    await vi.advanceTimersByTimeAsync(2000)
    expect(text(root)).toContain('检测中断 3 秒')
    expect(api.tasks).toHaveBeenCalledTimes(2)
    doc.hidden = true
    await vi.advanceTimersByTimeAsync(6000)
    expect(api.tasks).toHaveBeenCalledTimes(2)
    doc.hidden = false
    const inspect = nodes(root).find((n) => n.type === 'ElButton' && text(n) === '详情')!
    ;(inspect.props.onClick as () => void)()
    await vi.advanceTimersByTimeAsync(0)
    await vi.dynamicImportSettled()
    await nextTick()
    const tabs = nodes(root).find((n) => n.type === 'ElTabs')!
    ;(tabs.props['onUpdate:modelValue'] as (v: string) => void)('advanced')
    await nextTick()
    current = { ...task, sourceHealth: recovered }
    await vi.advanceTimersByTimeAsync(4000)
    expect(text(root)).toContain('画面已恢复，等待检测')
    expect(text(root)).toContain('上次中断 8 秒')
    expect(api.tasks).toHaveBeenCalledTimes(2)
    expect(api.detail).toHaveBeenCalledTimes(3)
    expect(api.runs).toHaveBeenCalledOnce()
    expect(api.versions).toHaveBeenCalledOnce()
  } finally {
    app.unmount()
  }
})
