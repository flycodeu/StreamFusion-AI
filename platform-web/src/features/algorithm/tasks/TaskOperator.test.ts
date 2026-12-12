// @vitest-environment vue-renderer
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { h, nextTick, ref } from 'vue'
import { renderer, node, nodes, text, type Host } from '../../../../tests/support/renderer'
import { ApiRequestError } from '../../../lib/http/error'
import SourcePicker from './SourcePicker.vue'
import EvidenceFields from './EvidenceFields.vue'
import TaskEditor from './TaskEditor.vue'
import TaskLivePreview from './TaskLivePreview.vue'
import { binding, fresh, type NodeOption } from './model'

const api = vi.hoisted(() => ({
  nodeOptions: vi.fn(),
  catalog: vi.fn(),
  write: vi.fn(),
  publish: vi.fn(),
  validate: vi.fn(),
}))
vi.mock('../../preview/api/api', () => ({
  getPreviewDevices: api.catalog,
  getPreviewChannel: async () => ({ channelId: '1', name: '东门', profiles: [] }),
}))
vi.mock('../../preview/player/player', () => ({ gatherIce: vi.fn() }))
vi.mock('./api/api', () => ({
  writer:
    () =>
    (path: string, ...args: unknown[]) =>
      (path.endsWith('/publish') ? api.publish : api.write)(path, ...args),
  scenes: async () => [],
  nodes: api.nodeOptions,
  validate: api.validate,
}))
vi.mock('../../../features/diagnostics/DiagnosticLink.vue', () => ({
  default: { render: () => null },
}))
vi.mock('./RegionEditor.vue', () => ({ default: { render: () => null } }))
vi.mock('./TaskScenarioCard.vue', async () => {
  const { h } = await import('vue')
  return { default: (props: { tracking: string }) => h('card', props.tracking) }
})
vi.mock('./ScheduleFields.vue', () => ({ default: { render: () => null } }))
vi.mock('./TaskPublishNoticeDialog.vue', async () => {
  const { h } = await import('vue')
  return {
    default: (props: { review: { trackingWarning: string } | null }) =>
      h('review', props.review?.trackingWarning ?? ''),
  }
})
vi.mock('../../../components/ui/HelpTip.vue', () => ({ default: { render: () => null } }))
vi.mock('element-plus', async () => {
  const { h, defineComponent } = await import('vue')
  const tags = [
    'ElButton',
    'ElInput',
    'ElPopover',
    'ElDialog',
    'ElIcon',
    'ElSelect',
    'ElOption',
    'ElTree',
    'ElTag',
    'ElEmpty',
    'ElTabs',
    'ElTabPane',
    'ElInputNumber',
    'ElRadioButton',
    'ElRadioGroup',
    'ElSwitch',
    'ElAlert',
  ]
  return {
    vLoading: {},
    ...Object.fromEntries(
      tags.map((tag) => [
        tag,
        defineComponent({
          inheritAttrs: false,
          setup(_, { attrs, slots, expose }) {
            expose({ getNode: () => undefined })
            return () =>
              h(
                tag,
                attrs,
                tag === 'ElTree'
                  ? '已加载相机树'
                  : [
                      ...(slots.header?.() ?? []),
                      ...(slots.default?.() ?? []),
                      ...(slots.footer?.() ?? []),
                    ],
              )
          },
        }),
      ]),
    ),
  }
})
const find = (root: Host, label: string) =>
  nodes(root).find(
    (item) => ['ElButton', 'button'].includes(item.type) && text(item).trim() === label,
  )!
const click = async (item: Host) => {
  await (item.props.onClick as () => unknown)()
  await nextTick()
}

beforeEach(() => {
  vi.clearAllMocks()
  api.nodeOptions.mockResolvedValue([])
  vi.stubGlobal('document', { addEventListener: vi.fn(), removeEventListener: vi.fn() })
})
afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

it('告警录像开关和时长始终写入同一组字段，关闭后仍保留图片配置', async () => {
  const evidence = ref({ ...fresh().evidence, saveRawImage: true, postRecordSeconds: 12 })
  const app = renderer.createApp({
    render: () =>
      h(EvidenceFields, {
        modelValue: evidence.value,
        'onUpdate:modelValue': (value) => (evidence.value = value),
      }),
  })
  const root = node('root')
  const field = (label: string) => nodes(root).find((item) => item.props['aria-label'] === label)
  const toggle = async (enabled: boolean) => {
    ;(field('告警录像')!.props['onUpdate:modelValue'] as (v: boolean) => void)(enabled)
    await nextTick()
  }
  try {
    app.mount(root)
    expect(field('告警录像')?.props['model-value']).toBe(true)
    expect(field('告警后（秒）')?.props['model-value']).toBe(12)
    await toggle(false)
    expect(field('告警前（秒）')).toBeUndefined()
    expect(evidence.value).toMatchObject({
      preRecordSeconds: 0,
      postRecordSeconds: 0,
      saveRawImage: true,
    })
    await toggle(true)
    expect(field('告警前（秒）')?.props['model-value']).toBe(0)
    expect(field('告警后（秒）')?.props['model-value']).toBe(1)
    ;(field('告警后（秒）')!.props['onUpdate:modelValue'] as (v: number) => void)(0)
    await nextTick()
    expect(field('告警录像')?.props['model-value']).toBe(false)
    expect(field('告警后（秒）')).toBeUndefined()
  } finally {
    app.unmount()
  }
})

it('相机列表区分首次读取失败、成功后搜索无结果、清除搜索和更新失败', async () => {
  vi.useFakeTimers()
  const unavailable = new ApiRequestError('HTTP_502', 'upstream error', { status: 502 })
  const empty = { items: [], groups: [], page: 1, total: 0 }
  const list = { ...empty, items: [{ deviceId: '1', groupIds: [], name: '东门' }], total: 1 }
  api.catalog
    .mockRejectedValueOnce(unavailable)
    .mockResolvedValueOnce(list)
    .mockResolvedValueOnce(empty)
    .mockResolvedValueOnce(list)
    .mockRejectedValueOnce(unavailable)
    .mockRejectedValueOnce(unavailable)
  const app = renderer.createApp(SourcePicker, { cameraId: '', profileId: null, fixed: false })
  const root = node('root')
  const search = async (value: string) => {
    const input = nodes(root).find((n) => n.type === 'ElInput')!
    ;(input.props['onUpdate:modelValue'] as (v: string) => void)(value)
    await nextTick()
    await vi.advanceTimersByTimeAsync(251)
  }
  try {
    app.mount(root)
    const choose = nodes(root).find(
      (item) => item.type === 'button' && item.props['aria-label'] === '选择相机',
    )!
    expect(text(choose)).toContain('选择相机')
    await click(choose)
    await vi.advanceTimersByTimeAsync(0)
    expect(text(root)).toContain('暂时无法加载相机列表')
    expect(text(root)).not.toContain('共 0 台')
    expect(nodes(root).some((n) => n.type === 'ElEmpty')).toBe(false)
    await click(find(root, '重新加载'))
    expect(text(root)).toContain('共 1 台')
    expect(text(root)).not.toContain('已加载 1 台')
    await search('西门')
    expect(nodes(root).find((n) => n.type === 'ElEmpty')?.props.description).toBe('没找到“西门”')
    await click(find(root, '清空搜索'))
    await vi.advanceTimersByTimeAsync(251)
    await click(nodes(root).find((n) => n.props['aria-label'] === '刷新设备目录')!)
    expect(text(root)).toContain('以下是上次加载的相机')
    expect(text(root)).toContain('已加载相机树')
    await search('南门')
    expect(text(root)).not.toContain('已加载相机树')
    expect(text(root)).not.toContain('共 1 台')
    expect(text(root)).not.toContain('upstream error')
  } finally {
    app.unmount()
  }
})

it('检测预览只显示一个重连操作，有原始画面权限时提供切换', async () => {
  vi.stubGlobal('RTCPeerConnection', undefined)
  const original = vi.fn()
  const app = renderer.createApp(TaskLivePreview, {
    task: { name: '检测', cameraName: '东门' },
    canViewOriginal: true,
    onOriginal: original,
  })
  const root = node('root')
  try {
    app.mount(root)
    await nextTick()
    expect(text(root)).toContain('当前浏览器不支持实时预览')
    expect(
      nodes(root).filter((n) => n.type === 'ElButton' && text(n).trim() === '重新连接'),
    ).toHaveLength(1)
    expect(text(root)).toContain('带框画面')
    await click(find(root, '原始画面'))
    expect(original).toHaveBeenCalledOnce()
  } finally {
    app.unmount()
  }
})

it('草稿没有回执时不声称已保存，发布超时只提供查看状态', async () => {
  const timeout = new ApiRequestError('REQUEST_TIMEOUT', 'timeout')
  api.write.mockRejectedValueOnce(timeout).mockResolvedValueOnce({ taskId: '7', version: '2' })
  api.validate.mockResolvedValue({
    issues: [],
    inheritedChanges: [],
    scenarios: [],
    configurationDigest: 'checksum',
  })
  api.publish.mockRejectedValueOnce(timeout)
  const view = vi.fn()
  const app = renderer.createApp(TaskEditor, {
    initial: {
      task: { id: '7', version: '1', publishedVersion: '1' },
      draft: { ...fresh(), name: '东门', cameraId: '1', streamProfileId: '2' },
      scenes: [],
    },
    onViewStatus: view,
  })
  const root = node('root')
  try {
    app.mount(root)
    await nextTick()
    await click(find(root, '保存并启动'))
    expect(text(root)).toContain('暂时无法确认草稿是否保存成功')
    expect(text(root)).not.toContain('草稿已保存')
    expect(api.publish).not.toHaveBeenCalled()
    await click(find(root, '保存并启动'))
    expect(text(root)).toContain('草稿已保存。暂时无法确认这次启动结果')
    await click(find(root, '查看任务状态'))
    expect(view).toHaveBeenCalledExactlyOnceWith('7')
    expect(api.publish).toHaveBeenCalledOnce()
  } finally {
    app.unmount()
  }
})

it.each(['fresh', 'optional', 'failed', 'pending'] as const)(
  '启动前重新获取场景跟踪依赖，旧响应不能覆盖当前状态 %s',
  async (refresh) => {
    const scene = {
      id: '1',
      name: '工位',
      scenarioCode: 'workstation',
      enabled: true,
      defaults: null,
      parameterRevision: 'standard-1',
    }
    const item = { ...binding(scene), trackFps: 0 }
    const option = (required: boolean): NodeOption => ({
      id: 'n',
      name: '节点',
      online: true,
      scenarioTracking: { workstation: required },
    })
    let finishOld!: (value: NodeOption[]) => void
    if (refresh === 'fresh')
      api.nodeOptions
        .mockReturnValueOnce(
          new Promise((resolve) => {
            finishOld = resolve
          }),
        )
        .mockResolvedValueOnce([option(true)])
    else if (refresh === 'optional')
      api.nodeOptions.mockResolvedValueOnce([option(true)]).mockResolvedValueOnce([option(false)])
    else {
      api.nodeOptions.mockResolvedValueOnce([option(false)])
      if (refresh === 'failed') api.nodeOptions.mockRejectedValueOnce(new Error('offline'))
      else api.nodeOptions.mockReturnValueOnce(new Promise(() => {}))
    }
    api.write.mockResolvedValueOnce({ taskId: '7', version: '2' })
    api.validate.mockResolvedValueOnce({
      issues: [],
      inheritedChanges: [],
      configurationDigest: 'checksum',
      scenarios: [
        {
          id: item.taskScenarioId,
          params: { confidence: 0.6, holdSeconds: 2, cooldownSeconds: 60 },
          hitRule: 'CENTER',
          overlapFraction: null,
        },
      ],
    })
    const app = renderer.createApp(TaskEditor, {
      initial: {
        task: { id: '7', version: '1', publishedVersion: '1' },
        draft: { ...fresh(), name: '东门', cameraId: '1', streamProfileId: '2', scenarios: [item] },
        scenes: [scene],
      },
    })
    const root = node('root')
    try {
      app.mount(root)
      await nextTick()
      await click(find(root, '保存并启动'))
      expect(api.write).toHaveBeenCalledOnce()
      expect(api.nodeOptions).toHaveBeenCalledTimes(2)
      if (refresh === 'optional') {
        expect(api.publish).toHaveBeenCalledOnce()
        expect(text(root)).toContain('optional')
        return
      }
      expect(api.publish).not.toHaveBeenCalled()
      if (refresh === 'fresh') {
        finishOld([option(false)])
        await nextTick()
        await nextTick()
        expect(text(root)).toContain('required')
        expect(text(root)).toContain('不会产生持续判定结果')
      } else {
        expect(text(root)).toContain('暂时无法确认处理设备的跟踪要求')
        expect(text(root)).not.toContain('不会产生持续判定结果')
      }
    } finally {
      app.unmount()
    }
  },
)
