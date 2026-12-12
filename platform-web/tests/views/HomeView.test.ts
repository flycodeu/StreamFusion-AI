// @vitest-environment vue-renderer
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, type App } from 'vue'
import { node, nodes, renderer, text } from '../support/renderer'
import { clearIdentity, setIdentity } from '../../src/session/state'
import HomeView from '../../src/pages/home/HomeView.vue'
import { ApiRequestError } from '../../src/lib/http/error'
import type { MenuRoute } from '../../src/features/auth/api/types'

const api = vi.hoisted(() => ({
  getHomeSummary: vi.fn(),
  pushRoute: vi.fn(),
}))

vi.mock('vue-router', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    RouterLink: defineComponent({
      props: ['to'],
      setup(props, { slots }) {
        return () => h('a', { targetRoute: props.to }, slots.default?.())
      },
    }),
    useRouter: () => ({ push: api.pushRoute }),
  }
})
vi.mock('../../src/features/home/api/api', () => ({ getHomeSummary: api.getHomeSummary }))
vi.mock('element-plus', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    ElButton: defineComponent({
      setup(_, { slots }) {
        return () => h('button', slots.default?.())
      },
    }),
    ElCard: defineComponent({
      setup(_, { attrs, slots }) {
        return () => h('section', attrs, slots.default?.())
      },
    }),
  }
})

function route(id: string, path: string, componentKey: string, moduleKey = 'camera'): MenuRoute {
  return {
    id,
    name: id,
    type: 'PAGE',
    icon: null,
    visible: true,
    routeName: id,
    path,
    componentKey,
    moduleKey,
    children: [],
  }
}

function identity(routes: MenuRoute[]) {
  setIdentity({
    user: {
      id: '1',
      username: 'admin',
      nickname: '运维员',
      version: '1',
      status: 1,
      gender: 1,
      mustChangePassword: false,
      avatarKey: null,
      phone: null,
      email: null,
    },
    modules: ['camera', 'online_user', 'monitor_overview'],
    roles: [],
    routes,
    isSuperAdmin: false,
  })
}

let app: App | null = null
async function mount() {
  const root = node('root')
  app = renderer.createApp(HomeView)
  app.mount(root)
  await nextTick()
  await vi.waitFor(() => expect(api.getHomeSummary).toHaveBeenCalled())
  await nextTick()
  return root
}

beforeEach(() => {
  vi.resetAllMocks()
  clearIdentity()
  api.getHomeSummary.mockResolvedValue({
    checkedAt: '2026-12-04T12:00:00Z',
    platform: { status: 'UP', checkedAt: '2026-12-04T12:00:00Z' },
    camera: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: { visibleDevices: 2, controlFailedChannels: 2 },
    },
    preview: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: { occupiedSessions: 3, maxSessions: 16, availableSessions: 13 },
    },
    onlineUsers: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: { onlineCount: 5 },
    },
  })
})

afterEach(() => {
  app?.unmount()
  app = null
})

describe('视频工作台', () => {
  it('loads aggregated home summary in a single call, supports card drilldown and shortcuts', async () => {
    identity([
      {
        ...route('video', '/video', ''),
        type: 'DIRECTORY',
        children: [
          route('1', '/video/assets', '/camera/Manage'),
          route('2', '/video/live', '/preview/Center'),
          route('3', '/video/checks', '/camera/Status'),
          route('4', '/monitor/OnlineUsers', '/monitor/OnlineUsers', 'online_user'),
          route('5', '/monitor/Overview', '/monitor/Overview', 'monitor_overview'),
        ],
      },
    ])
    const root = await mount()
    const content = text(root)
    expect(api.getHomeSummary).toHaveBeenCalledTimes(1)
    expect(content).toContain('可见相机2 台')
    expect(content).toContain('全站预览占用3 / 16')
    expect(content).toContain('上次连接检查异常2')
    expect(content.match(/查看异常相机/g)).toHaveLength(1)
    expect(content).toContain('当前在线用户5 人')
    expect(content).toContain('常用入口')

    const cards = nodes(root).filter(
      (item) => item.type === 'section' && typeof item.props.onClick === 'function',
    )
    ;(cards[0]!.props.onClick as () => void)()
    expect(api.pushRoute).toHaveBeenCalledWith('/video/assets')
    ;(cards[2]!.props.onClick as () => void)()
    expect(api.pushRoute).toHaveBeenCalledWith({
      path: '/video/checks',
      query: { observation: 'FAILED' },
    })

    expect(
      nodes(root)
        .filter((item) => item.type === 'a')
        .map((item) => item.props.targetRoute),
    ).toEqual([
      '/video/live',
      { path: '/video/checks', query: { observation: 'FAILED' } },
      '/video/assets',
      '/monitor/Overview',
      '/monitor/OnlineUsers',
      '/video/assets',
      '/video/live',
      '/monitor/OnlineUsers',
      '/monitor/Overview',
    ])
  })

  it('shows the actual result route first for a result-only account and respects hidden menu entries', async () => {
    identity([
      route('1', '/history', '/algorithm/Results', 'algorithm_result'),
      { ...route('2', '/hide', '/algorithm/Tasks', 'algorithm_task'), visible: false },
    ])
    const root = await mount()
    expect(text(root)).toContain('查询识别结果')
    expect(text(root)).not.toContain('任务管理')
    expect(nodes(root).find((item) => item.type === 'a')?.props.targetRoute).toBe('/history')
  })

  it('hides unauthorized cards and shortcuts when sections are denied', async () => {
    identity([])
    api.getHomeSummary.mockResolvedValue({
      checkedAt: '2026-12-04T12:00:00Z',
      platform: { status: 'UP', checkedAt: '2026-12-04T12:00:00Z' },
      camera: { authorized: false, status: 'DENIED', reasonCode: null, data: null },
      preview: { authorized: false, status: 'DENIED', reasonCode: null, data: null },
      onlineUsers: { authorized: false, status: 'DENIED', reasonCode: null, data: null },
    })
    const root = await mount()
    expect(text(root)).toContain('平台服务连接正常')
    expect(text(root)).not.toContain('常用入口')
    expect(nodes(root).filter((item) => item.type === 'a')).toHaveLength(0)
  })

  it('clears the summary without starting a second request on sign-out', async () => {
    identity([route('1', '/video/assets', '/camera/Manage')])
    const root = await mount()
    expect(text(root)).toContain('可见相机2 台')
    clearIdentity()
    await nextTick()
    expect(text(root)).not.toContain('可见相机2 台')
    expect(api.getHomeSummary).toHaveBeenCalledTimes(1)
  })

  it('keeps the request identifier available when home summary fails', async () => {
    identity([route('3', '/video/checks', '/camera/Status')])
    const traceId = 'a'.repeat(32)
    api.getHomeSummary.mockRejectedValue(
      new ApiRequestError('CONNECT_REFUSED', '平台后台未响应，无法连接服务', {
        status: 503,
        traceId,
      }),
    )
    const root = await mount()
    expect(text(root)).toContain('暂时无法加载运行概况')
    const shortcut = nodes(root).find(
      (item) => item.type === 'a' && text(item).includes('查看异常相机'),
    )
    expect(shortcut?.props.targetRoute).toEqual({
      path: '/video/checks',
      query: { observation: 'FAILED' },
    })
    expect(text(root)).not.toContain('平台服务连接异常')
    expect(text(root)).not.toContain('平台后台未响应')
    expect(text(root)).toContain('CONNECT_REFUSED')
    expect(text(root)).toContain(traceId)
    const refresh = nodes(root).find((item) => item.type === 'button' && text(item) === '刷新')!
    ;(refresh.props.onClick as () => void)()
    await vi.waitFor(() => expect(api.getHomeSummary).toHaveBeenCalledTimes(2))
  })
})
