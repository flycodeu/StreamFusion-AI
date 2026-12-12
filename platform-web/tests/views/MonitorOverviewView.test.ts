// @vitest-environment vue-renderer
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, type App } from 'vue'
import { node, nodes, renderer, text } from '../support/renderer'
import { clearIdentity, setIdentity } from '../../src/session/state'
import MonitorOverviewPage from '../../src/features/monitor-overview/MonitorOverviewPage.vue'
import type { MonitorOverview } from '../../src/features/monitor-overview/api/types'
import type { MenuRoute } from '../../src/features/auth/api/types'

const api = vi.hoisted(() => ({
  getMonitorOverview: vi.fn(),
}))

vi.mock('../../src/features/monitor-overview/api/api', () => ({
  getMonitorOverview: api.getMonitorOverview,
}))

vi.mock('../../src/components/charts/EChartBox.vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    default: defineComponent({
      name: 'EChartBox',
      props: ['option', 'height', 'label', 'emptyText'],
      setup(props) {
        return () =>
          h(
            'div',
            {
              class: 'mock-echart',
              'data-label': props.label,
              'data-has-option': Boolean(props.option),
            },
            props.option ? props.label : props.emptyText,
          )
      },
    }),
  }
})

vi.mock('vue-router', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    RouterLink: defineComponent({
      props: ['to'],
      setup(props, { slots }) {
        return () => h('a', { targetRoute: props.to }, slots.default?.())
      },
    }),
  }
})

vi.mock('element-plus', async () => {
  const { defineComponent, h } = await import('vue')
  const wrap = (tag: string) =>
    defineComponent({
      props: ['title', 'type', 'modelValue', 'label', 'value', 'loading'],
      setup(props, { slots, emit }) {
        return () =>
          h(
            tag,
            {
              ...props,
              onClick: () => emit('click'),
            },
            [props.title, slots.default?.()],
          )
      },
    })
  return {
    ElAlert: wrap('div'),
    ElButton: wrap('button'),
    ElOption: wrap('option'),
    ElSelect: wrap('select'),
    ElSkeleton: defineComponent({
      props: ['loading'],
      setup(_, { slots }) {
        return () => h('div', slots.default?.())
      },
    }),
    ElSwitch: wrap('input'),
    ElTag: wrap('span'),
    vLoading: {},
  }
})

function route(id: string, path: string, componentKey: string, moduleKey: string): MenuRoute {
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

function makeFullOverview(days: 7 | 14 = 7): MonitorOverview {
  return {
    generatedAt: '2026-12-01T12:00:00Z',
    trendDays: days,
    overallStatus: 'HEALTHY',
    system: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        sampledAt: '2026-12-01T11:59:50Z',
        stale: false,
        state: 'READY',
        host: {
          os: 'Linux',
          architecture: 'amd64',
          processors: 8,
          cpuPercent: 22.5,
          memoryTotalBytes: 16_000_000_000,
          memoryUsedBytes: 8_000_000_000,
        },
        jvm: {
          javaVersion: '21.0.2',
          pid: '1024',
          cpuPercent: 3.1,
          heapUsedBytes: 256_000_000,
          heapMaxBytes: 1_024_000_000,
          nonHeapUsedBytes: 64_000_000,
          uptimeMillis: 3_600_000,
          startedAt: '2026-12-01T11:00:00Z',
        },
        services: [
          { key: 'mysql', name: 'MySQL', host: '127.0.0.1', port: 3306, status: 'REACHABLE' },
        ],
        gpuStatus: 'UNAVAILABLE',
        gpus: [],
        serviceSummary: { total: 1, healthy: 1, unhealthy: 0, notConfigured: 0 },
        resourceTrend: [
          {
            sampledAt: '2026-12-01T11:59:50Z',
            hostCpuPercent: 22.5,
            hostMemoryPercent: 50.0,
            jvmCpuPercent: 3.1,
            jvmHeapPercent: 25.0,
          },
        ],
      },
    },
    preview: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        capacity: {
          maxSessions: 64,
          occupiedSessions: 5,
          closingSessions: 0,
          maxTranscodes: 64,
          occupiedTranscodes: 1,
          transcodesAvailable: true,
          observedAt: '2026-12-01T12:00:00Z',
        },
        nodeDetailsAuthorized: true,
        nodeSummary: {
          total: 2,
          localCount: 1,
          managedCount: 0,
          zlmDirectCount: 1,
          readyCount: 2,
          drainingCount: 0,
          abnormalCount: 0,
        },
        nodes: [
          {
            nodeId: 'zlm-edge',
            name: 'ZLM-边缘节点',
            kind: 'ZLM_DIRECT',
            desiredMode: 'REMOTE',
            actualState: 'READY',
            reasonCode: null,
            viewers: 3,
            maxViewers: 32,
            transcodes: 0,
            maxTranscodes: 0,
            sources: 2,
            maxSources: 16,
            zlmVersion: '7.0',
            observedAt: '2026-12-01T12:00:00Z',
          },
        ],
      },
    },
    storage: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        instanceCount: 1,
        writableCount: 1,
        accessibleCount: 1,
        abnormalCount: 0,
        uncheckedCount: 0,
        scopeCount: 2,
        totalLogicalBytes: 2_147_483_648,
        totalVisibleObjects: 240,
        instances: [
          {
            instanceId: '101',
            name: '主图床实例',
            writeEnabled: true,
            accessStatus: 'ACCESSIBLE',
            freshness: 'FRESH',
            scopeCount: 2,
            isDefault: true,
            logicalBytes: 2_147_483_648,
            visibleObjects: 240,
            checkedAt: '2026-12-01T11:55:00Z',
          },
        ],
      },
    },
    camera: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        scopedToUser: false,
        deviceCount: 8,
        channelCount: 12,
        groupCount: 3,
        channelLifecycle: { enabled: 10, disabled: 1, pendingAssignment: 1 },
        observation: {
          layer: 'CONTROL',
          accessible: 9,
          failed: 1,
          unsupported: 0,
          neverChecked: 2,
          latestObservedAt: '2026-12-01T11:50:00Z',
        },
        brands: [{ name: 'HIKVISION', count: 8 }],
        accessCategories: [{ name: 'DEVICE', count: 8 }],
      },
    },
    operations: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        todayOperations: { total: 21, success: 20, failure: 1, denied: 0 },
        todayLogins: 6,
        activeIpBlocks: 0,
        securityAlertCount: 1,
        dailyTrend: [
          {
            date: '2026-12-01',
            successCount: 20,
            failureCount: 1,
            deniedCount: 0,
            loginCount: 6,
          },
        ],
        topTargetTypes: [{ name: 'CAMERA', count: 12 }],
        recentFailures: [],
      },
    },
    governance: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        users: { total: 9, enabled: 8, pendingPassword: 1, disabled: 0, locked: 0 },
        departmentCount: 3,
        permissions: {
          roleTotal: 4,
          roleEnabled: 4,
          enabledPageCount: 17,
          totalPageCount: 17,
          cameraScopeAccountCount: 5,
        },
        onlineUsers: {
          status: 'READY',
          activeSessionCount: 4,
          distinctUserCount: 3,
          truncated: false,
        },
      },
    },
  }
}

let app: App | null = null

async function mount() {
  const root = node('root')
  app = renderer.createApp(MonitorOverviewPage)
  app.mount(root)
  await nextTick()
  await vi.waitFor(() => expect(api.getMonitorOverview).toHaveBeenCalled())
  await nextTick()
  return root
}

beforeEach(() => {
  vi.resetAllMocks()
  clearIdentity()
  setIdentity({
    user: {
      id: '1',
      username: 'admin',
      nickname: '超级管理员',
      version: '1',
      status: 1,
      gender: 1,
      mustChangePassword: false,
      avatarKey: null,
      phone: null,
      email: null,
    },
    modules: ['monitor_overview', 'server', 'camera', 'storage', 'audit', 'user', 'role'],
    roles: [],
    routes: [
      route('1007', '/monitor/Server', '/monitor/Server', 'server'),
      route('1006', '/monitor/Audit', '/monitor/Audit', 'audit'),
      route('1106', '/camera/status', '/camera/Status', 'camera'),
      route('1013', '/storage/manage', '/storage/Manage', 'storage'),
    ],
    isSuperAdmin: true,
  })
})

afterEach(() => {
  app?.unmount()
  app = null
})

describe('监控总览页面', () => {
  it('renders full overview metrics, desired vs actual node/storage states, and supports 14-day toggle', async () => {
    api.getMonitorOverview
      .mockResolvedValueOnce(makeFullOverview(7))
      .mockResolvedValueOnce(makeFullOverview(14))

    const root = await mount()
    const content = text(root)

    expect(content).toContain('监控总览')
    expect(content).toContain('整体运行正常')
    expect(content).toContain('最近巡检可访问')
    expect(content).toContain('ZLM / 预览节点')
    expect(content).toContain('角色与权限配置')
    expect(content).toContain('启用页面 17 · 相机授权账户 5')
    expect(content).toContain('期望：远程调度')
    expect(content).toContain('实际：就绪')
    expect(content).toContain('期望：允许写入')
    expect(content).toContain('实际：可达')
    expect(content).toContain('留存安全告警')

    const btn14 = nodes(root).find((n) => n.type === 'button' && text(n).trim() === '近 14 天')
    expect(btn14).toBeDefined()
    ;(btn14?.props.onClick as (() => void) | undefined)?.()
    await vi.waitFor(() => expect(api.getMonitorOverview).toHaveBeenCalledWith(14))
  })

  it('未巡检通道不能显示为全部通过或当前离线', async () => {
    const response = makeFullOverview(7)
    const camera = response.camera.data!
    camera.observation = {
      ...camera.observation,
      accessible: 0,
      failed: 0,
      neverChecked: camera.channelCount,
      unsupported: 0,
      latestObservedAt: null,
    }
    api.getMonitorOverview.mockResolvedValueOnce(response)
    const content = text(await mount())
    expect(content).toContain('尚未全部检查')
    expect(content).toContain('尚未巡检')
    expect(content).not.toMatch(/观测正常|离线 0|口径：|内存中自动滚动保留/)
  })

  it('omits unauthorized sections for scoped business roles and highlights scoped camera visibility', async () => {
    const trimmed = makeFullOverview(7)
    trimmed.system = { authorized: false, status: 'DENIED', reasonCode: null, data: null }
    trimmed.storage = { authorized: false, status: 'DENIED', reasonCode: null, data: null }
    trimmed.operations = { authorized: false, status: 'DENIED', reasonCode: null, data: null }
    trimmed.governance = { authorized: false, status: 'DENIED', reasonCode: null, data: null }
    trimmed.preview = {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        capacity: trimmed.preview.data!.capacity,
        nodeDetailsAuthorized: false,
        nodeSummary: null,
        nodes: [],
      },
    }
    trimmed.camera.data!.scopedToUser = true
    api.getMonitorOverview.mockResolvedValueOnce(trimmed)

    const root = await mount()
    const content = text(root)

    expect(content).toContain('已授权范围')
    expect(content).toContain('实时预览会话')
    expect(content).not.toContain('核心服务状态')
    expect(content).not.toContain('图床存储实例')
    expect(content).not.toContain('操作审计与登录趋势')
  })

  it('renders localized degradation alert when a single section fails', async () => {
    const degraded = makeFullOverview(7)
    degraded.overallStatus = 'DEGRADED'
    degraded.storage = {
      authorized: true,
      status: 'UNAVAILABLE',
      reasonCode: 'SECTION_QUERY_FAILED',
      data: null,
    }
    api.getMonitorOverview.mockResolvedValueOnce(degraded)

    const root = await mount()
    const content = text(root)

    expect(content).toContain('存在关注项')
    expect(content).toContain('该区块聚合查询异常，已自动隔离降级')
    expect(content).toContain('最近巡检可访问')
  })
})
