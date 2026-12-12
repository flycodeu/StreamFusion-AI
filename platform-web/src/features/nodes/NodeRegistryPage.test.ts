// @vitest-environment vue-renderer
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import type { App } from 'vue'
import { node, nodes, renderer, text } from '../../../tests/support/renderer'
import type { Host } from '../../../tests/support/renderer'

const api = vi.hoisted(() => ({
  loadNodes: vi.fn(),
  createNode: vi.fn(),
  updateNode: vi.fn(),
  deleteNode: vi.fn(),
  rotateNodeToken: vi.fn(),
  probeNode: vi.fn(),
  probeNodeAddress: vi.fn(),
}))

const tasksApi = vi.hoisted(() => ({
  tasks: vi.fn().mockResolvedValue({ items: [], total: 0 }),
}))

vi.mock('./api', () => api)
vi.mock('../algorithm/tasks/api/api', () => tasksApi)

vi.mock('element-plus', async () => {
  const { defineComponent, h, inject, provide } = await import('vue')
  const simpleNames = [
    'ElAlert',
    'ElButton',
    'ElDescriptions',
    'ElDescriptionsItem',
    'ElDropdownMenu',
    'ElDropdownItem',
    'ElForm',
    'ElInput',
    'ElInputNumber',
    'ElOption',
    'ElPagination',
    'ElSelect',
    'ElSwitch',
    'ElTabs',
    'ElTag',
    'ElTooltip',
  ]
  const simple = Object.fromEntries(
    simpleNames.map((name) => [
      name,
      defineComponent({
        inheritAttrs: false,
        setup(_, { attrs, slots }) {
          return () => h(name, attrs, slots.default?.())
        },
      }),
    ]),
  )
  const TABLE_DATA = Symbol('tableData')
  return {
    ...simple,
    vLoading: {},
    ElMessage: { success: vi.fn(), warning: vi.fn() },
    ElMessageBox: { confirm: vi.fn() },
    ElFormItem: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () => h('ElFormItem', attrs, [String(attrs.label ?? ''), slots.default?.()])
      },
    }),
    ElTabPane: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () => h('ElTabPane', attrs, [String(attrs.label ?? ''), slots.default?.()])
      },
    }),
    ElEmpty: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () => h('ElEmpty', attrs, [String(attrs.description ?? ''), slots.default?.()])
      },
    }),
    ElDialog: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () =>
          attrs.modelValue === false
            ? null
            : h('ElDialog', attrs, [slots.default?.(), slots.footer?.()])
      },
    }),
    ElDrawer: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () => (attrs.modelValue === false ? null : h('ElDrawer', attrs, slots.default?.()))
      },
    }),
    ElDropdown: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () => h('ElDropdown', attrs, [slots.default?.(), slots.dropdown?.()])
      },
    }),
    ElTable: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        const rows = () => (attrs.data as Record<string, unknown>[]) ?? []
        provide(TABLE_DATA, rows)
        return () =>
          h('ElTable', attrs, [slots.default?.(), rows().length === 0 ? slots.empty?.() : null])
      },
    }),
    ElTableColumn: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        const rows = inject<() => Record<string, unknown>[]>(TABLE_DATA, () => [])
        return () =>
          h('ElTableColumn', attrs, [
            String(attrs.label ?? ''),
            ...rows().map((row, index) =>
              slots.default
                ? slots.default({ row, $index: index })
                : String(row[String(attrs.prop ?? '')] ?? ''),
            ),
          ])
      },
    }),
  }
})

import { sessionState } from '../../session/state'
import NodeRegistry from '../../views/nodes/Registry.vue'
import NodeDetail from './NodeDetail.vue'
import NodeEditor from './NodeEditor.vue'
import NodeTokenDialog from './NodeTokenDialog.vue'
import type { NodeProvision, NodeRow } from './api'
import { probeFeedback } from './presentation'

const sampleNode: NodeRow = {
  nodeId: 'edge-01',
  name: '东门边缘节点',
  protocol: 'http',
  host: '192.168.1.50',
  port: 8100,
  maxTasks: 8,
  schedulable: 'ACTIVE',
  allowCredentialedStream: true,
  version: '1',
  tokenConfigured: true,
  tokenHint: 'sf_node_exam...7890',
  tokenUpdatedAt: '2026-12-06T15:00:00',
  lastProbeAt: '2026-12-06T15:01:00',
  lastProbeOk: true,
  lastProbeMessage: '连接正常（平台同步，12 ms）',
  remark: '东门网关',
  reportedName: 'edge-agent',
  instanceId: 'inst-1',
  connectionState: 'ONLINE',
  lastHeartbeatAt: '2026-12-06T15:02:00',
  reportedAt: '2026-12-06T15:02:00',
  capabilityStale: false,
  reportStatus: 'CURRENT',
  scenarios: [{ code: 'helmet_missing', revision: 'standard-1' }],
  runtime: 'ONLINE',
  runtimeMode: 'worker',
  admissionStatus: 'AVAILABLE',
  reportedMaxTasks: 8,
  resources: {
    cpuPercent: 24,
    cpuCores: 8,
    memoryUsedMiB: 4096,
    memoryTotalMiB: 16384,
    memoryPercent: 25,
    diskFreeMiB: 102400,
    diskTotalMiB: 204800,
    diskPercent: 50,
    gpuCount: 1,
    gpuName: 'RTX 4090',
    gpuPercent: 30,
    vramUsedMiB: 4096,
    vramTotalMiB: 24576,
    vramPercent: 16.7,
    gpuTempC: 55,
  },
  models: [{ code: 'helmet_detector', name: '安全帽检测', scenarios: ['helmet_missing'] }],
  runningTasks: 2,
  acceptedAssignments: 2,
  assignmentCounts: {
    pendingSync: 0,
    accepted: 0,
    running: 2,
    revoking: 0,
    failed: 0,
  },
}

let root: Host
let app: App<Host>

async function flush() {
  for (let i = 0; i < 4; i++) {
    await Promise.resolve()
    await nextTick()
  }
}

function mount(component: object, props: Record<string, unknown> = {}) {
  root = node('root')
  app = renderer.createApp(component, props)
  app.mount(root)
}

beforeEach(() => {
  vi.clearAllMocks()
})

afterEach(() => {
  app?.unmount()
})

describe('算法节点管理界面', () => {
  it('展示节点列表、标准分页和连通检测列且无模拟文案', async () => {
    api.loadNodes.mockResolvedValue({ items: [sampleNode], page: 1, size: 20, total: 1 })
    mount(NodeRegistry)
    await flush()

    const rendered = text(root)
    expect(nodes(root).some((n) => n.props.class === 'content-page')).toBe(true)
    expect(rendered).toContain('登记节点')
    expect(rendered).toContain('节点')
    expect(rendered).toContain('运行负载')
    expect(rendered).toContain('连通检测')
    expect(rendered).toContain('东门边缘节点')
    expect(rendered).toContain('http://192.168.1.50:8100')
    expect(rendered).toContain('运行 2 · 分配 2 / 8')
    expect(rendered).toContain('CPU 24% · 内存 25% · GPU 30%')
    expect(rendered).toContain('通过')
    expect(rendered).not.toContain('模拟')
    expect(rendered).not.toContain('真实运行')
  })

  it('首次加载失败不显示零条或空表，恢复后空列表只保留一个登记入口', async () => {
    api.loadNodes
      .mockRejectedValueOnce(new Error('Bad Gateway'))
      .mockResolvedValueOnce({ items: [], total: 0 })
    mount(NodeRegistry)
    await flush()
    expect(text(root)).toContain('暂时无法读取算法节点')
    expect(text(root)).not.toMatch(/共 0|尚无已登记|Bad Gateway/)
    expect(nodes(root).some((n) => n.type === 'ElPagination')).toBe(false)
    const retry = nodes(root).find((n) => n.type === 'button' && text(n).includes('重新加载'))!
    ;(retry.props.onClick as () => void)()
    await flush()
    expect(text(root)).toContain('尚无已登记')
    expect(text(root).match(/登记节点/g)).toHaveLength(1)
    expect(nodes(root).some((n) => n.type === 'ElPagination')).toBe(false)
  })

  it('刷新失败保留上次成功的结果与更新时间', async () => {
    api.loadNodes
      .mockResolvedValueOnce({ items: [sampleNode], total: 1 })
      .mockRejectedValueOnce(new Error('network failure'))
    mount(NodeRegistry)
    await flush()
    const refresh = nodes(root).find((n) => n.type === 'ElButton' && text(n) === '刷新')!
    ;(refresh.props.onClick as () => void)()
    await flush()
    expect(text(root)).toMatch(/更新失败，当前显示 \d{2}:\d{2}:\d{2}/)
    expect(text(root)).toContain('东门边缘节点')
    expect(text(root)).not.toContain('network failure')
  })

  it('编辑弹窗校验输入并支持保存前测试连接与签发凭据', async () => {
    const provision: NodeProvision = {
      node: sampleNode,
      accessToken: 'sf_node_example_token_12345678901234567890',
    }
    api.probeNodeAddress.mockResolvedValue({
      reachable: true,
      httpStatus: 200,
      service: 'node-agent',
      mode: 'skeleton',
      latencyMs: 8,
      message: '连接正常（待同步，8 ms）',
      probedAt: '2026-12-06T15:05:00',
    })
    api.createNode.mockResolvedValue(provision)

    const createdEvents: NodeProvision[] = []
    mount(NodeEditor, {
      row: null,
      onCreated: (payload: NodeProvision) => createdEvents.push(payload),
    })
    await flush()

    const rendered = text(root)
    expect(rendered).toContain('接入协议')
    expect(rendered).toContain('节点 IP / 主机名')
    expect(rendered).toContain('测试连接')
    expect(rendered).not.toContain('任务用途')
    expect(rendered).not.toContain('仅模拟')

    const inputs = nodes(root).filter((n) => n.type === 'ElInput')
    const nameInput = inputs[0]
    const idInput = inputs[1]
    const hostInput = inputs[2]
    ;(nameInput.props['onUpdate:modelValue'] as (v: string) => void)('东门边缘节点')
    ;(idInput.props['onUpdate:modelValue'] as (v: string) => void)('edge-01')
    ;(hostInput.props['onUpdate:modelValue'] as (v: string) => void)('http://bad-host')
    await flush()

    const buttons = nodes(root).filter((n) => n.type === 'ElButton')
    const probeBtn = buttons.find((b) => text(b) === '测试连接')!
    const saveBtn = buttons.find((b) => text(b) === '保存')!

    ;(probeBtn.props.onClick as () => void)()
    await flush()
    expect(api.probeNodeAddress).not.toHaveBeenCalled()
    expect(
      nodes(root).some(
        (n) =>
          n.type === 'ElFormItem' && String(n.props.error ?? '').includes('勿包含协议前缀或路径'),
      ),
    ).toBe(true)

    ;(hostInput.props['onUpdate:modelValue'] as (v: string) => void)('192.168.1.50')
    await flush()
    ;(probeBtn.props.onClick as () => void)()
    await flush()
    expect(api.probeNodeAddress).toHaveBeenCalledWith({
      protocol: 'http',
      host: '192.168.1.50',
      port: 8100,
    })
    ;(saveBtn.props.onClick as () => void)()
    await flush()
    expect(api.createNode).toHaveBeenCalledWith({
      nodeId: 'edge-01',
      name: '东门边缘节点',
      protocol: 'http',
      host: '192.168.1.50',
      port: 8100,
      maxTasks: null,
      schedulable: 'ACTIVE',
      allowCredentialedStream: true,
      remark: null,
      version: null,
    })
    expect(createdEvents).toEqual([provision])
  })

  it('凭据签发弹窗展示完整凭据与节点端环境变量配置', async () => {
    const provision: NodeProvision = {
      node: sampleNode,
      accessToken: 'sf_node_example_token_12345678901234567890',
    }
    mount(NodeTokenDialog, { provision })
    await flush()

    const rendered = text(root)
    expect(rendered).toContain('sf_node_example_token_12345678901234567890')
    expect(rendered).toContain('SF_AGENT_PLATFORM_URL=http://127.0.0.1:8070')
    expect(rendered).toContain('SF_AGENT_NODE_ID=edge-01')
    expect(rendered).toContain('SF_AGENT_PLATFORM_TOKEN=sf_node_example_token_12345678901234567890')
    expect(rendered).toContain('如平台后端部署在其他地址或端口，请按实际修改')

    const dialog = nodes(root).find((n) => n.type === 'ElDialog')!
    expect(dialog.props.closeOnClickModal ?? dialog.props['close-on-click-modal']).toBe(false)
  })

  it('测试连接仅校验主机和端口而不提前标红名称和 ID', async () => {
    mount(NodeEditor, { row: null })
    await flush()
    const probeBtn = nodes(root)
      .filter((n) => n.type === 'ElButton')
      .find((b) => text(b) === '测试连接')!
    ;(probeBtn.props.onClick as () => void)()
    await flush()

    const formItems = nodes(root).filter((n) => n.type === 'ElFormItem')
    const nameItem = formItems.find((n) => n.props.label === '节点名称')!
    const idItem = formItems.find((n) => n.props.label === '节点 ID')!
    const hostItem = formItems.find((n) => n.props.label === '节点 IP / 主机名')!
    expect(nameItem.props.error).toBe('')
    expect(idItem.props.error).toBe('')
    expect(String(hostItem.props.error)).toContain('请输入节点 IP')
  })

  it('节点详情请求 RUNNING 任务并展示期望状态和按钮禁用保护', async () => {
    sessionState.me = {
      user: {
        id: '1',
        username: 'admin',
        nickname: 'Admin',
        isSuperAdmin: true,
        mustChangePassword: false,
      },
      modules: ['node_registry', 'algorithm_task'],
      menus: [],
    } as never
    tasksApi.tasks.mockResolvedValue({
      items: [
        {
          id: '10',
          name: '大门安全帽监测',
          publishedVersion: '2',
          desiredState: 'RUNNING',
          actualState: 'RUNNING',
        },
      ],
      total: 1,
    })
    const profilelessNode: NodeRow = {
      ...sampleNode,
      host: null,
      port: null,
      version: null,
    }
    mount(NodeDetail, { node: profilelessNode })
    await flush()

    expect(tasksApi.tasks).toHaveBeenCalledWith({
      nodeId: 'edge-01',
      desired: 'RUNNING',
      page: 1,
      size: 10,
    })
    const rendered = text(root)
    expect(rendered).toContain('任务负载')
    expect(rendered).toContain('24.0%')
    expect(rendered).toContain('RTX 4090')
    expect(rendered).toContain('节点概览')
    expect(rendered).toContain('已同步')
    expect(rendered).toContain('操作要求')
    expect(rendered).toContain('实际状态')
    expect(rendered).toContain('大门安全帽监测')

    const buttons = nodes(root).filter((n) => n.type === 'ElButton')
    const probeBtn = buttons.find((b) => text(b).includes('连通检测'))!
    const rotateBtn = buttons.find((b) => text(b).includes('重置凭据'))!
    expect(probeBtn.props.disabled).toBe(true)
    expect(rotateBtn.props.disabled).toBe(true)
  })

  it('节点详情在声明场景无匹配模型时展示告警提示', async () => {
    const mismatchedNode: NodeRow = {
      ...sampleNode,
      scenarios: [
        { code: 'helmet_missing', revision: 'standard-1' },
        { code: 'fire_smoke', revision: 'standard-1' },
      ],
    }
    mount(NodeDetail, { node: mismatchedNode })
    await flush()

    const alert = nodes(root).find((n) => n.type === 'ElAlert')
    expect(alert).toBeDefined()
    expect(String(alert?.props.title ?? '')).toContain('fire_smoke')
  })
})

it('连接测试只根据已知状态给出操作建议，不展示服务响应文本', () => {
  const probe = {
    reachable: false,
    httpStatus: 200,
    service: null,
    mode: null,
    latencyMs: 12,
    message: 'node-agent service=internal',
    probedAt: '2026-12-12T09:00:00',
  }
  expect(probeFeedback(probe)).toContain('核对服务地址')
  expect(probeFeedback(probe)).not.toContain('internal')
  expect(probeFeedback({ ...probe, httpStatus: 403 })).toContain('访问权限')
  expect(probeFeedback({ ...probe, httpStatus: null })).toContain('地址和端口')
  expect(probeFeedback({ ...probe, reachable: true })).toContain('12 毫秒')
})
