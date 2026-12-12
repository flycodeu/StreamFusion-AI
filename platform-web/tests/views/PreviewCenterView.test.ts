// @vitest-environment vue-renderer
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, reactive } from 'vue'
import type { App } from 'vue'
import type { PreviewChannel, PreviewDevice } from '../../src/features/preview/api/types'
import { ApiRequestError } from '../../src/lib/http/error'
import { node, nodes, renderer, text } from '../support/renderer'
import type { Host } from '../support/renderer'
import Center from '../../src/views/preview/Center.vue'
import { sessionState } from '../../src/session/state'
import type { AuthUser } from '../../src/features/auth/api/types'
import type { SavedView } from '../../src/features/preview/workspace/saved-views'

const api = vi.hoisted(() => ({
  catalog: vi.fn(),
  children: vi.fn(),
  camera: vi.fn(),
  connect: vi.fn(),
  close: vi.fn(),
  query: {} as Record<string, string>,
}))
vi.mock('vue-router', () => ({
  useRoute: () => ({ query: api.query }),
  useRouter: () => ({ push: vi.fn(), back: vi.fn() }),
}))
vi.mock('../../src/features/preview/api/api', () => ({
  getPreviewDevices: api.catalog,
  getPreviewDeviceChannels: api.children,
  getPreviewChannel: api.camera,
}))
vi.mock('../../src/features/preview/player/player', () => ({
  createPreviewPlayer: (events: { lease: (lease: unknown) => void }) => ({
    connect: async (input: unknown) => {
      api.connect(input)
      events.lease({ leaseId: 'lease-1', cameraId: '1', streamProfileId: '11', state: 'READY' })
      throw new ApiRequestError('SIGNAL_REJECTED', '媒体连接被拒绝', {
        traceId: 'abcdef0123456789abcdef0123456789',
        timestamp: '2026-10-17T02:00:00Z',
      })
    },
    close: api.close,
    stats: async () => null,
    recoverVideoError: async () => null,
  }),
}))
vi.mock('element-plus', async () => {
  const { defineComponent, h } = await import('vue')
  const component = (name: string) =>
    defineComponent({
      setup(_, { attrs, slots }) {
        return () => h(name, attrs, slots.default?.())
      },
    })
  return {
    vLoading: {},
    ElButton: component('button'),
    ElDialog: defineComponent({
      setup(_, { slots }) {
        return () => h('dialog', [...(slots.default?.() || []), ...(slots.footer?.() || [])])
      },
    }),
    ElEmpty: component('empty'),
    ElInput: component('input'),
    ElMessage: { info: vi.fn() },
  }
})
vi.mock('../../src/features/preview/catalog/PreviewCameraTree.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      props: ['devices', 'pages'],
      emits: ['channel', 'expandDevice'],
      setup(props, { emit }) {
        return () =>
          h(
            'div',
            {},
            props.devices.flatMap((device: PreviewDevice) => [
              h(
                'button',
                { onClick: () => emit('expandDevice', device.deviceId) },
                `展开${device.name}`,
              ),
              ...(props.pages.get(device.deviceId)?.channels ?? []).map((channel: PreviewChannel) =>
                h('button', { onClick: () => emit('channel', channel) }, `添加${channel.name}`),
              ),
            ]),
          )
      },
    }),
  }
})
vi.mock('../../src/features/preview/workspace/PreviewCapacity.vue', () => ({
  default: { render: () => null },
}))
vi.mock('../../src/features/preview/workspace/PreviewLayoutPicker.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      emits: ['update:modelValue'],
      setup(_, { emit }) {
        return () => h('button', { onClick: () => emit('update:modelValue', '1') }, '选择单屏')
      },
    }),
  }
})
const savedView: SavedView = {
  id: 'local-1',
  name: '测试收藏',
  layout: '36',
  updatedAt: '2026-10-18T00:00:00Z',
  slots: [
    { index: 0, cameraId: '1', profileId: '11' },
    { index: 35, cameraId: '2', profileId: '21' },
  ],
}
vi.mock('../../src/features/preview/workspace/PreviewSavedViews.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      props: ['busy', 'current'],
      emits: ['open'],
      setup(props, { emit }) {
        return () =>
          h('saved-views', { busy: props.busy, current: props.current }, [
            h('button', { onClick: () => emit('open', savedView) }, '打开收藏测试'),
          ])
      },
    }),
  }
})
vi.mock('../../src/features/preview/workspace/PreviewSlotMenu.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      emits: ['close', 'action'],
      setup(_, { attrs, emit }) {
        return () =>
          h('slot-menu', attrs, [
            h('button', { onClick: () => emit('close') }, '关闭操作菜单'),
            h('button', { onClick: () => emit('action', 'diagnostics') }, '菜单排查信息'),
          ])
      },
    }),
  }
})
vi.mock('../../src/features/preview/workspace/PreviewDiagnosticsDialog.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      props: ['failure'],
      setup(props) {
        return () => h('preview-diagnostics', {}, JSON.stringify(props.failure))
      },
    }),
  }
})

class FocusTarget {
  isConnected = true
  focus = vi.fn()
  closest() {
    return this
  }
  getBoundingClientRect() {
    return { right: 300, bottom: 150 }
  }
}
const channel = (cameraId: string): PreviewChannel => ({
  channelId: cameraId,
  name: `通道${cameraId}`,
  deviceId: '1',
  deviceName: '相机1',
  profiles: [
    {
      streamProfileId: `${cameraId}1`,
      label: 'Main',
      usage: 'MAIN',
      enabled: true,
      configured: true,
      videoCodec: 'H264',
      width: null,
      height: null,
      frameRate: null,
      bitrateKbps: null,
    },
  ],
})
const device = (id: string): PreviewDevice => ({
  deviceId: id,
  name: `设备${id}`,
  channelCount: 2,
  groupIds: [],
})
let app: App | null = null
const button = (root: Host, label: string) =>
  nodes(root).find((item) => item.type === 'button' && text(item) === label)!
async function mount() {
  const root = node('root')
  app = renderer.createApp(Center)
  app.mount(root)
  await vi.waitFor(() => expect(text(root)).toContain('已加载 1 台'))
  return root
}
async function add(root: Host) {
  await (button(root, '展开设备1').props.onClick as () => void)()
  await vi.waitFor(() => expect(button(root, '添加通道1')).toBeDefined())
  await (button(root, '添加通道1').props.onClick as () => void)()
  await vi.waitFor(() => expect(text(root)).toContain('暂时无法连接相机'))
}
beforeEach(() => {
  vi.clearAllMocks()
  api.query = {}
  vi.stubGlobal('HTMLElement', FocusTarget)
  vi.stubGlobal('HTMLVideoElement', class {})
  vi.stubGlobal('innerWidth', 1440)
  vi.stubGlobal('innerHeight', 900)
  vi.stubGlobal('document', { addEventListener: vi.fn(), removeEventListener: vi.fn() })
  api.catalog.mockResolvedValue({
    items: [device('1')],
    page: 1,
    size: 100,
    total: 500,
    groups: [],
  })
  api.children.mockResolvedValue({
    items: [channel('1'), channel('2')],
    page: 1,
    size: 100,
    total: 2,
  })
  api.close.mockResolvedValue(undefined)
  api.camera.mockImplementation(async (id: string) => channel(id))
  sessionState.me = { user: { id: '1' } } as AuthUser
})
afterEach(() => {
  app?.unmount()
  app = null
  vi.unstubAllGlobals()
  sessionState.me = null
})

describe('preview actions and diagnostics', () => {
  it('preserves the catalog and preview when the same account identity is refreshed', async () => {
    const root = await mount()
    await add(root)
    const closeCount = api.close.mock.calls.length

    sessionState.me = {
      ...sessionState.me!,
      user: { ...sessionState.me!.user, nickname: '新昵称' },
    }
    await nextTick()
    await nextTick()

    expect(text(root)).toContain('添加通道1')
    expect(text(root)).toContain('暂时无法连接相机')
    expect(text(root)).not.toContain('媒体连接被拒绝')
    expect(api.close).toHaveBeenCalledTimes(closeCount)
  })
  it('loads the root by device and leaves channel and media requests idle', async () => {
    const root = await mount()
    expect(text(root)).toContain('已加载 1 台')
    expect(text(root)).toContain('共 500 台')
    expect(text(root)).not.toContain('点选要看的画面')
    expect(text(root)).not.toContain('新画面将放入')
    expect(api.children).not.toHaveBeenCalled()
    expect(api.connect).not.toHaveBeenCalled()
    expect(nodes(root).filter((item) => item.type === 'article')).toHaveLength(4)
  })
  it('shows the total once after all cameras have loaded', async () => {
    api.catalog.mockResolvedValueOnce({
      items: [device('1')],
      page: 1,
      size: 100,
      total: 1,
      groups: [],
    })
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await vi.waitFor(() => expect(text(root)).toContain('共 1 台'))
    expect(text(root)).not.toContain('已加载')
    expect(text(root).match(/共 1 台/g)).toHaveLength(1)
    expect(button(root, '加载更多')).toBeUndefined()
  })
  it('paginates only the active search after its first page succeeds', async () => {
    const root = await mount()
    const staleClick = button(root, '加载更多').props.onClick as () => void
    const search = nodes(root).find((item) => item.props.placeholder === '搜索相机')!
    const input = search.props['onUpdate:modelValue'] as (value: string) => void
    api.catalog.mockRejectedValueOnce(new Error('目录查询失败'))

    input('车间')
    staleClick()
    await nextTick()
    expect(button(root, '加载更多')).toBeUndefined()
    expect(api.catalog).toHaveBeenCalledTimes(1)
    await vi.waitFor(() => expect(api.catalog).toHaveBeenCalledTimes(2))
    expect(api.catalog.mock.calls[1]![0]).toMatchObject({ page: 1, name: '车间' })
    expect(button(root, '加载更多')).toBeUndefined()
    expect(text(root)).not.toContain('展开设备1')
    expect(text(root)).not.toContain('共 500 台')
    expect(text(root)).toContain('暂时无法加载相机列表')

    api.catalog.mockResolvedValueOnce({
      items: [device('3')],
      page: 1,
      size: 100,
      total: 101,
      groups: [],
    })
    const refresh = nodes(root).find((item) => item.props['aria-label'] === '刷新相机')!
    await (refresh.props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('展开设备3'))
    expect(text(root)).not.toContain('添加通道1')

    api.catalog.mockResolvedValueOnce({
      items: [device('4')],
      page: 2,
      size: 100,
      total: 101,
      groups: [],
    })
    await (button(root, '加载更多').props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('展开设备4'))
    expect(api.catalog.mock.calls[3]![0]).toMatchObject({ page: 2, name: '车间' })
    expect(button(root, '加载更多')).toBeUndefined()
  })
  it('keeps failed, empty and unmatched searches distinct and recoverable', async () => {
    api.catalog.mockRejectedValueOnce(new ApiRequestError('HTTP_502', '请求失败（HTTP 502）'))
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await vi.waitFor(() => expect(text(root)).toContain('暂时无法加载相机列表'))
    expect(text(root)).not.toContain('共 0 台')
    expect(text(root)).not.toContain('HTTP 502')
    expect(nodes(root).some((item) => item.type === 'empty')).toBe(false)
    const toggle = () =>
      nodes(root).find((item) => item.props.class?.toString().includes('catalog-toggle'))!
    expect(text(toggle())).toContain('加载失败，点此处理')
    await (toggle().props.onClick as () => void)()
    await nextTick()
    expect(toggle().props['aria-expanded']).toBe(true)
    expect(text(toggle())).not.toContain('加载失败')
    const empty = { items: [], page: 1, size: 100, total: 0, groups: [] }
    api.catalog.mockResolvedValueOnce(empty)
    await (button(root, '重新加载').props.onClick as () => void)()
    await vi.waitFor(() =>
      expect(nodes(root).find((item) => item.type === 'empty')?.props.description).toBe(
        '当前账号暂无可查看的相机',
      ),
    )
    expect(text(root)).toContain('共 0 台')
    api.catalog.mockResolvedValueOnce(empty)
    const search = nodes(root).find((item) => item.props.placeholder === '搜索相机')!
    ;(search.props['onUpdate:modelValue'] as (value: string) => void)('西门')
    await vi.waitFor(() =>
      expect(nodes(root).find((item) => item.type === 'empty')?.props.description).toBe(
        '没找到“西门”',
      ),
    )
    await (button(root, '清空搜索').props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('展开设备1'))
    await (toggle().props.onClick as () => void)()
    await nextTick()
    expect(text(toggle()).trim()).toBe('相机列表')
  })
  it('shows a loading hint instead of an empty catalog while the initial request is pending', async () => {
    api.catalog.mockReturnValueOnce(new Promise(() => {}))
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await nextTick()
    const toggle = nodes(root).find((item) =>
      item.props.class?.toString().includes('catalog-toggle'),
    )!
    expect(text(toggle)).toContain('正在加载')
    expect(text(root)).not.toContain('暂无可查看')
    expect(text(root)).not.toContain('共 0 台')
  })
  it('marks previous results during failed updates and retries the correct page', async () => {
    const root = await mount()
    api.catalog.mockRejectedValueOnce(new Error('failed'))
    const refresh = nodes(root).find((item) => item.props['aria-label'] === '刷新相机')!
    await (refresh.props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('以下是上次加载的相机'))
    expect(text(root)).toContain('展开设备1')
    expect(text(root)).not.toContain('共 500 台')
    await (button(root, '重新加载').props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('共 500 台'))
    api.catalog.mockRejectedValueOnce(new Error('failed'))
    await (button(root, '加载更多').props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('暂时无法加载更多相机'))
    await (button(root, '重新加载').props.onClick as () => void)()
    expect(api.catalog.mock.calls.at(-1)?.[0]).toMatchObject({ page: 2 })
  })
  it('previews a smaller layout and can enlarge without closing other cameras', async () => {
    const root = await mount()
    const pick = (label: string) => (button(root, label).props.onClick as () => void)()
    const tiles = () => nodes(root).filter((item) => item.type === 'article')
    ;(tiles()[2]!.props.onClick as () => void)()
    await nextTick()
    expect(text(root)).not.toContain('替换第 3 格')
    await add(root)
    await pick('添加通道2')
    await nextTick()
    await pick('选择单屏')
    await nextTick()
    expect(text(root)).toContain('关闭其余 1 路画面')
    await pick('仅放大第 1 格')
    await nextTick()
    expect(tiles()[0]!.props.class).toContain('maximized')
    expect(tiles()).toHaveLength(4)
    expect(text(tiles()[2]!)).toContain('通道1')
    ;(tiles()[0]!.props.onDblclick as () => void)()
    await pick('选择单屏')
    await nextTick()
    await pick('切换布局')
    await nextTick()
    expect(tiles()).toHaveLength(1)
    expect(text(root)).toContain('替换第 1 格 · 通道2')
  })
  it('removes old camera names when permission is lost on refresh', async () => {
    const root = await mount()
    api.catalog.mockRejectedValueOnce(
      new ApiRequestError('FORBIDDEN', 'technical failure', { status: 403 }),
    )
    const refresh = nodes(root).find((item) => item.props['aria-label'] === '刷新相机')!
    await (refresh.props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('请联系管理员'))
    expect(text(root)).not.toContain('展开设备1')
    expect(text(root)).not.toContain('technical failure')
    expect(button(root, '重新加载')).toBeUndefined()
  })
  it('keeps device-entry errors separate from a successful empty channel list', async () => {
    api.query = { mode: 'device', deviceId: '1' }
    api.children.mockRejectedValueOnce(
      new ApiRequestError('HTTP_502', 'technical failure', {
        status: 502,
        traceId: 'a'.repeat(32),
      }),
    )
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await vi.waitFor(() => expect(text(root)).toContain('暂时无法加载相机画面'))
    expect(text(root)).toContain('a'.repeat(32))
    expect(text(root)).not.toContain('technical failure')
    expect(nodes(root).some((item) => item.type === 'empty')).toBe(false)
    await (button(root, '重新加载').props.onClick as () => void)()
    await vi.waitFor(() => expect(text(root)).toContain('通道1'))
  })
  it('retries a failed device-page request when a new search starts', async () => {
    api.catalog.mockRejectedValueOnce(new Error('首屏查询失败'))
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await nextTick()
    const search = nodes(root).find((item) => item.props.placeholder === '搜索相机')!
    ;(search.props['onUpdate:modelValue'] as (value: string) => void)('入口')
    await vi.waitFor(() => expect(api.catalog).toHaveBeenCalledTimes(2))
    expect(api.catalog.mock.calls[1]![0]).toMatchObject({ page: 1, name: '入口' })
    expect(api.children).not.toHaveBeenCalled()
  })
  it('maximizes an occupied tile from its visible control and restores it', async () => {
    const root = await mount()
    await add(root)
    const enlarge = nodes(root).find((item) => item.props['aria-label'] === '放大画面')!
    await (enlarge.props.onClick as (event: unknown) => void)({ stopPropagation: vi.fn() })
    await nextTick()
    let tile = nodes(root).find((item) => item.type === 'article')!
    expect(tile.props.class).toContain('maximized')
    const exit = nodes(root).find((item) => item.props['aria-label'] === '退出大屏')!
    await (exit.props.onClick as (event: unknown) => void)({ stopPropagation: vi.fn() })
    await nextTick()
    tile = nodes(root).find((item) => item.type === 'article')!
    expect(tile.props.class).not.toContain('maximized')
  })
  it('opens the same action menu through the explicit button and preserves diagnostics', async () => {
    const root = await mount()
    await add(root)
    const more = nodes(root).find((item) => item.props['aria-label'] === '通道1 更多操作')!
    expect(more.props['aria-haspopup']).toBe('dialog')
    const trigger = new FocusTarget()
    await (more.props.onClick as (event: unknown) => void)({
      currentTarget: trigger,
      stopPropagation: vi.fn(),
    })
    await nextTick()
    expect(nodes(root).find((item) => item.type === 'slot-menu')?.props['camera-id']).toBe('1')
    await (button(root, '菜单排查信息').props.onClick as () => void)()
    await nextTick()
    const diagnostics = nodes(root).find((item) => item.type === 'preview-diagnostics')!
    expect(text(diagnostics)).toContain('abcdef0123456789abcdef0123456789')
    expect(text(diagnostics)).toContain('lease-1')
    expect(nodes(root).some((item) => item.type === 'slot-menu')).toBe(false)
  })
  it('supports Shift+F10 on a tile and returns focus when the menu closes', async () => {
    const root = await mount()
    await add(root)
    const tile = nodes(root).find((item) => item.type === 'article')!
    const target = new FocusTarget(),
      preventDefault = vi.fn()
    await (tile.props.onKeydown as (event: unknown) => void)({
      key: 'F10',
      shiftKey: true,
      target,
      currentTarget: target,
      preventDefault,
    })
    await nextTick()
    expect(preventDefault).toHaveBeenCalledOnce()
    expect(nodes(root).some((item) => item.type === 'slot-menu')).toBe(true)
    await (button(root, '关闭操作菜单').props.onClick as () => void)()
    await nextTick()
    expect(target.focus).toHaveBeenCalledOnce()
  })
  it('does not auto-restore and applies explicit saved positions through a single connection per profile', async () => {
    const root = await mount()
    expect(api.camera).not.toHaveBeenCalled()
    expect(api.connect).not.toHaveBeenCalled()
    await (button(root, '打开收藏测试').props.onClick as () => void)()
    await vi.waitFor(() => expect(api.connect).toHaveBeenCalledTimes(2))
    expect(api.camera).toHaveBeenCalledTimes(2)
    expect(api.connect).toHaveBeenNthCalledWith(1, {
      channelId: '1',
      profileId: '11',
      usage: 'MAIN',
    })
    expect(api.connect).toHaveBeenNthCalledWith(2, {
      channelId: '2',
      profileId: '21',
      usage: 'MAIN',
    })
    const tiles = nodes(root).filter((item) => item.type === 'article')
    expect(tiles).toHaveLength(36)
    expect(text(tiles[0]!)).toContain('通道1')
    expect(text(tiles[35]!)).toContain('通道2')
    expect(text(tiles[1]!)).not.toContain('通道')
  })
  it('restores a saved view while its retired viewer is still being reclaimed', async () => {
    const root = await mount()
    await add(root)
    api.close.mockRejectedValueOnce(new Error('unconfirmed'))
    await (button(root, '打开收藏测试').props.onClick as () => void)()
    await vi.waitFor(() =>
      expect(nodes(root).find((item) => item.type === 'saved-views')?.props.busy).toBe(false),
    )
    expect(api.camera).toHaveBeenCalledTimes(2)
    expect(api.connect).toHaveBeenCalledTimes(3)
    expect(text(root)).not.toContain('重试关闭')
  })
  it('keeps unavailable profiles and unauthorized cameras in place without silently switching streams', async () => {
    api.camera.mockImplementation(async (id: string) => {
      if (id === '2') throw new ApiRequestError('FORBIDDEN', '权限不足')
      return { ...channel(id), deviceId: '1', profiles: [] }
    })
    const root = await mount()
    await (button(root, '打开收藏测试').props.onClick as () => void)()
    await vi.waitFor(() =>
      expect(nodes(root).filter((item) => item.type === 'article')).toHaveLength(36),
    )
    expect(api.connect).not.toHaveBeenCalled()
    const tiles = nodes(root).filter((item) => item.type === 'article')
    expect(text(tiles[0]!)).toContain('重新检查')
    expect(text(tiles[35]!)).toContain('收藏相机暂不可用')
    expect(nodes(tiles[0]!).some((item) => item.type === 'button' && text(item) === '重连')).toBe(
      false,
    )
  })
  it('rejects duplicate opens and discards late saved-camera results on identity change', async () => {
    const pending: (() => void)[] = []
    api.camera.mockImplementation(
      (id: string) =>
        new Promise((resolve) =>
          pending.push(() => resolve({ ...channel(id), deviceId: '1', profiles: [] })),
        ),
    )
    const root = await mount()
    const open = button(root, '打开收藏测试').props.onClick as () => void
    open()
    open()
    await vi.waitFor(() => expect(api.camera).toHaveBeenCalledTimes(2))
    sessionState.epoch++
    pending.forEach((finish) => finish())
    await nextTick()
    await nextTick()
    expect(api.connect).not.toHaveBeenCalled()
    expect(text(root)).not.toContain('收藏相机暂不可用')
    expect(nodes(root).filter((item) => item.type === 'article')).toHaveLength(4)
  })
  it('rechecks only the failed saved window and retains its exact profile', async () => {
    api.camera.mockRejectedValue(new ApiRequestError('REQUEST_TIMEOUT', '查询超时'))
    const root = await mount()
    await (button(root, '打开收藏测试').props.onClick as () => void)()
    await vi.waitFor(() =>
      expect(nodes(root).filter((item) => item.type === 'article')).toHaveLength(36),
    )
    expect(api.connect).not.toHaveBeenCalled()
    api.camera.mockImplementation(async (id: string) => ({
      ...channel(id),
      deviceId: '1',
      profiles: channel(id).profiles.map((profile) => ({
        ...profile,
        usageHint: profile.usage,
        locatorSummary: { configured: true },
      })),
    }))
    const tile = nodes(root).filter((item) => item.type === 'article')[35]!
    await (button(tile, '重新检查').props.onClick as (event: unknown) => void)({
      stopPropagation: vi.fn(),
    })
    await vi.waitFor(() => expect(api.connect).toHaveBeenCalledOnce())
    expect(api.camera).toHaveBeenCalledTimes(3)
    expect(api.connect).toHaveBeenCalledWith({ channelId: '2', profileId: '21', usage: 'MAIN' })
  })
  it('does not let a late device-entry catalog replace an explicitly opened saved workspace', async () => {
    api.query = { mode: 'device', deviceId: '1' }
    let deliver!: (result: unknown) => void
    api.children.mockReturnValueOnce(
      new Promise((resolve) => {
        deliver = resolve
      }),
    )
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await nextTick()
    const signal = api.children.mock.calls[0]![2] as AbortSignal
    expect(signal.aborted).toBe(false)
    expect(api.connect).not.toHaveBeenCalled()
    await (button(root, '打开收藏测试').props.onClick as () => void)()
    expect(signal.aborted).toBe(true)
    await vi.waitFor(() => expect(api.connect).toHaveBeenCalledTimes(2))
    deliver({ items: [channel('3')], page: 1, size: 100, total: 1 })
    await nextTick()
    await nextTick()
    const tiles = nodes(root).filter((item) => item.type === 'article')
    expect(tiles).toHaveLength(36)
    expect(text(tiles[35]!)).toContain('通道2')
    expect(api.connect).toHaveBeenCalledTimes(2)
  })
  it('replaces the current preview when only the device id in the route changes', async () => {
    api.query = reactive({ mode: 'device', deviceId: '1' })
    api.children
      .mockResolvedValueOnce({ items: [channel('1')], page: 1, size: 100, total: 1 })
      .mockResolvedValueOnce({
        items: [{ ...channel('2'), deviceId: '2', deviceName: '相机2' }],
        page: 1,
        size: 100,
        total: 1,
      })
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await vi.waitFor(() => expect(api.connect).toHaveBeenCalledOnce())
    expect(text(root)).toContain('相机1')

    api.query.deviceId = '2'

    await vi.waitFor(() =>
      expect(api.children).toHaveBeenLastCalledWith(
        '2',
        { page: 1, size: 100 },
        expect.any(AbortSignal),
      ),
    )
    await vi.waitFor(() =>
      expect(api.connect).toHaveBeenLastCalledWith({
        channelId: '2',
        profileId: '21',
        usage: 'MAIN',
      }),
    )
    expect(text(root)).toContain('相机2')
    expect(text(root)).not.toContain('相机1')
    expect(api.close).toHaveBeenCalled()
  })
  it('replaces the previous trial channel and title when opening another device trial', async () => {
    api.query = reactive({ mode: 'device', deviceId: '1', channelId: '1' })
    api.camera.mockImplementation(async (id: string) => ({
      ...channel(id),
      deviceId: id,
      deviceName: `相机${id}`,
    }))
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await vi.waitFor(() => expect(api.connect).toHaveBeenCalledOnce())
    expect(text(root)).toContain('相机1')

    api.query.deviceId = '2'
    api.query.channelId = '2'

    await vi.waitFor(() =>
      expect(api.connect).toHaveBeenLastCalledWith({
        channelId: '2',
        profileId: '21',
        usage: 'MAIN',
      }),
    )
    expect(text(root)).toContain('相机2')
    expect(text(root)).not.toContain('相机1')
  })
  it('cancels device-page reads when the page closes without starting playback', async () => {
    let deliverCatalog!: (result: unknown) => void
    api.catalog.mockReturnValueOnce(new Promise((resolve) => (deliverCatalog = resolve)))
    app = renderer.createApp(Center)
    app.mount(node('root'))
    await nextTick()
    const signal = api.catalog.mock.calls[0]![1] as AbortSignal
    expect(signal.aborted).toBe(false)
    app.unmount()
    app = null
    expect(signal.aborted).toBe(true)
    deliverCatalog({ items: [device('3')], page: 1, size: 100, total: 1, groups: [] })
    await nextTick()
    expect(api.connect).not.toHaveBeenCalled()
  })
  it('shows unavailable saved windows even when a device-entry catalog has no visible channels', async () => {
    api.query = { mode: 'device', deviceId: '1' }
    api.children.mockResolvedValue({ items: [], page: 1, size: 100, total: 0 })
    api.camera.mockRejectedValue(new ApiRequestError('FORBIDDEN', '权限不足'))
    const root = node('root')
    app = renderer.createApp(Center)
    app.mount(root)
    await nextTick()
    await nextTick()
    await (button(root, '打开收藏测试').props.onClick as () => void)()
    await vi.waitFor(() =>
      expect(nodes(root).filter((item) => item.type === 'article')).toHaveLength(36),
    )
    const tiles = nodes(root).filter((item) => item.type === 'article')
    expect(text(tiles[0]!)).toContain('收藏相机暂不可用')
    expect(text(tiles[35]!)).toContain('重新检查')
    expect(api.connect).not.toHaveBeenCalled()
  })
})
