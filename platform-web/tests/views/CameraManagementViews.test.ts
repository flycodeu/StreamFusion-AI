// @vitest-environment vue-renderer
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick, reactive } from 'vue'
import type { App, Component } from 'vue'
import { node, nodes, renderer, text } from '../support/renderer'
import type { Host } from '../support/renderer'
import { clearIdentity } from '../../src/session/state'
import CameraManage from '../../src/views/camera/Manage.vue'
import CameraGroupManage from '../../src/views/camera-group/Manage.vue'
import ScopeManage from '../../src/views/camera-scope/Manage.vue'
import CreateDialog from '../../src/features/camera/access/wizard/CreateDialog.vue'
import DetailDialog from '../../src/features/camera/device/DetailDialog.vue'
import PlanDialog from '../../src/features/camera/status/plans/PlanDialog.vue'
import PlanCameraPicker from '../../src/features/camera/status/plans/PlanCameraPicker.vue'
import DeviceDetailPanel from '../../src/features/camera/device/DeviceDetailPanel.vue'
import DeviceMoveDialog from '../../src/features/camera/device/components/DeviceMoveDialog.vue'
import DeviceEditor from '../../src/features/camera/device/components/DeviceEditor.vue'
import ProfileEditor from '../../src/features/camera/device/components/ProfileEditor.vue'
import ChannelLifecycleDialog from '../../src/features/camera/device/components/ChannelLifecycleDialog.vue'
import CameraAddDialog from '../../src/features/camera/access/wizard/CameraAddDialog.vue'
import ScanPanel from '../../src/features/camera/access/scan/ScanPanel.vue'
import SourceEditor from '../../src/features/camera/source/SourceEditor.vue'
import CandidateSelection from '../../src/features/camera/access/wizard/CandidateSelection.vue'
import ConnectionForm from '../../src/features/camera/access/wizard/ConnectionForm.vue'
import { newConnection } from '../../src/features/camera/access/model/form'
import BulkImportPanel from '../../src/features/camera/access/jobs/BulkImportPanel.vue'
import ImportTasksDialog from '../../src/features/camera/access/jobs/ImportTasksDialog.vue'
import PlatformDirectory from '../../src/features/camera/access/wizard/PlatformDirectory.vue'
import { ApiRequestError } from '../../src/lib/http/error'

const api = vi.hoisted(() => ({
  getCameraStatus: vi.fn(),
  getCameraOptions: vi.fn(),
  getAccessOptions: vi.fn(),
  getIngressStatus: vi.fn(),
  createAccessJob: vi.fn(),
  createScanJob: vi.fn(),
  getAccessJob: vi.fn(),
  cancelAccessJob: vi.fn(),
  previewImport: vi.fn(),
  importCandidates: vi.fn(),
  getImportJobs: vi.fn(),
  previewBulkImport: vi.fn(),
  startBulkImport: vi.fn(),
  getImportItems: vi.fn(),
  getCameras: vi.fn(),
  getCameraDevices: vi.fn(),
  getDeviceChannels: vi.fn(),
  getPatrolDevices: vi.fn(),
  getChannelsForDevice: vi.fn(),
  getCameraDevice: vi.fn(),
  updateCameraDevice: vi.fn(),
  deleteCameraDevice: vi.fn(),
  getDeviceDeleteImpact: vi.fn(),
  deleteCameraDeviceAsset: vi.fn(),
  getCamera: vi.fn(),
  createCamera: vi.fn(),
  createCameraDevice: vi.fn(),
  updateCamera: vi.fn(),
  deleteCamera: vi.fn(),
  createProfile: vi.fn(),
  updateProfile: vi.fn(),
  deleteProfile: vi.fn(),
  getSourceOptions: vi.fn(),
  getSources: vi.fn(),
  getSource: vi.fn(),
  updateSource: vi.fn(),
  deleteSource: vi.fn(),
  createSource: vi.fn(),
  getPlatformRegions: vi.fn(),
  appendRegion: vi.fn(),
  getScopeUsers: vi.fn(),
  getCameraScope: vi.fn(),
  updateCameraScope: vi.fn(),
  getScopeGroupTree: vi.fn(),
  getScopeCameras: vi.fn(),
  getGroupTree: vi.fn(),
  getDevicePlacements: vi.fn(),
  previewDeviceMove: vi.fn(),
  moveDevice: vi.fn(),
  createGroup: vi.fn(),
  updateGroup: vi.fn(),
  deleteGroup: vi.fn(),
  previewCameraLifecycle: vi.fn(),
  confirm: vi.fn(),
  success: vi.fn(),
  getStatusPlans: vi.fn(),
  createStatusPlan: vi.fn(),
  stopStatusPlan: vi.fn(),
  deleteStatusPlan: vi.fn(),
  resumeStatusPlan: vi.fn(),
  inspectPlanTargets: vi.fn(),
}))
vi.mock('../../src/features/camera/device/api/api', () => api)
vi.mock('../../src/features/camera/status/api/plans', () => api)
vi.mock('../../src/features/camera/status/api/api', () => api)
vi.mock('../../src/features/camera/status/api/planTargets', () => api)
vi.mock('../../src/features/camera/access/api/api', () => api)
vi.mock('../../src/features/camera/source/api/api', () => api)
vi.mock('../../src/features/camera/scope/api/api', () => api)
vi.mock('../../src/features/camera/groups/api/api', () => api)
vi.mock('../../src/components/table/ColumnPicker.vue', () => ({ default: { render: () => null } }))
vi.mock('element-plus', async () => {
  const { defineComponent, h, inject, provide } = await import('vue')
  const controls = [
    'ElButton',
    'ElEmpty',
    'ElForm',
    'ElFormItem',
    'ElIcon',
    'ElInput',
    'ElInputNumber',
    'ElOption',
    'ElPagination',
    'ElSelect',
    'ElSwitch',
    'ElTag',
    'ElTooltip',
    'ElCheckbox',
    'ElDescriptions',
    'ElDescriptionsItem',
    'ElTabs',
    'ElTabPane',
    'ElSteps',
    'ElStep',
    'ElRadioGroup',
    'ElRadioButton',
    'ElDropdown',
    'ElDropdownMenu',
    'ElDropdownItem',
  ]
  const simple = Object.fromEntries(
    controls.map((name) => [
      name,
      defineComponent({
        inheritAttrs: false,
        setup(_, { attrs, slots }) {
          return () =>
            h(name, attrs, slots.prefix ? [slots.prefix(), slots.default?.()] : slots.default?.())
        },
      }),
    ]),
  )
  return {
    ...simple,
    ElDropdown: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () => h('ElDropdown', attrs, [slots.default?.(), slots.dropdown?.()])
      },
    }),
    ElTreeSelect: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () =>
          h(
            'ElTreeSelect',
            attrs,
            ((attrs.data as Record<string, unknown>[]) ?? []).map((data) =>
              slots.default?.({ data }),
            ),
          )
      },
    }),
    ElTree: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, expose, slots }) {
        expose({
          filter: () => {},
          setCurrentKey: () => {},
          setCheckedKeys: () => {},
          remove: (node: { parent: unknown }) => {
            node.parent = null
          },
          append: api.appendRegion,
          getNode: () => ({ expand: () => {}, collapse: () => {} }),
        })
        interface TreeData {
          key?: string
          children?: TreeData[]
        }
        const renderNode = (data: TreeData): ReturnType<typeof h> =>
          h('TreeNode', { key: data.key }, [
            slots.default?.({ data }),
            ...(data.children ?? []).map(renderNode),
          ])
        return () =>
          h(
            'ElTree',
            attrs,
            slots.default ? ((attrs.data as TreeData[]) ?? []).map(renderNode) : [],
          )
      },
    }),
    vLoading: {},
    ElMessage: { success: api.success },
    ElMessageBox: { confirm: api.confirm },
    ElDrawer: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () =>
          (attrs.modelValue ?? attrs['model-value'])
            ? h('ElDrawer', attrs, [slots.default?.(), slots.footer?.()])
            : null
      },
    }),
    ElAlert: defineComponent({
      setup(_, { attrs, slots }) {
        return () => h('ElAlert', attrs, [String(attrs.title), slots.default?.()])
      },
    }),
    ElDialog: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        return () =>
          (attrs.modelValue ?? attrs['model-value'])
            ? h('ElDialog', attrs, [slots.default?.(), slots.footer?.()])
            : null
      },
    }),
    ElTable: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        provide('rows', () => attrs.data as Record<string, unknown>[])
        return () => h('ElTable', attrs, slots.default?.())
      },
    }),
    ElTableColumn: defineComponent({
      inheritAttrs: false,
      setup(_, { attrs, slots }) {
        const rows = inject<() => Record<string, unknown>[]>('rows', () => [])
        return () =>
          h(
            'ElTableColumn',
            attrs,
            rows().map((row) => slots.default?.({ row }) ?? String(row[String(attrs.prop)] ?? '')),
          )
      },
    }),
  }
})
const profile = {
  streamProfileId: '20',
  label: '辅码流',
  usageHint: 'SUB',
  usageOrigin: 'MANUAL',
  enabled: true,
  version: '2',
  locatorSummary: { locatorKind: 'RTSP', configured: true, hostMode: 'SOURCE', transport: 'TCP' },
  videoCodec: null,
  width: null,
  height: null,
  frameRate: null,
  bitrateKbps: null,
}
const camera = {
  cameraId: '10',
  name: '炉前',
  remark: null,
  sourceDisplayName: '来源',
  sourceType: 'RTSP',
  groupId: '30',
  groupPath: '厂区',
  lifecycle: 'ENABLED',
  version: '3',
  defaultPreviewProfileId: '20',
  createdAt: '2026-10-06T00:00:00Z',
  updatedAt: '2026-10-06T00:00:00Z',
  profiles: [profile],
}
const device = {
  deviceId: '100',
  groupIds: ['3'],
  name: '设备一',
  identified: true,
  manufacturer: 'Dahua',
  model: '双通道',
  sourceDisplayName: '来源',
  sourceType: 'ONVIF',
  connectionCategory: 'DEVICE',
  channelCount: 2,
  enabledCount: 2,
  disabledCount: 0,
  pendingCount: 0,
}
const source = {
  sourceId: '1',
  name: '来源',
  remark: null,
  version: '4',
  adapterType: 'RTSP',
  enabled: true,
  networkPolicyKey: 'approved',
  credentials: [],
  endpoints: [
    {
      purpose: 'RTSP',
      scheme: 'rtsp',
      host: '192.0.2.10',
      port: 554,
      authMode: 'NONE',
      credentialPurpose: null,
    },
  ],
}
const scope = {
  userId: '5',
  version: '6',
  mode: 'CUSTOM',
  groupIds: ['30', '31'],
  deviceIds: ['10', '11'],
  deviceGrants: [
    { cameraId: '10', deviceId: '10', name: '炉前', lifecycle: 'ENABLED' },
    { cameraId: '11', deviceId: '11', name: '旧画面', lifecycle: 'DISABLED' },
  ],
  groupGrants: [
    { groupId: '30', name: '厂区', path: '厂区' },
    { groupId: '31', name: '深层', path: '厂区 / 深层' },
  ],
  effectiveSummary: {
    effectiveDeviceCount: 2,
    enabledDeviceCount: 1,
    computedAt: '2026-10-06T00:00:00Z',
  },
}
const accessJob = {
  jobId: '900',
  version: '2',
  status: 'SUCCEEDED',
  method: 'RTSP',
  sourceId: null,
  expiresAt: '2099-10-06T00:15:00Z',
  complete: true,
  device: null,
  warnings: [],
  diagnostic: null,
  result: null,
  candidates: [
    {
      candidateId: 'channel-a',
      name: '炉前',
      mappingRequired: false,
      profiles: [
        {
          profileId: 'stream-a',
          name: '主码流',
          usageHint: 'MAIN',
          videoCodec: 'H264',
          width: 1920,
          height: 1080,
          frameRate: 25,
          bitrateKbps: 2048,
        },
        {
          profileId: 'stream-b',
          name: '辅码流',
          usageHint: 'SUB',
          videoCodec: null,
          width: null,
          height: null,
          frameRate: null,
          bitrateKbps: null,
        },
      ],
    },
  ],
}
const impact = {
  confirmation: 'proof',
  expiresAt: '2026-10-06T00:05:00Z',
  targetLifecycle: 'ENABLED',
  targetGroupId: '30',
  gainedUserCount: 2,
  lostUserCount: 0,
  affectedDeviceCount: 1,
  affectedChannelCount: 1,
  fromPath: null,
  toPath: '厂区',
}
const bulkJob = {
  ...accessJob,
  kind: 'BULK_IMPORT',
  method: 'HIK_PLATFORM',
  sourceId: '70',
  sourceVersion: '9',
  status: 'RUNNING',
  candidates: [],
  bulk: {
    groupId: '30',
    pageNumber: 2,
    total: 1200,
    processedCount: 100,
    createdCount: 75,
    existingCount: 25,
    failedCount: 0,
    duplicateCount: 2,
    maxItems: 10000,
  },
}
const button = (root: Host, label: string) =>
  nodes(root).find((item) => item.type === 'ElButton' && text(item) === label)!
const click = async (root: Host, label: string) => {
  await (button(root, label).props.onClick as (event: unknown) => unknown)({
    stopPropagation() {},
    preventDefault() {},
  })
  await nextTick()
}
function accessMethod(dialog: Host, label: string) {
  const picker = nodes(dialog).find(
    (n) => n.type === 'nav' && n.props['aria-label'] === '添加相机方式',
  )!
  return nodes(picker).find((n) => n.type === 'button' && text(n).trim() === label)!
}
async function chooseAccessMethod(dialog: Host, label: string) {
  ;(accessMethod(dialog, label).props.onClick as () => void)()
  await settle()
}
async function setScanAddress(root: Host, label: string, value: string) {
  const first = nodes(root).find(
    (n) => n.type === 'input' && n.props['aria-label'] === label + ' 第 1 段',
  )!
  ;(first.props.onPaste as (e: unknown) => void)({
    clipboardData: { getData: () => value },
    preventDefault() {},
  })
  await nextTick()
}
const field = (root: Host, label: string, kind = 'ElInput') =>
  nodes(nodes(root).find((item) => item.type === 'ElFormItem' && item.props.label === label)!).find(
    (item) => item.type === kind,
  )!
const setField = async (root: Host, label: string, value: unknown, kind = 'ElInput') => {
  ;(field(root, label, kind).props['onUpdate:modelValue'] as (value: unknown) => void)(value)
  await nextTick()
}
async function deviceTab(root: Host, value: string) {
  const tabs = nodes(root).find((item) => item.type === 'ElTabs')!
  if (await (tabs.props['before-leave'] as (value: string) => Promise<boolean>)(value)) {
    ;(tabs.props['onUpdate:modelValue'] as (value: string) => void)(value)
  }
  await settle()
}
async function selectPlatformRegion(root: Host, code = 'A') {
  const tree = nodes(root).find((item) => item.type === 'ElTree')!
  await (tree.props.onNodeClick as (data: unknown, node: unknown) => Promise<void>)(
    { indexCode: `region-${code}`, parentIndexCode: null, name: `平台区域${code}` },
    {},
  )
  await settle()
}
async function openPlatformRegion(root: Host, reused = true) {
  await click(root, reused ? '打开平台目录' : '保存密钥并打开目录')
  expect(api.createAccessJob).not.toHaveBeenCalled()
  await selectPlatformRegion(root)
}
async function platformCatalog() {
  api.getAccessOptions.mockResolvedValue({
    ready: true,
    methods: ['HIK_PLATFORM'],
    adapters: [{ type: 'HIK_PLATFORM', category: 'PLATFORM', discover: true }],
    networkPolicies: [],
    diagnostics: [],
  })
  api.getAccessJob.mockImplementation(async (jobId: string) => ({
    ...accessJob,
    jobId,
    method: 'HIK_PLATFORM',
    candidates: [{ candidateId: jobId, name: `相机${jobId}`, profiles: [] }],
    page: {
      pageNumber: api.createAccessJob.mock.lastCall?.[0].connection.pageNumber,
      pageSize: 100,
      total: 201,
      hasMore: true,
    },
  }))
  return mount(CreateDialog, {
    mode: 'platform',
    initialConnection: { sourceId: '70', sourceVersion: '9', method: 'HIK_PLATFORM' },
  })
}
async function choosePatrolPage(root: Host) {
  await click(root, '下一步')
  if (nodes(root).some((item) => item.type === 'ElFormItem' && item.props.label === '检查方式')) {
    await click(root, '下一步')
    await click(root, '下一步')
  }
  await settle()
}
async function patrolTab(root: Host, tab: 'create' | 'tasks') {
  const tabs = nodes(root).find((item) => item.type === 'ElTabs')!
  ;(tabs.props['onUpdate:modelValue'] as (value: string) => void)(tab)
  await settle()
}
async function patrolCheck(root: Host, label: string, checked: boolean) {
  const checkbox = nodes(root).find(
    (item) => item.type === 'ElCheckbox' && item.props['aria-label'] === label,
  )!
  ;(checkbox.props['onUpdate:modelValue'] as (value: boolean) => void)(checked)
  await settle()
}
async function expandPatrolGroup(root: Host, groupId = '3') {
  const tree = nodes(root).find((item) => item.type === 'ElTree')!
  ;(tree.props.onNodeExpand as (data: unknown) => void)({
    key: `group:${groupId}`,
    kind: 'group',
    groupId,
  })
  await settle()
}
let app: App | null = null
async function mount(component: Component, props = {}) {
  const root = node('root')
  app = renderer.createApp(component, props)
  app.mount(root)
  await settle()
  return root
}
async function settle() {
  for (let i = 0; i < 4; i++) await nextTick()
  await vi.dynamicImportSettled()
  for (let i = 0; i < 8; i++) await nextTick()
}
beforeEach(() => {
  vi.resetAllMocks()
  api.createSource.mockResolvedValue({
    sourceId: '70',
    version: '9',
  })
  api.getPlatformRegions.mockResolvedValue({
    items: [{ indexCode: 'region-A', parentIndexCode: null, name: '平台区域A' }],
    total: 1,
    page: 1,
    size: 100,
  })
  api.inspectPlanTargets.mockResolvedValue({ targets: [], limitExceeded: false })
  clearIdentity()
  api.getCameraOptions.mockResolvedValue({ canManageShared: true, manualStorageReady: true })
  api.getGroupTree.mockResolvedValue([])
  api.getDevicePlacements.mockResolvedValue({
    deviceId: '100',
    version: '4',
    lifecycle: 'PENDING_ASSIGNMENT',
    groupIds: [],
  })
  api.getCameraDevice.mockResolvedValue({
    deviceId: '100',
    sourceId: '1',
    name: '设备一',
    localName: null,
    remark: '北门',
    version: '4',
  })
  api.updateCameraDevice.mockResolvedValue({
    deviceId: '100',
    sourceId: '1',
    name: '入口相机',
    localName: '入口相机',
    remark: '北门',
    version: '5',
  })
  api.getAccessOptions.mockResolvedValue({
    ready: true,
    methods: ['RTSP'],
    adapters: [
      {
        type: 'RTSP',
        label: 'RTSP',
        category: 'RTSP',
        inputKind: 'RTSP_URL',
        autoDetect: false,
        paged: false,
        discover: false,
        resolve: true,
        status: true,
      },
    ],
    networkPolicies: [{ key: 'approved', name: '批准网络' }],
    diagnostics: [],
  })
  api.createAccessJob.mockResolvedValue({ jobId: '900' })
  api.createScanJob.mockResolvedValue({ jobId: '901' })
  api.createCamera.mockResolvedValue({ cameraId: '10' })
  api.createCameraDevice.mockResolvedValue({ deviceId: '20', channelId: '10', version: '0' })
  api.getAccessJob.mockResolvedValue(accessJob)
  api.getImportJobs.mockResolvedValue({ items: [bulkJob], page: 1, size: 20, total: 1 })
  api.previewBulkImport.mockResolvedValue({
    confirmation: 'bulk-proof',
    groupPath: '厂区',
    affectedUserCount: 2,
    declaredTotal: 1200,
    maxItems: 10000,
    pageSize: 100,
  })
  api.startBulkImport.mockResolvedValue(bulkJob)
  api.getImportItems.mockResolvedValue({ items: [], page: 1, size: 20, total: 0 })
  api.cancelAccessJob.mockResolvedValue({ ...accessJob, status: 'CANCELLED' })
  api.previewImport.mockResolvedValue({
    confirmation: 'import-proof',
    groupPath: '厂区',
    affectedUserCount: 2,
    deviceCount: 1,
    selectedChannelCount: 1,
    unresolvedCount: 0,
  })
  api.importCandidates.mockResolvedValue({
    sourceId: '1',
    cameras: [
      {
        candidateId: 'channel-a',
        channelId: '10',
        deviceId: '100',
        version: '0',
        status: 'CREATED',
      },
    ],
    createdCount: 1,
    existingCount: 0,
    createdDeviceCount: 1,
    reusedDeviceCount: 0,
  })
  api.getCameras.mockResolvedValue({ items: [camera], total: 1, page: 1, size: 20 })
  api.getCameraDevices.mockResolvedValue({ items: [device], total: 1, page: 1, size: 20 })
  api.getPatrolDevices.mockResolvedValue({
    items: [{ ...device, groupIds: [] }],
    total: 1,
    page: 1,
    size: 20,
  })
  api.getGroupTree.mockResolvedValue([
    { groupId: '3', name: '视频组', parentId: null, sortOrder: 0, version: '0' },
  ])
  api.getDeviceChannels.mockResolvedValue({ items: [camera], total: 1, page: 1, size: 20 })
  api.getChannelsForDevice.mockResolvedValue({
    items: [{ ...camera, channelId: camera.cameraId }],
    total: 1,
    page: 1,
    size: 20,
  })
  api.getCamera.mockResolvedValue(camera)
  api.updateCamera.mockResolvedValue(camera)
  api.getSourceOptions.mockResolvedValue({
    ready: true,
    adapterTypes: ['RTSP'],
    credentialPurposes: ['RTSP'],
    networkPolicies: [{ key: 'approved', name: '批准网络' }],
  })
  api.getSources.mockResolvedValue({ items: [source], total: 1, page: 1, size: 20 })
  api.getSource.mockResolvedValue(source)
  api.getScopeUsers.mockResolvedValue({
    items: [
      {
        userId: '5',
        username: 'safety',
        nickname: '安全处',
        enabled: true,
        isSuperAdmin: false,
        departments: [
          { id: '2002', name: '研发部门' },
          { id: '2003', name: '运维部门' },
        ],
      },
    ],
    total: 1,
    page: 1,
    size: 20,
  })
  api.getCameraScope.mockResolvedValue(scope)
  api.updateCameraScope.mockResolvedValue(scope)
  api.getScopeGroupTree.mockResolvedValue([
    {
      groupId: '30',
      name: '厂区',
      parentId: null,
      sortOrder: 0,
      version: '0',
      visibleDeviceCount: 2,
    },
    {
      groupId: '31',
      name: '深层',
      parentId: '30',
      sortOrder: 0,
      version: '0',
      visibleDeviceCount: 1,
    },
  ])
  api.getScopeCameras.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
  api.previewCameraLifecycle.mockResolvedValue(impact)
  api.confirm.mockResolvedValue('confirm')
  api.deleteCamera.mockResolvedValue(undefined)
  api.updateProfile.mockResolvedValue(profile)
})
afterEach(() => {
  app?.unmount()
  app = null
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('camera management interaction boundaries', () => {
  it('uses Chinese stream names in details and selectors without modifying asset labels', async () => {
    const rawProfiles = [
      { ...profile, streamProfileId: '21', label: 'mainStream', usageHint: 'MAIN' },
      { ...profile, label: 'subStream' },
      { ...profile, streamProfileId: '22', label: '夜间细节', usageHint: 'CUSTOM' },
    ]
    api.getCamera.mockResolvedValue({ ...camera, profiles: rawProfiles })
    const root = await mount(DetailDialog, { cameraId: '10', canManage: true })
    expect(text(root)).toContain('主码流')
    expect(text(root)).toContain('子码流')
    expect(text(root)).toContain('夜间细节')
    expect(text(root)).not.toContain('mainStream')
    expect(text(root)).not.toContain('subStream')
    const options = nodes(root).filter((item) => item.type === 'ElOption')
    expect(options.find((item) => item.props.value === '21')?.props.label).toBe('主码流')
    expect(options.find((item) => item.props.value === '20')?.props.label).toBe('子码流')
    expect(rawProfiles.map((item) => item.label)).toEqual(['mainStream', 'subStream', '夜间细节'])
    expect(api.updateProfile).not.toHaveBeenCalled()
  })
  it('uses the same names for import candidates while retaining their original selection IDs', async () => {
    const candidate = {
      ...accessJob.candidates[0]!,
      profiles: accessJob.candidates[0]!.profiles.map((item, index) => ({
        ...item,
        name: index === 0 ? 'mainStream' : 'subStream',
      })),
    }
    const selection = {
      candidateId: candidate.candidateId,
      profileIds: ['stream-a', 'stream-b'],
      defaultProfileId: 'stream-b',
    }
    const root = await mount(CandidateSelection, {
      candidates: [candidate],
      disabled: false,
      modelValue: [selection],
    })
    expect(text(root)).toContain('主码流')
    expect(text(root)).toContain('子码流')
    expect(text(root)).not.toContain('mainStream')
    expect(text(root)).not.toContain('subStream')
    const options = nodes(root).filter((item) => item.type === 'ElOption')
    expect(options.find((item) => item.props.value === 'stream-b')?.props.label).toBe('子码流')
    expect(selection.profileIds).toEqual(['stream-a', 'stream-b'])
    expect(selection.defaultProfileId).toBe('stream-b')
    expect(candidate.profiles.map((item) => item.name)).toEqual(['mainStream', 'subStream'])
  })
  it('loads only expanded platform region pages and keeps every level initially collapsed', async () => {
    const connection = { method: 'HIK_PLATFORM', sourceId: '70', sourceVersion: '9' }
    const root = await mount(PlatformDirectory, { connection, disabled: false })
    expect(api.getPlatformRegions).not.toHaveBeenCalled()
    const tree = nodes(root).find((item) => item.type === 'ElTree')!
    expect(tree.props['default-expand-all']).toBe(false)
    const resolve = vi.fn(),
      reject = vi.fn()
    const load = tree.props.load as (
      node: unknown,
      resolve: typeof vi.fn,
      reject: typeof vi.fn,
    ) => Promise<void>
    await load({ level: 0 }, resolve, reject)
    expect(api.getPlatformRegions).toHaveBeenCalledWith({
      connection,
      parentCode: undefined,
      page: 1,
      size: 100,
    })
    api.getPlatformRegions.mockResolvedValueOnce({
      items: [{ indexCode: 'child', name: '子区域' }],
      total: 201,
      size: 100,
    })
    await load({ level: 1, data: { indexCode: 'region-A' } }, resolve, reject)
    expect(api.getPlatformRegions).toHaveBeenLastCalledWith({
      connection,
      parentCode: 'region-A',
      page: 1,
      size: 100,
    })
    expect(resolve.mock.calls[1]![0]).toEqual([
      { indexCode: 'child', name: '子区域' },
      expect.objectContaining({ more: true, nextPage: 2, parentIndexCode: 'region-A', leaf: true }),
    ])
    expect(api.createAccessJob).not.toHaveBeenCalled()
    expect(reject).not.toHaveBeenCalled()
    const parent = { data: { indexCode: 'region-A' } }
    const child = { indexCode: 'child-101', name: '子区域101' }
    api.getPlatformRegions.mockResolvedValueOnce({ items: [child], total: 201, size: 100 })
    const select = tree.props.onNodeClick as (data: unknown, node: unknown) => Promise<void>
    await select(resolve.mock.calls[1]![0][1], { parent })
    expect(api.appendRegion).toHaveBeenCalledWith(child, parent)
    expect(api.appendRegion).toHaveBeenLastCalledWith(
      expect.objectContaining({ nextPage: 3 }),
      parent,
    )
    const last = { indexCode: 'child-201', name: '子区域201' }
    api.getPlatformRegions.mockResolvedValueOnce({ items: [last], total: 201, size: 100 })
    await select(api.appendRegion.mock.calls[1]![0], { parent })
    expect(api.appendRegion).toHaveBeenLastCalledWith(last, parent)
  })
  it.each(['region', 'descendants', 'page'])(
    'retires old candidates before cancelling a platform catalog when changing %s',
    async (change) => {
      const root = await platformCatalog()
      await openPlatformRegion(root)
      await click(root, '选择可导入通道')
      const stalePreview = button(root, '查看导入影响').props.onClick as () => Promise<void>
      const staleBulk = button(root, '导入当前区域全部相机').props.onClick as () => void
      let reject!: (error: Error) => void
      api.cancelAccessJob.mockReturnValueOnce(
        new Promise((_, fail) => {
          reject = fail
        }),
      )
      if (change === 'region') await selectPlatformRegion(root, 'B')
      if (change === 'descendants') {
        const check = nodes(root).find(
          (n) => n.type === 'ElCheckbox' && text(n) === '包含下级区域',
        )!
        ;(check.props.onChange as (value: boolean) => void)(true)
      }
      if (change === 'page') (button(root, '下一页').props.onClick as () => void)()
      await nextTick()
      expect(button(root, '导入当前区域全部相机')).toBeUndefined()
      reject(new Error('cancel timed out'))
      await settle()
      expect(text(root)).not.toContain('相机900')
      expect(button(root, '查看导入影响')).toBeUndefined()
      await stalePreview()
      staleBulk()
      await nextTick()
      expect(api.previewImport).not.toHaveBeenCalled()
      expect(api.previewBulkImport).not.toHaveBeenCalled()
      expect(api.createAccessJob).toHaveBeenCalledOnce()
      api.createAccessJob.mockResolvedValueOnce({ jobId: '901' })
      await click(root, '重新加载本页相机')
      expect(api.cancelAccessJob).toHaveBeenCalledTimes(2)
      expect(api.createAccessJob.mock.calls[1]![0].connection).toMatchObject({
        regionIndexCode: change === 'region' ? 'region-B' : 'region-A',
        includeSubRegions: change === 'descendants',
        pageNumber: change === 'page' ? 2 : 1,
      })
      expect(text(root)).toContain('已选 0 个')
      if (change === 'page') expect(button(root, '导入当前区域全部相机')).toBeUndefined()
      await click(root, '选择可导入通道')
      await click(root, '查看导入影响')
      expect(api.previewImport).toHaveBeenCalledWith(
        '901',
        expect.objectContaining({
          selections: [expect.objectContaining({ candidateId: '901' })],
        }),
      )
    },
  )
  it('retries a lost first platform region request with its original key and region', async () => {
    api.createAccessJob.mockRejectedValueOnce(new Error('response lost'))
    const root = await platformCatalog()
    await openPlatformRegion(root)
    await selectPlatformRegion(root, 'B')
    expect(api.createAccessJob).toHaveBeenCalledOnce()
    await click(root, '重新加载本页相机')
    expect(api.createAccessJob.mock.calls[1]).toEqual(api.createAccessJob.mock.calls[0])
    expect(text(root)).toContain('平台区域A')
    await click(root, '导入当前区域全部相机')
    expect(api.previewBulkImport).toHaveBeenCalledWith('900', { version: '2', groupId: null })
  })
  it('does not start a replacement catalog when cancellation finishes after unmount', async () => {
    const root = await platformCatalog()
    await openPlatformRegion(root)
    let finish!: (value: unknown) => void
    api.cancelAccessJob.mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve
      }),
    )
    await selectPlatformRegion(root, 'B')
    app?.unmount()
    app = null
    finish({ ...accessJob, status: 'CANCELLED' })
    await settle()
    expect(api.createAccessJob).toHaveBeenCalledOnce()
  })
  it('refuses a catalog response belonging to another job or page until refreshed', async () => {
    const root = await platformCatalog()
    const page = { pageNumber: 1, pageSize: 100, total: 201, hasMore: true }
    api.getAccessJob
      .mockResolvedValueOnce({ ...accessJob, jobId: '909', page })
      .mockResolvedValueOnce({ ...accessJob, page: { ...page, pageNumber: 2 } })
    await openPlatformRegion(root)
    for (let i = 0; i < 2; i++) {
      expect(text(root)).toContain('接入任务或目录页与请求不一致')
      expect(button(root, '导入当前区域全部相机')).toBeUndefined()
      expect(button(root, '查看导入影响')).toBeUndefined()
      await click(root, '刷新状态')
    }
    expect(text(root)).toContain('相机900')
    expect(button(root, '导入当前区域全部相机')).toBeDefined()
  })
  it('ignores a late platform tree response after refreshing the directory', async () => {
    let finish!: (value: unknown) => void
    api.getPlatformRegions.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        }),
    )
    const root = await mount(PlatformDirectory, {
      connection: { method: 'HIK_PLATFORM', sourceId: '70', sourceVersion: '9' },
      disabled: false,
    })
    const tree = nodes(root).find((item) => item.type === 'ElTree')!
    const resolve = vi.fn(),
      reject = vi.fn()
    const pending = (
      tree.props.load as (n: unknown, r: typeof vi.fn, e: typeof vi.fn) => Promise<void>
    )({ level: 0 }, resolve, reject)
    await click(root, '刷新目录')
    finish({ items: [{ indexCode: 'old', name: '旧区域' }], total: 1, size: 100 })
    await pending
    expect(resolve).not.toHaveBeenCalled()
    expect(reject).not.toHaveBeenCalled()
  })
  it('gives a single operator-facing TLS message with a directory recovery action', async () => {
    api.getPlatformRegions.mockRejectedValueOnce(
      new ApiRequestError(
        'CAMERA_PLATFORM_TLS_FAILED',
        '平台 HTTPS 证书未受信任或主机名不匹配，请检查后端可信 CA 证书配置，或核对协议与端口',
        { status: 502, traceId: '0123456789abcdef0123456789abcdef' },
      ),
    )
    const root = await mount(PlatformDirectory, {
      connection: { method: 'HIK_PLATFORM', sourceId: '70', sourceVersion: '9' },
      disabled: false,
    })
    const tree = nodes(root).find((item) => item.type === 'ElTree')!
    const resolve = vi.fn(),
      reject = vi.fn()
    await (tree.props.load as (n: unknown, r: typeof vi.fn, e: typeof vi.fn) => Promise<void>)(
      { level: 0 },
      resolve,
      reject,
    )
    await settle()
    expect(reject).toHaveBeenCalledOnce()
    expect(text(root)).toContain('无法安全连接视频平台，请联系管理员。')
    expect(text(root)).not.toContain('后端可信 CA')
    expect(text(root)).not.toContain('请检查名称、引用关系或对象状态后重试')
    expect(nodes(root).some((item) => item.type === 'ElTree')).toBe(false)
    expect(button(root, '重新加载目录')).toBeDefined()
  })
  it('keeps directory errors separate from empty results and shows the next step after recovery', async () => {
    const root = await platformCatalog()
    await click(root, '打开平台目录')
    const loadRoot = async () => {
      const tree = nodes(root).find((item) => item.type === 'ElTree')!
      await (tree.props.load as (n: unknown, r: typeof vi.fn, e: typeof vi.fn) => Promise<void>)(
        { level: 0 },
        vi.fn(),
        vi.fn(),
      )
      await settle()
    }
    api.getPlatformRegions.mockRejectedValueOnce(
      new ApiRequestError('CAMERA_PLATFORM_TIMEOUT', '后端端口和证书', { status: 504 }),
    )
    await loadRoot()
    expect(text(root).match(/连接视频平台超时/g)).toHaveLength(1)
    expect(text(root)).not.toMatch(/后端端口和证书|选择左侧区域|暂无区域|正在加载目录/)
    await click(root, '重新加载目录')
    api.getPlatformRegions.mockResolvedValueOnce({ items: [], total: 0, size: 100 })
    await loadRoot()
    expect(text(root)).not.toMatch(/选择左侧区域|连接视频平台超时/)
    expect(nodes(root).find((item) => item.type === 'ElTree')?.props['empty-text']).toBe(
      '暂无可查看的区域',
    )
    await click(root, '刷新目录')
    api.getPlatformRegions.mockResolvedValueOnce({
      items: [{ indexCode: 'A', name: '区域A' }],
      total: 1,
      size: 100,
    })
    await loadRoot()
    expect(text(root)).toContain('选择左侧区域后查看相机')
    expect(api.createSource).not.toHaveBeenCalled()
  })
  it('keeps preselected cameras and sends explicitly selected group and parallel settings through steps', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '10', name: '组内相机', reasonCode: null }],
      limitExceeded: false,
    })
    api.createStatusPlan.mockResolvedValue({ planId: '1' })
    const root = await mount(PlanDialog, { deviceIds: ['20'] })
    expect(text(root)).toContain('已选 1 台')
    expect(api.inspectPlanTargets).toHaveBeenCalledOnce()
    expect(api.inspectPlanTargets).toHaveBeenCalledWith({ scope: 'PAGE', deviceIds: ['20'] })
    expect(api.createStatusPlan).not.toHaveBeenCalled()
    expect(text(root)).not.toContain('检测间隔')
    await click(root, '清空')
    await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
    await click(root, '下一步')
    await setField(root, '检查方式', 'PARALLEL', 'ElSelect')
    await setField(root, '同时检查数量', 2, 'ElSelect')
    await click(root, '下一步')
    await click(root, '下一步')
    await click(root, '提交任务')
    expect(api.inspectPlanTargets).toHaveBeenCalledWith({ scope: 'GROUPS', groupIds: ['3'] })
    expect(api.createStatusPlan).toHaveBeenCalledWith(
      expect.objectContaining({
        groupIds: ['3'],
        deviceIds: ['10'],
        layer: 'CONTROL',
        dispatchMode: 'PARALLEL',
        parallelism: 2,
      }),
    )
  })
  it('shows selected collapsed groups consistently and deduplicates sibling device placements', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.getGroupTree.mockResolvedValue([
      {
        groupId: '3',
        name: '视频组',
        parentId: null,
        sortOrder: 0,
        version: '0',
        visibleDeviceCount: 1,
      },
      {
        groupId: '4',
        name: '甲组',
        parentId: '3',
        sortOrder: 0,
        version: '0',
        visibleDeviceCount: 1,
      },
      {
        groupId: '5',
        name: '乙组',
        parentId: '3',
        sortOrder: 1,
        version: '0',
        visibleDeviceCount: 1,
      },
    ])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '同一台设备', reasonCode: null, groupIds: ['4', '5'] }],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    const groupCheck = (label: string) =>
      nodes(root).find(
        (item) =>
          item.type === 'ElCheckbox' &&
          item.props['aria-label'] === `选择 ${label} 分组及子分组全部相机`,
      )!
    for (const name of ['视频组', '甲组', '乙组']) {
      expect(groupCheck(name).props['model-value']).toBe(true)
      expect(groupCheck(name).props.indeterminate).toBe(false)
    }
    expect(api.getPatrolDevices).not.toHaveBeenCalled()
    await expandPatrolGroup(root, '4')
    expect(groupCheck('视频组').props['model-value']).toBe(true)
    expect(groupCheck('甲组').props['model-value']).toBe(true)
    expect(text(root)).toContain('已选 1 台')
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('previews and submits the selected channel and MAIN profile without changing preview settings', async () => {
    const target = {
      deviceId: '100',
      name: '录像机',
      reasonCode: null,
      groupIds: ['3'],
      channelId: '10',
      channelName: '通道一',
      streamProfileId: '101',
      profileName: '子码流',
      videoSupported: true,
    }
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockImplementation(async (query) => ({
      targets: [{ ...target, ...(query.targetSelections?.[0] ?? {}) }],
      limitExceeded: false,
    }))
    api.createStatusPlan.mockResolvedValue({ planId: '32' })
    api.getCamera.mockResolvedValue({
      ...camera,
      channelId: '20',
      name: '通道二',
      profiles: [
        { streamProfileId: '201', label: '子码流', usageHint: 'SUB', enabled: true },
        { streamProfileId: '200', label: '主码流', usageHint: 'MAIN', enabled: true },
      ],
    })
    api.getChannelsForDevice.mockResolvedValue({
      items: [{ ...camera, channelId: '20', name: '通道二' }],
      page: 1,
      total: 1,
    })
    api.getCameraStatus.mockResolvedValue({
      profiles: [{ streamProfileId: '201' }, { streamProfileId: '200' }],
    })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await click(root, '下一步')
    await click(root, '下一步')
    await setField(root, '连接成功后检查视频', true, 'ElSwitch')
    await click(root, '调整')
    await settle()
    const select = (label: string) =>
      nodes(root).find((item) => item.type === 'ElSelect' && item.props['aria-label'] === label)!
    ;(select('巡检检测通道').props['onUpdate:modelValue'] as (v: string) => void)('20')
    ;(select('巡检检测通道').props.onChange as () => void)()
    await settle()
    expect(select('巡检检测码流').props.modelValue).toBe('201')
    ;(select('巡检检测码流').props['onUpdate:modelValue'] as (v: string) => void)('200')
    await click(root, '应用')
    await settle()
    const targetSelections = [{ deviceId: '100', channelId: '20', streamProfileId: '200' }]
    expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({
      scope: 'PAGE',
      deviceIds: ['100'],
      targetSelections,
    })
    await click(root, '下一步')
    await click(root, '提交任务')
    expect(api.createStatusPlan).toHaveBeenCalledWith(
      expect.objectContaining({ deviceIds: ['100'], checkVideo: true, targetSelections }),
    )
    expect(api.updateCamera).not.toHaveBeenCalled()
  })
  it('opens patrol from camera management with no automatic page selections', async () => {
    api.getStatusPlans.mockResolvedValue([])
    const root = await mount(CameraManage)
    await click(root, '巡检任务')
    await settle()
    expect(text(root)).toContain('已选 0 台')
    const rootCheck = nodes(root).find(
      (item) => item.type === 'ElCheckbox' && item.props['aria-label'] === '选择全部已授权相机',
    )!
    expect(rootCheck.props['model-value']).toBe(false)
    expect(rootCheck.props.indeterminate).toBe(false)
    expect(button(root, '下一步').props.disabled).toBe(true)
    expect(api.inspectPlanTargets).not.toHaveBeenCalled()
  })
  it.each([2, 3])(
    'computes the root selection from the full authorized total %s without expanding groups',
    async (totalCount) => {
      api.getStatusPlans.mockResolvedValue([])
      api.inspectPlanTargets.mockResolvedValue({
        targets: [
          { deviceId: '100', name: '设备一', reasonCode: null, groupIds: ['3'] },
          { deviceId: '200', name: '设备二', reasonCode: null, groupIds: ['3'] },
        ],
        totalCount,
        limitExceeded: false,
      })
      const root = await mount(PlanDialog)
      await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
      const rootCheck = () =>
        nodes(root).find(
          (item) => item.type === 'ElCheckbox' && item.props['aria-label'] === '选择全部已授权相机',
        )!
      expect(rootCheck().props['model-value']).toBe(totalCount === 2)
      expect(rootCheck().props.indeterminate).toBe(totalCount !== 2)
      await expandPatrolGroup(root)
      expect(rootCheck().props['model-value']).toBe(totalCount === 2)
      expect(text(root)).toContain('已选 2 台')
      expect(api.createStatusPlan).not.toHaveBeenCalled()
    },
  )
  it('only deletes a task after confirmation and refreshes the list with the current version', async () => {
    const plan = {
      planId: '88',
      state: 'ACTIVE',
      targetCount: 1,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      version: '3',
      layer: 'CONTROL',
      dispatchMode: 'POLLING',
      parallelism: 1,
    }
    api.getStatusPlans.mockResolvedValue([plan])
    const root = await mount(PlanDialog)
    await patrolTab(root, 'tasks')
    const remove = () =>
      nodes(root).find((item) => item.type === 'ElDropdownItem' && text(item) === '删除')!
    api.confirm.mockRejectedValueOnce('cancel')
    await (remove().props.onClick as () => Promise<void>)()
    expect(api.deleteStatusPlan).not.toHaveBeenCalled()
    api.getStatusPlans.mockResolvedValue([])
    await (remove().props.onClick as () => Promise<void>)()
    await settle()
    expect(api.deleteStatusPlan).toHaveBeenCalledExactlyOnceWith(plan)
    expect(text(root)).not.toContain('巡检任务 #88')
    expect(api.confirm).toHaveBeenCalledWith(
      expect.stringContaining('检测记录保留'),
      '删除巡检任务',
      expect.objectContaining({ confirmButtonText: '删除' }),
    )
  })
  it('keeps a task after a failed delete and refreshes a version conflict', async () => {
    const plan = {
      planId: '88',
      state: 'STOPPED',
      targetCount: 1,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      version: '3',
      layer: 'CONTROL',
      dispatchMode: 'POLLING',
      parallelism: 1,
    }
    api.getStatusPlans.mockResolvedValue([plan])
    api.deleteStatusPlan.mockRejectedValueOnce(new Error('unavailable'))
    const root = await mount(PlanDialog)
    await patrolTab(root, 'tasks')
    const remove = () =>
      nodes(root).find((item) => item.type === 'ElDropdownItem' && text(item) === '删除')!
    await (remove().props.onClick as () => Promise<void>)()
    await settle()
    expect(text(root)).toContain('巡检任务 #88')
    api.deleteStatusPlan.mockRejectedValueOnce(
      new ApiRequestError('CONFLICT', '任务状态已变化', { status: 409 }),
    )
    await (remove().props.onClick as () => Promise<void>)()
    await settle()
    expect(api.getStatusPlans).toHaveBeenCalledTimes(2)
    expect(text(root)).toContain('任务状态已变化')
    expect(text(root)).toContain('巡检任务 #88')
  })
  it('resumes an unexpired stopped patrol without creating another plan', async () => {
    const plan = {
      planId: '1',
      state: 'STOPPED',
      targetCount: 1,
      intervalMinutes: 60,
      layer: 'MEDIA',
      dispatchMode: 'POLLING',
      parallelism: 1,
      version: '3',
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
    }
    api.getStatusPlans.mockResolvedValue([plan])
    api.resumeStatusPlan.mockResolvedValue({ ...plan, state: 'ACTIVE' })
    const root = await mount(PlanDialog, { deviceIds: [] })
    await patrolTab(root, 'tasks')
    await click(root, '恢复执行')
    expect(api.resumeStatusPlan).toHaveBeenCalledWith(plan)
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('keeps the complete tree while selecting a group and can return from pending to all', async () => {
    const rootGroup = {
      groupId: '30',
      parentId: null,
      name: '厂区',
      sortOrder: 0,
      version: '0',
      visibleDeviceCount: 2,
    }
    const child = { ...rootGroup, groupId: '31', parentId: '30', name: '车间' }
    api.getGroupTree.mockResolvedValue([rootGroup, child])
    const root = await mount(CameraManage)
    const tree = nodes(root).find((n) => n.type === 'ElTree')!
    expect(tree.props.data).toMatchObject([{ groupId: '30', children: [{ groupId: '31' }] }])
    ;(tree.props.onNodeClick as (v: unknown) => void)(child)
    await settle()
    expect(api.getCameraDevices).toHaveBeenLastCalledWith(
      expect.objectContaining({ groupId: '31', includeDescendants: true, page: 1 }),
    )
    expect(text(root)).toContain('厂区 / 车间')
    await click(root, '待归档')
    expect(api.getCameraDevices).toHaveBeenLastCalledWith(
      expect.objectContaining({ lifecycle: 'PENDING_ASSIGNMENT', groupId: undefined }),
    )
    await click(root, '全部相机')
    expect(api.getCameraDevices).toHaveBeenLastCalledWith(
      expect.objectContaining({ lifecycle: undefined, groupId: undefined }),
    )
    expect(nodes(root).some((n) => n.type === 'ElButton' && text(n) === '预览')).toBe(false)
  })

  it('moves a device to one group after previewing its impact', async () => {
    const current = { deviceId: '100', version: '4', lifecycle: 'ENABLED', groupId: '31' }
    api.getDevicePlacements.mockResolvedValue(current)
    api.previewDeviceMove.mockResolvedValue({
      current,
      groupId: '30',
      affectedDeviceCount: 1,
      gainedUserCount: 1,
      lostUserCount: 0,
      confirmation: 'proof',
    })
    api.moveDevice.mockResolvedValue(undefined)
    const saved = vi.fn()
    const root = await mount(DeviceMoveDialog, {
      deviceId: '100',
      name: device.name,
      onSaved: saved,
    })
    const tree = nodes(root).find((n) => n.type === 'ElTreeSelect')!
    expect(api.getDevicePlacements).toHaveBeenCalledExactlyOnceWith('100')
    expect(tree.props.multiple).toBeUndefined()
    expect(tree.props.modelValue).toBe('31')
    expect(button(root, '下一步：确认影响').props.disabled).toBe(true)
    ;(tree.props['onUpdate:modelValue'] as (v: string) => void)('30')
    await settle()
    await click(root, '下一步：确认影响')
    expect(api.previewDeviceMove).toHaveBeenCalledWith('100', {
      version: '4',
      groupId: '30',
    })
    expect(text(root)).toContain('影响 1 台设备')
    await click(root, '保存设备分组')
    expect(api.moveDevice).toHaveBeenCalledExactlyOnceWith('100', {
      version: '4',
      groupId: '30',
      confirmation: 'proof',
    })
    expect(api.updateCamera).not.toHaveBeenCalled()
    expect(saved).toHaveBeenCalledOnce()
  })

  it.each([false, true])(
    'protects pending connection details from search or reuse exit: %s',
    async (exitReuse) => {
      api.getAccessOptions.mockResolvedValue({
        ready: true,
        methods: ['AUTO', 'DAHUA'],
        adapters: [
          {
            type: 'DAHUA',
            label: '大华设备',
            category: 'DEVICE',
            inputKind: 'DEVICE_LOGIN',
            autoDetect: true,
            paged: false,
            discover: true,
            resolve: true,
            status: true,
          },
        ],
        networkPolicies: [{ key: 'approved', name: '网络' }],
        diagnostics: [],
      })
      let resolveDetail!: (value: unknown) => void
      api.getSources.mockResolvedValue({ items: [], total: 0 })
      api.getSource.mockImplementation(
        () =>
          new Promise((resolve) => {
            resolveDetail = resolve
          }),
      )
      const root = await mount(CreateDialog, {
        initialConnection: { sourceId: '1', sourceVersion: '4', method: 'AUTO' },
      })
      const method = () =>
        nodes(root).find((item) => item.type === 'button' && text(item) === '大华设备')!
      expect(method().props.disabled).toBe(true)
      const selector = field(root, '已保存连接', 'ElSelect')
      await (selector.props['remote-method'] as (name: string) => Promise<void>)(
        'not-in-first-page',
      )
      await settle()
      expect(method().props.disabled).toBe(true)
      if (exitReuse) {
        await click(root, '改用新连接')
        await settle()
        expect(method().props.disabled).toBe(false)
      }
      resolveDetail({ ...source, connectionCategory: 'DEVICE', adapterType: null })
      await settle()
      expect(method().props.disabled).toBe(false)
      if (exitReuse) expect(field(root, '设备IP')).toBeDefined()
      else {
        expect(
          nodes(root).some(
            (item) =>
              item.type === 'ElOption' && item.props.value === '1' && item.props.label === '来源',
          ),
        ).toBe(true)
        await (method().props.onClick as () => void)()
        await settle()
        await (
          field(root, '已保存连接', 'ElSelect').props['remote-method'] as (
            name: string,
          ) => Promise<void>
        )('different-name')
        await settle()
        expect(
          nodes(root).some((item) => item.type === 'ElOption' && item.props.value === '1'),
        ).toBe(true)
        await click(root, '读取设备信息')
        expect(api.createAccessJob.mock.calls[0]![0].connection).toMatchObject({
          sourceId: '1',
          sourceVersion: '4',
          method: 'DAHUA',
        })
      }
    },
  )
  it.each([
    ['DEVICE', null, true],
    ['DEVICE', 'HIKVISION', false],
    ['PLATFORM', 'HIK_PLATFORM', false],
    ['RTSP', 'RTSP', false],
  ])(
    'preserves only an unidentified device when switching methods: %s/%s',
    async (category, adapterType, retained) => {
      api.getAccessOptions.mockResolvedValue({
        ready: true,
        methods: ['AUTO', 'DAHUA'],
        adapters: [
          {
            type: 'DAHUA',
            label: '大华设备',
            category: 'DEVICE',
            inputKind: 'DEVICE_LOGIN',
            autoDetect: true,
            paged: false,
            discover: true,
            resolve: true,
            status: true,
          },
        ],
        networkPolicies: [{ key: 'approved', name: '网络' }],
        diagnostics: [],
      })
      api.getSources.mockResolvedValue({ items: [], total: 0 })
      api.getSource.mockResolvedValue({ ...source, connectionCategory: category, adapterType })
      const root = await mount(CreateDialog, {
        initialConnection: { sourceId: '1', sourceVersion: '4', method: 'AUTO' },
      })
      const method = nodes(root).find(
        (item) => item.type === 'button' && text(item) === '大华设备',
      )!
      await (method.props.onClick as () => void)()
      await settle()
      const searchCalls = api.getSources.mock.calls.length
      await (method.props.onClick as () => void)()
      await settle()
      expect(api.getSources).toHaveBeenCalledTimes(searchCalls)
      await click(root, '读取设备信息')
      if (retained) {
        expect(api.createAccessJob.mock.calls[0]![0].connection).toMatchObject({
          method: 'DAHUA',
          sourceId: '1',
          sourceVersion: '4',
        })
        expect(api.getSource).toHaveBeenCalledTimes(1)
      } else expect(api.createAccessJob).not.toHaveBeenCalled()
    },
  )
  it('confirms whole-directory scope once and retries an uncertain start with the same request', async () => {
    api.startBulkImport
      .mockRejectedValueOnce(new Error('lost start response'))
      .mockResolvedValueOnce(bulkJob)
    const root = await mount(BulkImportPanel, { initialJob: accessJob, groupId: '30' })
    expect(api.previewBulkImport).toHaveBeenCalledWith('900', { version: '2', groupId: '30' })
    expect(text(root)).toContain('1200')
    expect(api.startBulkImport).not.toHaveBeenCalled()
    await click(root, '确认整批导入')
    expect(button(root, '返回选择').props.disabled).toBe(true)
    await click(root, '继续上次导入')
    expect(api.startBulkImport.mock.calls[1]).toEqual(api.startBulkImport.mock.calls[0])
    expect(api.startBulkImport.mock.calls[0]![1]).toMatchObject({
      version: '2',
      groupId: '30',
      confirmation: 'bulk-proof',
      clientRequestId: expect.any(String),
    })
    app?.unmount()
    app = null
    expect(api.cancelAccessJob).not.toHaveBeenCalled()
  })
  it('cancels a running bulk task explicitly and retains imported counts in the result', async () => {
    api.getAccessJob.mockResolvedValue(bulkJob)
    api.cancelAccessJob.mockResolvedValue({ ...bulkJob, status: 'CANCELLED' })
    const root = await mount(BulkImportPanel, { initialJob: bulkJob })
    await click(root, '取消导入')
    expect(api.cancelAccessJob).toHaveBeenCalledWith('900')
    expect(text(root)).toContain('已取消')
    expect(text(root)).toContain('75')
    expect(text(root)).toContain('海康平台')
    expect(text(root)).not.toContain('HIK_PLATFORM')
    expect(button(root, '重新读取并重试')).toBeDefined()
  })
  it('does not offer a misleading resume after the whole-directory import limit', async () => {
    const limited = {
      ...bulkJob,
      status: 'PARTIAL',
      diagnostic: { reasonCode: 'IMPORT_LIMIT_REACHED', actionHint: '已达到整批导入上限' },
    }
    api.getAccessJob.mockResolvedValue(limited)
    const root = await mount(BulkImportPanel, { initialJob: limited })
    expect(button(root, '重新读取并重试')).toBeUndefined()
    expect(text(root)).toContain('不会续传剩余目录')
    expect(text(root)).toContain('执行期限')
    expect(text(root)).toContain('75')
  })
  it.each([
    ['CANCELLED_BY_USER', false],
    ['ACTOR_REVOKED', true],
  ])('keeps the correct cancellation guidance for %s', async (reasonCode, visible) => {
    const cancelled = {
      ...bulkJob,
      status: 'CANCELLED',
      diagnostic: { reasonCode, actionHint: 'server diagnostic guidance' },
    }
    api.getAccessJob.mockResolvedValue(cancelled)
    const root = await mount(BulkImportPanel, { initialJob: cancelled })
    expect(text(root).includes('登录已过期或权限已变更')).toBe(visible)
    expect(text(root)).not.toContain('server diagnostic guidance')
    expect(text(root)).toContain(reasonCode)
  })
  it('loads saved import tasks and pages failed items without rendering a second dialog', async () => {
    const failed = { ...bulkJob, status: 'PARTIAL', bulk: { ...bulkJob.bulk, failedCount: 2 } }
    api.getImportJobs.mockResolvedValue({ items: [failed], page: 1, size: 20, total: 1 })
    api.getAccessJob.mockResolvedValue(failed)
    api.getImportItems.mockResolvedValue({
      items: [
        {
          id: '1',
          externalKey: 'platform-key',
          name: '失败相机',
          reasonCode: 'IMPORT_ITEM_INVALID',
          pageNumber: 2,
        },
      ],
      page: 1,
      size: 20,
      total: 21,
    })
    const root = await mount(ImportTasksDialog)
    expect(api.getImportJobs).toHaveBeenCalledWith({ page: 1, size: 20 })
    await click(root, '查看')
    await settle()
    await click(root, '失败明细（2）')
    expect(api.getImportItems).toHaveBeenCalledWith('900', { page: 1, size: 20, status: 'FAILED' })
    expect(text(root)).toContain('失败相机')
    expect(text(root)).toContain('这台相机未导入，请核对相机资料。')
    expect(
      nodes(root).find(
        (item) => item.type === 'details' && text(item).includes('IMPORT_ITEM_INVALID'),
      ),
    ).toBeDefined()
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
    const pager = nodes(root).find((item) => item.type === 'ElPagination')!
    ;(pager.props['onUpdate:currentPage'] as (value: number) => void)(2)
    ;(pager.props.onChange as (page: number, size: number) => void)(2, 20)
    await settle()
    expect(api.getImportItems).toHaveBeenLastCalledWith('900', {
      page: 2,
      size: 20,
      status: 'FAILED',
    })
    await click(root, '返回任务列表')
    await settle()
    expect(api.getImportJobs).toHaveBeenCalledTimes(2)
    expect(api.cancelAccessJob).not.toHaveBeenCalled()
  })
  it.each([false, true])(
    'keeps background import running when the wizard unmounts, unknown response: %s',
    async (responseLost) => {
      if (responseLost) api.startBulkImport.mockRejectedValueOnce(new Error('lost response'))
      api.getAccessOptions.mockResolvedValue({
        ready: true,
        methods: ['HIK_PLATFORM'],
        adapters: [
          {
            type: 'HIK_PLATFORM',
            label: '海康平台',
            category: 'PLATFORM',
            inputKind: 'PLATFORM_APPKEY',
            autoDetect: false,
            paged: true,
            discover: true,
            resolve: true,
            status: true,
          },
        ],
        networkPolicies: [{ key: 'approved', name: '网络' }],
        diagnostics: [],
      })
      api.getAccessJob.mockResolvedValue({
        ...accessJob,
        method: 'HIK_PLATFORM',
        page: { pageNumber: 1, pageSize: 100, total: 1200, hasMore: true },
      })
      const saved = vi.fn(),
        root = await mount(CreateDialog, {
          mode: 'platform',
          initialConnection: { sourceId: '70', sourceVersion: '9', method: 'HIK_PLATFORM' },
          onSaved: saved,
        })
      await openPlatformRegion(root)
      await click(root, '导入当前区域全部相机')
      await settle()
      expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
      await click(root, '确认整批导入')
      if (responseLost) expect(button(root, '继续上次导入')).toBeDefined()
      else {
        await click(root, '完成')
        expect(saved).toHaveBeenCalledWith([])
      }
      app?.unmount()
      app = null
      expect(api.cancelAccessJob).not.toHaveBeenCalled()
    },
  )
  it('restarts a page-level failed bulk import with the same saved platform and destination', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['HIK_PLATFORM'],
      adapters: [
        {
          type: 'HIK_PLATFORM',
          label: '海康平台',
          category: 'PLATFORM',
          inputKind: 'PLATFORM_APPKEY',
          autoDetect: false,
          paged: true,
          discover: true,
          resolve: true,
          status: true,
        },
      ],
      networkPolicies: [{ key: 'approved', name: '网络' }],
      diagnostics: [],
    })
    api.createAccessJob
      .mockResolvedValueOnce({ jobId: '900' })
      .mockResolvedValueOnce({ jobId: '902' })
    api.getAccessJob.mockImplementation(async (jobId: string) => ({
      ...accessJob,
      jobId,
      method: 'HIK_PLATFORM',
      page: { pageNumber: 1, pageSize: 100, total: 1200, hasMore: true },
    }))
    api.startBulkImport.mockResolvedValue({
      ...bulkJob,
      status: 'FAILED',
      diagnostic: { reasonCode: 'DIRECTORY_INCOMPLETE', actionHint: '请重试目录读取' },
    })
    const root = await mount(CreateDialog, {
      mode: 'platform',
      initialConnection: { sourceId: '70', sourceVersion: '9', method: 'HIK_PLATFORM' },
      initialGroupId: '30',
    })
    await openPlatformRegion(root)
    await click(root, '导入当前区域全部相机')
    await settle()
    await click(root, '确认整批导入')
    expect(text(root)).toContain('导入中断')
    await click(root, '重新读取并重试')
    await settle()
    await selectPlatformRegion(root)
    expect(api.createAccessJob.mock.calls[1]![0].connection).toEqual({
      method: 'HIK_PLATFORM',
      sourceId: '70',
      sourceVersion: '9',
      pageNumber: 1,
      pageSize: 100,
      regionIndexCode: 'region-A',
      includeSubRegions: false,
    })
    await click(root, '导入当前区域全部相机')
    await settle()
    expect(api.previewBulkImport).toHaveBeenLastCalledWith('902', { version: '2', groupId: '30' })
  })
  it('saves an offline archive from IP addition without creating a discovery job', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: false,
      methods: [],
      adapters: [
        {
          type: 'EXTENSION_CAMERA',
          label: '已安装设备驱动',
          category: 'DEVICE',
          inputKind: 'DEVICE_LOGIN',
          autoDetect: false,
          paged: false,
          discover: true,
          resolve: true,
          status: true,
        },
      ],
      networkPolicies: [],
      diagnostics: ['未配置联网策略'],
    })
    const root = await mount(CameraManage)
    expect(text(root)).not.toContain('其他操作')
    expect(button(root, '网段搜索')).toBeUndefined()
    expect(text(root)).not.toContain('登记主动接入设备')
    await click(root, '添加相机')
    await settle()
    const dialog = nodes(root).find((n) => n.type === 'ElDialog')!
    for (const label of ['按 IP 添加', '网段搜索', '从平台导入', '使用视频流地址']) {
      expect(accessMethod(dialog, label)).toBeDefined()
    }
    expect(accessMethod(dialog, '仅建档')).toBeUndefined()
    expect(text(dialog)).not.toContain('使用已保存连接')
    expect(
      nodes(dialog)
        .filter((node) => node.type === 'ElFormItem' && node.props.label)
        .slice(0, 4)
        .map((node) => node.props.label),
    ).toEqual(['设备IP', '管理端口', '用户名', '密码'])
    expect(
      nodes(dialog).find((node) => node.type === 'ElFormItem' && node.props.label === '管理端口')
        ?.props.required,
    ).toBeUndefined()
    expect(field(dialog, '管理端口', 'ElInputNumber').props.controls).toBe(false)
    expect(field(dialog, '视频分组', 'ElTreeSelect').props['show-checkbox']).toBeUndefined()
    await setField(dialog, '相机名称', '设备档案')
    await setField(root, '设备IP', '192.0.2.20')
    await click(root, '直接保存资料')
    expect(api.createCameraDevice.mock.calls[0]![0]).toEqual({
      clientRequestId: expect.any(String),
      localName: '设备档案',
      remark: null,
      firstChannel: {
        name: '设备档案',
        remark: null,
        connection: { host: '192.0.2.20', port: 80, scheme: 'http' },
      },
    })
    expect(api.getAccessOptions).toHaveBeenCalledOnce()
    expect(api.createAccessJob).not.toHaveBeenCalled()
    expect(text(root)).toContain('已保存为待归档')
    await click(root, '完成')
    await settle()
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(0)
    expect(api.getCamera).not.toHaveBeenCalled()
  })
  it('saves a name-only device or an addressed device using its current connection fields', async () => {
    const root = await mount(CreateDialog, { adding: true })
    await setField(root, '相机名称', '北门录像机')
    await click(root, '直接保存资料')
    expect(api.createCameraDevice.mock.calls[0]![0]).toEqual({
      clientRequestId: expect.any(String),
      localName: '北门录像机',
      remark: null,
      deviceType: 'UNKNOWN',
    })
    expect(api.createAccessJob).not.toHaveBeenCalled()
    app?.unmount()
    app = null
    const second = await mount(CreateDialog, { adding: true })
    await setField(second, '设备IP', '192.0.2.41')
    await setField(second, '用户名', 'operator')
    await setField(second, '密码', 'fixture')
    await setField(second, '视频端口', 8554, 'ElInputNumber')
    await click(second, '直接保存资料')
    expect(api.createCameraDevice.mock.lastCall![0]).toMatchObject({
      localName: '192.0.2.41',
      firstChannel: {
        connection: {
          host: '192.0.2.41',
          username: 'operator',
          password: 'fixture',
          rtspPort: 8554,
        },
      },
    })
  })
  it('shows missing fields inline and continues from a confirmed save in the same dialog', async () => {
    const changed = vi.fn()
    const root = await mount(CameraAddDialog, {
      initialMethod: 'device',
      initialGroupId: null,
      canPreview: false,
      storageReady: true,
      onChanged: changed,
    })
    const dialog = nodes(root).find((n) => n.type === 'ElDialog')
    const continueCheckbox = () =>
      nodes(root).find((n) => n.type === 'ElCheckbox' && text(n) === '保存后继续录入下一台')!
    await click(root, '连接并读取信息')
    expect(nodes(root).find((n) => n.props.label === '设备IP')?.props.error).toContain('请填写')
    ;(continueCheckbox().props['onUpdate:modelValue'] as (value: boolean) => void)(true)
    await nextTick()
    await click(root, '直接保存资料')
    expect(nodes(root).find((n) => n.props.label === '相机名称')?.props.error).toContain('相机名称')
    expect(text(root)).not.toContain('排查信息')
    expect(api.createCameraDevice).not.toHaveBeenCalled()
    await setField(root, '设备IP', '192.0.2.31')
    await setField(root, '用户名', 'operator')
    await click(root, '直接保存资料')
    expect(nodes(root).find((n) => n.props.label === '密码')?.props.error).toContain('密码')
    await setField(root, '密码', 'temporary')
    await click(root, '直接保存资料')
    await settle()
    expect(changed).toHaveBeenCalledOnce()
    expect(api.createCameraDevice).toHaveBeenCalledOnce()
    expect(nodes(root).find((n) => n.type === 'ElDialog')).toBe(dialog)
    expect(continueCheckbox().props.modelValue).toBe(true)
    for (const label of ['设备IP', '用户名', '密码', '相机名称'])
      expect(field(root, label).props.modelValue).toBe('')
    ;(continueCheckbox().props['onUpdate:modelValue'] as (value: boolean) => void)(false)
    await nextTick()
    await setField(root, '相机名称', '下一台')
    await click(root, '直接保存资料')
    const [first, second] = api.createCameraDevice.mock.calls
    expect(first![0].clientRequestId).not.toBe(second![0].clientRequestId)
    expect(second![0]).not.toHaveProperty('firstChannel')
  })
  it('continues with the confirmed group only after placement succeeds', async () => {
    const changed = vi.fn()
    api.previewDeviceMove.mockResolvedValue({
      current: { version: '4', groupId: null },
      groupId: '30',
      affectedDeviceCount: 1,
      gainedUserCount: 0,
      lostUserCount: 0,
      confirmation: 'review',
    })
    const root = await mount(CameraAddDialog, {
      initialMethod: 'device',
      initialGroupId: '30',
      storageReady: true,
      canPreview: false,
      onChanged: changed,
    })
    await setField(root, '相机名称', '北门')
    const continueCheck = nodes(root).find(
      (n) => n.type === 'ElCheckbox' && text(n) === '保存后继续录入下一台',
    )!
    ;(continueCheck.props['onUpdate:modelValue'] as (value: boolean) => void)(true)
    await nextTick()
    await click(root, '直接保存资料')
    await settle()
    expect(changed).not.toHaveBeenCalled()
    await click(root, '下一步：确认影响')
    await click(root, '保存设备分组')
    await settle()
    expect(api.moveDevice).toHaveBeenCalledOnce()
    expect(api.createCameraDevice).toHaveBeenCalledOnce()
    expect(changed).toHaveBeenCalledOnce()
    expect(field(root, '视频分组', 'ElTreeSelect').props.modelValue).toBe('30')
    expect(field(root, '相机名称').props.modelValue).toBe('')
  })
  it('returns a failed device read to the same draft and saves it without another network job', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['AUTO'],
      adapters: [],
      networkPolicies: [{ key: 'w', name: '现场' }],
      diagnostics: [],
    })
    api.getAccessJob.mockResolvedValueOnce({
      ...accessJob,
      status: 'FAILED',
      candidates: [],
      diagnostic: { reasonCode: 'NETWORK_UNREACHABLE', actionHint: '检查设备网络' },
    })
    const root = await mount(CreateDialog, { adding: true })
    expect(text(root)).toContain('直接保存资料不会检查画面')
    expect(button(root, '连接并读取信息').props.type).toBe('primary')
    expect(button(root, '直接保存资料').props.type).not.toBe('primary')
    await setField(root, '设备IP', '192.0.2.7')
    await setField(root, '用户名', 'operator')
    await setField(root, '密码', 'fixture')
    await click(root, '连接并读取信息')
    await settle()
    expect(button(root, '直接保存资料').props.disabled).toBe(false)
    expect(text(root)).toContain('检查设备网络')
    expect(field(root, '密码').props.modelValue).toBe('fixture')
    await click(root, '直接保存资料')
    expect(api.createCameraDevice.mock.lastCall![0].firstChannel.connection).toMatchObject({
      host: '192.0.2.7',
      username: 'operator',
      password: 'fixture',
    })
    expect(api.createAccessJob).toHaveBeenCalledOnce()
    expect(api.importCandidates).not.toHaveBeenCalled()
  })
  it('blocks accidental dismissal during registration and refreshes saved data when dismissed', async () => {
    let finish!: (value: { deviceId: string; channelId: string }) => void
    api.createCameraDevice.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        }),
    )
    const root = await mount(CameraManage)
    await click(root, '添加相机')
    await settle()
    const dialog = nodes(root).find((n) => n.type === 'ElDialog')!
    expect(accessMethod(dialog, '仅建档')).toBeUndefined()
    expect(text(dialog)).not.toContain('使用已保存连接')
    expect(
      nodes(dialog)
        .filter((node) => node.type === 'ElFormItem' && node.props.label)
        .slice(0, 4)
        .map((node) => node.props.label),
    ).toEqual(['设备IP', '管理端口', '用户名', '密码'])
    expect(
      nodes(dialog).find((node) => node.type === 'ElFormItem' && node.props.label === '管理端口')
        ?.props.required,
    ).toBeUndefined()
    expect(field(dialog, '管理端口', 'ElInputNumber').props.controls).toBe(false)
    expect(field(dialog, '视频分组', 'ElTreeSelect').props['show-checkbox']).toBeUndefined()
    await setField(dialog, '相机名称', '仓库相机')
    await setField(root, '设备IP', '192.0.2.20')
    const saving = click(root, '直接保存资料')
    await nextTick()
    const dismiss = dialog.props['before-close'] as () => Promise<void>
    expect(accessMethod(dialog, '按 IP 添加').props.disabled).toBe(true)
    await dismiss()
    expect(nodes(root).find((n) => n.type === 'ElDialog')).toBe(dialog)
    finish({ deviceId: '22', channelId: '23' })
    await saving
    await settle()
    const previousReads = api.getCameraDevices.mock.calls.length
    await dismiss()
    await settle()
    expect(nodes(root).some((n) => n.type === 'ElDialog')).toBe(false)
    expect(api.getCameraDevices.mock.calls.length).toBeGreaterThan(previousReads)
    expect(api.createCameraDevice).toHaveBeenCalledOnce()
  })
  it('keeps the scan and manual registration forms outside inert HTML templates', async () => {
    for (const component of [CreateDialog, ScanPanel]) {
      const root = await mount(component, { adding: true })
      const inputs = nodes(root).filter((n) => n.type === 'ElInput' || n.type === 'input')
      expect(inputs.length).toBeGreaterThan(0)
      for (const template of nodes(root).filter((n) => n.type === 'template')) {
        expect(nodes(template).some((n) => inputs.includes(n))).toBe(false)
      }
      app?.unmount()
      app = null
    }
  })
  it('changes default management ports, preserves a custom port and retries a rejected device login', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['AUTO'],
      adapters: [],
      networkPolicies: [{ key: 'w', name: '现场' }],
      diagnostics: [],
    })
    api.getAccessJob.mockResolvedValueOnce({
      ...accessJob,
      method: 'AUTO',
      status: 'FAILED',
      candidates: [],
      diagnostic: { reasonCode: 'AUTHENTICATION_FAILED', actionHint: '请检查账号和密码' },
    })
    const root = await mount(CreateDialog, { mode: 'device', adding: true })
    await setField(root, '设备IP', '192.0.2.2')
    await setField(root, '连接协议', 'https', 'ElSelect')
    expect(field(root, '管理端口', 'ElInputNumber').props.modelValue).toBe(443)
    await setField(root, '管理端口', 8443, 'ElInputNumber')
    ;(field(root, '管理端口', 'ElInputNumber').props.onChange as () => void)()
    await setField(root, '连接协议', 'http', 'ElSelect')
    expect(field(root, '管理端口', 'ElInputNumber').props.modelValue).toBe(8443)
    await setField(root, '用户名', 'operator')
    await setField(root, '密码', 'first')
    await click(root, '连接并读取信息')
    expect(button(root, '直接保存资料')).toBeDefined()
    expect(api.importCandidates).not.toHaveBeenCalled()
    expect(field(root, '设备IP').props.modelValue).toBe('192.0.2.2')
    expect(field(root, '密码').props.modelValue).toBe('')
    await setField(root, '用户名', 'operator')
    await setField(root, '密码', 'second')
    await click(root, '连接并读取信息')
    expect(api.createAccessJob.mock.calls[1]![0].connection.password).toBe('second')
  })
  it('resets device pagination when the user changes the page size', async () => {
    api.getCameraDevices.mockResolvedValue({ items: [device], total: 200, page: 1, size: 20 })
    const root = await mount(CameraManage)
    const pager = nodes(root).find((item) => item.type === 'ElPagination')!
    ;(pager.props['onUpdate:currentPage'] as (value: number) => void)(3)
    await (pager.props.onChange as () => Promise<void>)()
    expect(api.getCameraDevices).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 3, size: 20 }),
    )
    ;(pager.props['onUpdate:pageSize'] as (value: number) => void)(50)
    ;(pager.props.onSizeChange as () => void)()
    await (pager.props.onChange as () => Promise<void>)()
    expect(api.getCameraDevices).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 1, size: 50 }),
    )
    expect(pager.props['page-sizes']).toEqual([20, 50, 100])
  })
  it('opens the responsive group drawer and closes it after choosing a group', async () => {
    const root = await mount(CameraManage)
    const toggle = nodes(root).find(
      (item) => item.type === 'ElButton' && item.props.class === 'mobile-group-toggle',
    )!
    await (toggle.props.onClick as () => void)()
    await settle()
    const drawer = nodes(root).find((item) => item.type === 'ElDrawer')!
    expect(drawer).toBeDefined()
    const all = nodes(drawer).find(
      (item) => item.type === 'ElButton' && text(item).includes('全部相机'),
    )!
    await (all.props.onClick as () => void)()
    await settle()
    expect(nodes(root).some((item) => item.type === 'ElDrawer')).toBe(false)
    expect(api.getCameraDevices).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 1, groupId: undefined }),
    )
  })
  it('reports missing storage keys separately from network-policy readiness even without credentials', async () => {
    const root = await mount(CreateDialog, { adding: true, storageReady: false })
    await setField(root, '相机名称', '手工登记')
    await setField(root, '设备IP', '192.0.2.20')
    await setField(root, '用户名', 'operator')
    await setField(root, '密码', 'example-only')
    await click(root, '直接保存资料')
    expect(text(root)).toContain('暂时无法保存设备资料')
    expect(api.createCameraDevice).not.toHaveBeenCalled()
    await setField(root, '用户名', '')
    await setField(root, '密码', '')
    await click(root, '直接保存资料')
    expect(api.createCameraDevice).not.toHaveBeenCalled()
    expect(api.createAccessJob).not.toHaveBeenCalled()
  })
  it('keeps a created manual camera when group placement is cancelled and never resubmits creation', async () => {
    const saved = vi.fn(),
      root = await mount(CameraAddDialog, {
        initialMethod: 'device',
        storageReady: true,
        canPreview: false,
        initialGroupId: null,
        onSaved: saved,
      })
    await setField(root, '相机名称', '待归档档案')
    await setField(root, '设备IP', '192.0.2.20')
    await setField(root, '视频分组', '30', 'ElTreeSelect')
    await click(root, '直接保存资料')
    await settle()
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
    expect(button(root, '直接保存资料')).toBeUndefined()
    expect(api.createCameraDevice).toHaveBeenCalledOnce()
    await click(root, '取消')
    await click(root, '完成')
    expect(saved).toHaveBeenCalledWith(['10'])
    expect(api.updateCamera).not.toHaveBeenCalled()
    expect(api.createCameraDevice).toHaveBeenCalledOnce()
  })
  it('switches camera connection and profile editing inside the detail container', async () => {
    api.getCamera.mockResolvedValue({ ...camera, sourceId: '1', sourceVersion: '4' })
    const root = await mount(DetailDialog, { cameraId: '10', canManage: true })
    await click(root, '连接设置')
    await settle()
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
    expect(field(root, '连接名称')).toBeDefined()
    expect(button(root, '保存本地资料')).toBeUndefined()
    await click(root, '关闭')
    await click(root, '编辑')
    await settle()
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
    expect(field(root, '码流标签')).toBeDefined()
    expect(button(root, '保存本地资料')).toBeUndefined()
  })
  it('protects an unsaved camera draft from reload and shared settings until saved or reverted', async () => {
    api.getCamera.mockResolvedValue({ ...camera, sourceId: '1', sourceVersion: '4' })
    const root = await mount(DetailDialog, { cameraId: '10', canManage: true })
    await setField(root, '通道名称', '未保存的名称')
    expect(button(root, '刷新资料').props.disabled).toBe(true)
    expect(button(root, '连接设置').props.disabled).toBe(true)
    expect(button(root, '编辑').props.disabled).toBe(true)
    expect(button(root, '删除').props.disabled).toBe(true)
    await click(root, '刷新资料')
    expect(api.getCamera).toHaveBeenCalledOnce()
    expect(field(root, '通道名称').props.modelValue).toBe('未保存的名称')
    await click(root, '撤销修改')
    expect(field(root, '通道名称').props.modelValue).toBe(camera.name)
    expect(button(root, '连接设置').props.disabled).toBe(false)
    await click(root, '编辑')
    await settle()
    expect(field(root, '码流标签')).toBeDefined()
  })
  it('keeps local changes after a rejected save and resets the draft only after a successful save', async () => {
    const root = await mount(DetailDialog, { cameraId: '10', canManage: true })
    await setField(root, '通道名称', ' 新名称 ')
    api.updateCamera.mockRejectedValueOnce(new ApiRequestError('VERSION_CONFLICT', '资料已更新'))
    await click(root, '保存本地资料')
    expect(field(root, '通道名称').props.modelValue).toBe(' 新名称 ')
    expect(button(root, '编辑').props.disabled).toBe(true)
    api.updateCamera.mockResolvedValueOnce({ ...camera, name: '新名称', version: '4' })
    await click(root, '保存本地资料')
    expect(field(root, '通道名称').props.modelValue).toBe('新名称')
    expect(button(root, '撤销修改')).toBeUndefined()
    expect(button(root, '编辑').props.disabled).toBe(false)
  })
  it('requires explicit discard to close a dirty camera detail from either close entry', async () => {
    const closed = vi.fn()
    const root = await mount(DetailDialog, { cameraId: '10', canManage: true, onClose: closed })
    await setField(root, '备注', '保留这段草稿')
    api.confirm.mockRejectedValueOnce('cancel')
    await click(root, '关闭')
    expect(closed).not.toHaveBeenCalled()
    expect(field(root, '备注').props.modelValue).toBe('保留这段草稿')
    const dialog = nodes(root).find((item) => item.type === 'ElDialog')!
    await (dialog.props['before-close'] as () => Promise<void>)()
    expect(api.confirm).toHaveBeenCalledTimes(2)
    expect(closed).toHaveBeenCalledOnce()
    expect(api.updateCamera).not.toHaveBeenCalled()
  })
  it('edits a saved connection in the access container and returns without opening another dialog', async () => {
    const root = await mount(CreateDialog, {
      mode: 'stream',
      initialConnection: { sourceId: '1', sourceVersion: '4', method: 'RTSP' },
    })
    await click(root, '连接设置')
    await settle()
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
    expect(button(root, '解析视频地址')).toBeUndefined()
    await click(root, '关闭')
    await settle()
    expect(button(root, '解析视频地址')).toBeDefined()
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
  })
  it('retries unknown manual-save results with the original payload and releases an explicit rejection', async () => {
    api.createCameraDevice
      .mockRejectedValueOnce(new Error('network'))
      .mockRejectedValueOnce(
        new ApiRequestError('VALIDATION_ERROR', 'invalid host', { status: 400 }),
      )
      .mockResolvedValueOnce({ deviceId: '20', channelId: '10', version: '0' })
    const root = await mount(CreateDialog, { adding: true })
    await setField(root, '相机名称', '档案')
    await setField(root, '设备IP', 'bad-host')
    await click(root, '直接保存资料')
    await click(root, '继续上次保存')
    expect(api.createCameraDevice.mock.calls[1]).toEqual(api.createCameraDevice.mock.calls[0])
    await setField(root, '设备IP', '192.0.2.20')
    await click(root, '直接保存资料')
    expect(api.createCameraDevice.mock.calls[2]![0].clientRequestId).not.toBe(
      api.createCameraDevice.mock.calls[0]![0].clientRequestId,
    )
    expect(api.createCameraDevice.mock.calls[2]![0].firstChannel.connection.host).toBe('192.0.2.20')
  })
  it('edits an unbound manual connection with no network policy and preserves credential KEEP semantics', async () => {
    api.getSourceOptions.mockResolvedValue({
      ready: false,
      adapterTypes: [],
      credentialPurposes: ['DEVICE_HTTP'],
      networkPolicies: [],
    })
    api.getSource.mockResolvedValue({
      ...source,
      adapterType: null,
      connectionCategory: 'DEVICE',
      networkPolicyKey: null,
      rtspPort: null,
      endpointEditable: true,
      credentials: [{ purpose: 'DEVICE_HTTP', configured: true }],
      endpoints: [
        {
          ...source.endpoints[0],
          purpose: 'DEVICE_HTTP',
          scheme: 'http',
          port: 80,
          authMode: 'DRIVER_NEGOTIATED',
          credentialPurpose: 'DEVICE_HTTP',
        },
      ],
    })
    const root = await mount(SourceEditor, { sourceId: '1' })
    await setField(root, '连接名称', '手工连接新名称')
    await click(root, '保存配置')
    expect(api.updateSource).toHaveBeenCalledWith('1', { version: '4', name: '手工连接新名称' })
  })
  it.each([false, true])(
    'binds a catalog channel without profiles to a saved camera when mappingRequired=%s',
    async (mappingRequired) => {
      api.getAccessOptions.mockResolvedValue({
        ready: true,
        methods: ['AUTO', 'ONVIF'],
        adapters: [
          {
            type: 'ONVIF',
            label: 'ONVIF设备',
            category: 'DEVICE',
            inputKind: 'DEVICE_LOGIN',
            autoDetect: true,
            paged: false,
            discover: true,
            resolve: true,
            status: true,
          },
        ],
        networkPolicies: [{ key: 'approved', name: '批准网络' }],
        diagnostics: [],
      })
      api.getAccessJob.mockResolvedValue({
        ...accessJob,
        method: 'ONVIF',
        candidates: [{ candidateId: 'channel-a', name: '设备通道', mappingRequired, profiles: [] }],
      })
      const root = await mount(CreateDialog, {
        initialConnection: { sourceId: '1', sourceVersion: '4', method: 'AUTO' },
        targetCamera: {
          deviceId: '100',
          deviceVersion: '2',
          cameraId: '10',
          version: '3',
          name: '既有档案',
        },
      })
      await click(root, '读取设备信息')
      expect(text(root)).toContain(mappingRequired ? '通道映射待确认' : '暂无码流资料')
      expect(text(root)).toContain('已选 0 个')
      expect(button(root, '选择可导入通道')).toBeUndefined()
      const select = nodes(root).find(
        (item) => item.type === 'ElCheckbox' && text(item) === '设备通道',
      )!
      expect(select.props.disabled).toBe(false)
      ;(select.props['onUpdate:modelValue'] as (value: boolean) => void)(true)
      await nextTick()
      expect(
        nodes(root).filter((item) => item.type === 'ElFormItem' && item.props.label === '默认码流'),
      ).toHaveLength(0)
      await click(root, '查看导入影响')
      expect(api.previewImport).toHaveBeenCalledWith('900', {
        version: '2',
        targetDeviceId: '100',
        targetDeviceVersion: '2',
        targetChannelId: '10',
        targetChannelVersion: '3',
        selections: [{ candidateId: 'channel-a', profileIds: [] }],
      })
    },
  )
  it('continues an unconfirmed scan without exposing the network error or starting a second search', async () => {
    api.createScanJob.mockRejectedValueOnce(
      new ApiRequestError('REQUEST_TIMEOUT', 'socket timeout'),
    )
    api.getAccessJob.mockResolvedValueOnce({
      ...accessJob,
      kind: 'SCAN',
      status: 'SUCCEEDED',
      hosts: [],
      candidates: [],
    })
    const root = await mount(ScanPanel)
    await setScanAddress(root, '起始 IP', '192.0.2.0')
    await setScanAddress(root, '结束 IP', '192.0.2.1')
    await click(root, '开始搜索')
    expect(text(root)).toContain('暂时没收到搜索结果')
    expect(text(root)).not.toMatch(/socket timeout|未发现开放端口|等待响应超时/)
    await click(root, '继续上次搜索')
    expect(api.createScanJob.mock.calls[1]).toEqual(api.createScanJob.mock.calls[0])
    expect(text(root)).not.toContain('暂时没收到搜索结果')
    expect(text(root)).toContain('未发现开放端口')
  })
  it('serializes manual scan refresh and ignores its late response after cancellation', async () => {
    vi.useFakeTimers()
    const running = { ...accessJob, kind: 'SCAN', status: 'RUNNING', hosts: [], candidates: [] }
    api.getAccessJob.mockResolvedValue(running)
    api.cancelAccessJob
      .mockRejectedValueOnce(new Error('cancel response lost'))
      .mockResolvedValueOnce({ ...running, status: 'CANCELLED' })
    const root = await mount(ScanPanel)
    await setScanAddress(root, '起始 IP', '192.0.2.0')
    await setScanAddress(root, '结束 IP', '192.0.2.1')
    await click(root, '开始搜索')
    await click(root, '取消搜索')
    expect(button(root, '刷新搜索状态')).toBeDefined()
    let complete!: (value: typeof running) => void
    api.getAccessJob.mockReturnValueOnce(
      new Promise((resolve) => {
        complete = resolve
      }),
    )
    const read = click(root, '刷新搜索状态')
    await settle()
    expect(button(root, '刷新搜索状态').props.loading).toBe(true)
    await click(root, '刷新搜索状态')
    expect(api.getAccessJob).toHaveBeenCalledTimes(2)
    await click(root, '取消搜索')
    expect(button(root, '取消搜索')).toBeUndefined()
    complete(running)
    await read
    await vi.advanceTimersByTimeAsync(5000)
    expect(button(root, '取消搜索')).toBeUndefined()
    expect(api.getAccessJob).toHaveBeenCalledTimes(2)
  })
  it('returns from a scan candidate to the same results and imports one NVR with sixteen channels', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['AUTO'],
      adapters: [],
      networkPolicies: [
        { key: 'a', name: '一厂' },
        { key: 'b', name: '二厂' },
      ],
      diagnostics: [],
    })
    const scan = {
      ...accessJob,
      kind: 'SCAN',
      hosts: [
        {
          candidateId: 'h1',
          host: '192.0.2.1',
          openPorts: [443],
          identityConfidence: 'PORT_OPEN_ONLY',
        },
      ],
      scannedTargets: 2,
      totalTargets: 2,
      candidates: [],
    }
    const channels = Array.from({ length: 16 }, (_, i) => ({
      ...accessJob.candidates[0],
      candidateId: 'ch' + i,
      name: '通道' + i,
    }))
    api.getAccessJob
      .mockResolvedValueOnce(scan)
      .mockResolvedValue({ ...accessJob, method: 'DAHUA', candidates: channels })
    api.previewImport.mockResolvedValue({
      deviceCount: 1,
      selectedChannelCount: 16,
      unresolvedCount: 0,
      affectedUserCount: 0,
      confirmation: 'proof',
      groupPath: null,
    })
    const root = await mount(ScanPanel)
    expect(text(root)).not.toContain('接入网络')
    await setScanAddress(root, '起始 IP', '192.0.2.0')
    await setScanAddress(root, '结束 IP', '192.0.3.0')
    await click(root, '开始搜索')
    expect(api.createScanJob).not.toHaveBeenCalled()
    expect(text(root)).toContain('256')
    await setScanAddress(root, '结束 IP', '192.0.2.255')
    await click(root, '开始搜索')
    await click(root, '读取设备信息')
    await settle()
    expect(field(root, '设备IP').props.modelValue).toBe('192.0.2.1')
    expect(field(root, '管理端口', 'ElInputNumber').props.modelValue).toBe(443)
    await setField(root, '密码', 'temporary')
    await click(root, '返回搜索结果')
    await settle()
    await click(root, '读取设备信息')
    await settle()
    expect(field(root, '密码').props.modelValue).toBe('')
    await setField(root, '用户名', 'operator')
    await setField(root, '密码', 'fixture')
    await click(root, '连接并读取信息')
    expect(api.createScanJob).toHaveBeenCalledOnce()
    expect(api.createScanJob.mock.calls[0]![0]).toMatchObject({
      startAddress: '192.0.2.0',
      endAddress: '192.0.2.255',
    })
    expect(api.createScanJob.mock.calls[0]![0]).not.toHaveProperty('networkPolicyKey')
    expect(api.createAccessJob.mock.calls[0]![0].connection).not.toHaveProperty('networkPolicyKey')
    expect(api.createAccessJob.mock.calls[0]![0].connection).toMatchObject({
      method: 'AUTO',
      host: '192.0.2.1',
      port: 443,
      scheme: 'https',
      username: 'operator',
      password: 'fixture',
    })
    expect(api.importCandidates).not.toHaveBeenCalled()
    await click(root, '查看导入影响')
    expect(text(root)).toContain('确认导入 1 台相机')
    expect(text(root)).toContain('已选 16 路通道')
    expect(api.previewImport.mock.calls[0]![1].selections).toHaveLength(16)
    await click(root, '确认导入')
    expect(api.importCandidates).toHaveBeenCalledOnce()
    expect(api.createCameraDevice).not.toHaveBeenCalled()
  })
  it('submits a pasted subnet using the CIDR field alone', async () => {
    const root = await mount(ScanPanel)
    const cidrMode = nodes(root).find(
      (item) => item.type === 'button' && text(item).trim() === 'CIDR 网段',
    )!
    ;(cidrMode.props.onClick as () => void)()
    await nextTick()
    await setScanAddress(root, 'IPv4 网段', '192.0.2.0/24')
    const preset8000 = nodes(root).find(
      (item) => item.type === 'button' && text(item).trim() === '+ 8000',
    )!
    ;(preset8000.props.onClick as () => void)()
    await nextTick()
    await click(root, '开始搜索')
    const payload = api.createScanJob.mock.calls[0]![0]
    expect(payload).toMatchObject({ cidr: '192.0.2.0/24', ports: [80, 443, 8000] })
    expect(payload).not.toHaveProperty('startAddress')
    expect(payload).not.toHaveProperty('endAddress')
  })
  it('starts on device login and offers pull and push protocols in the same stream form', async () => {
    const protocols = ['CRTSP', 'GB28181', 'RTSP', 'HLS']
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['AUTO', ...protocols],
      adapters: protocols.map((type) => ({
        type,
        label: type,
        category: type === 'RTSP' ? 'RTSP' : 'STREAM',
        inputKind: 'STREAM_URL',
        resolve: true,
        discover: false,
      })),
      networkPolicies: [{ key: 'a', name: '厂区' }],
      diagnostics: [],
    })
    const root = await mount(CameraManage)
    await click(root, '添加相机')
    await settle()
    expect(field(root, '设备IP')).toBeDefined()
    const dialog = nodes(root).find((n) => n.type === 'ElDialog')!
    const select = async (label: string) => {
      await chooseAccessMethod(dialog, label)
      const dialogs = nodes(root).filter((n) => n.type === 'ElDialog')
      expect(dialogs).toHaveLength(1)
      expect(dialogs[0]).toBe(dialog)
      expect(accessMethod(dialog, label).props['aria-pressed']).toBe(true)
    }
    await select('网段搜索')
    expect(nodes(root).some((n) => n.props['aria-label'] === '起始 IP 第 1 段')).toBe(true)
    await select('从平台导入')
    await select('使用视频流地址')
    expect(field(root, 'RTSP 地址')).toBeDefined()
    expect(text(root)).not.toContain('读取主动接入配置')
    expect(text(root)).not.toContain('高级设置')
    await select('按 IP 添加')
    expect(button(root, '直接保存资料')).toBeDefined()
    expect(field(dialog, '设备IP')).toBeDefined()
    await select('使用视频流地址')
    expect(accessMethod(dialog, '登记主动接入设备')).toBeUndefined()
    const protocol = nodes(dialog).find((n) => n.props['aria-label'] === '视频流协议')!
    const method = nodes(protocol).find((n) => n.type === 'button' && text(n).trim() === 'CRTSP')!
    ;(method.props.onClick as () => void)()
    await settle()
    expect(button(root, '读取主动接入配置')).toBeDefined()
    expect(text(root)).not.toContain('登记地址无需推流令牌')
  })
  it('preserves successful scan registrations and retries only an uncertain row with its original request', async () => {
    api.getAccessJob.mockResolvedValue({
      ...accessJob,
      kind: 'SCAN',
      candidates: [],
      hosts: [
        {
          candidateId: 'h1',
          host: '192.0.2.1',
          openPorts: [80],
          identityConfidence: 'PORT_OPEN_ONLY',
        },
        {
          candidateId: 'h2',
          host: '192.0.2.2',
          openPorts: [80],
          identityConfidence: 'PORT_OPEN_ONLY',
        },
      ],
      scannedTargets: 2,
      totalTargets: 2,
    })
    api.createCameraDevice
      .mockResolvedValueOnce({ deviceId: '21', channelId: '11', version: '0' })
      .mockRejectedValueOnce(new Error('lost'))
      .mockResolvedValueOnce({ deviceId: '22', channelId: '12', version: '0' })
    const root = await mount(ScanPanel)
    await setScanAddress(root, '起始 IP', '192.0.2.0')
    await setScanAddress(root, '结束 IP', '192.0.2.1')
    await click(root, '开始搜索')
    expect(api.createCameraDevice).not.toHaveBeenCalled()
    expect(text(root)).toContain('2 个地址端口可达')
    expect(text(root)).toContain('待识别设备')
    await click(root, '批量添加设备')
    expect(text(root)).toContain('端口可达，未识别设备')
    const choices = nodes(root).filter((item) => item.type === 'ElCheckbox')
    choices.forEach((item) => (item.props['onUpdate:modelValue'] as (v: boolean) => void)(true))
    const names = nodes(root).filter(
      (item) => item.type === 'ElInput' && item.props.placeholder === '确认是相机后填写名称',
    )
    names.forEach((item, index) =>
      (item.props['onUpdate:modelValue'] as (v: string) => void)(`已确认相机${index + 1}`),
    )
    await nextTick()
    await click(root, '保存勾选的相机')
    expect(api.createCameraDevice).toHaveBeenCalledTimes(2)
    expect(text(root)).toContain('已保存，待归档')
    await click(root, '保存勾选的相机')
    expect(api.createCameraDevice).toHaveBeenCalledTimes(3)
    expect(api.createCameraDevice.mock.calls[2]).toEqual(api.createCameraDevice.mock.calls[1])
    expect(api.createCameraDevice.mock.calls[0]![0].firstChannel).not.toHaveProperty('profiles')
    expect(api.createAccessJob).not.toHaveBeenCalled()
  })
  it('uses stable saved platform identity after import and discards previous-page selections', async () => {
    const rootRegion = { indexCode: 'region-root', parentIndexCode: null, name: '厂区' }
    const childRegion = { indexCode: 'region-A', parentIndexCode: 'region-root', name: '平台区域A' }
    api.getPlatformRegions
      .mockResolvedValueOnce({ items: [rootRegion], total: 1, page: 1, size: 100 })
      .mockResolvedValueOnce({ items: [childRegion], total: 1, page: 1, size: 100 })
    api.createAccessJob
      .mockResolvedValueOnce({ jobId: '900' })
      .mockRejectedValueOnce(new Error('page response lost'))
      .mockResolvedValueOnce({ jobId: '902' })
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['HIK_PLATFORM'],
      adapters: [
        {
          type: 'HIK_PLATFORM',
          label: '已注册平台',
          category: 'PLATFORM',
          inputKind: 'PLATFORM_APPKEY',
          autoDetect: false,
          paged: true,
          discover: true,
          resolve: true,
          status: true,
        },
      ],
      networkPolicies: [{ key: 'approved', name: '批准网络' }],
      diagnostics: [],
    })
    api.getAccessJob
      .mockResolvedValueOnce({
        ...accessJob,
        method: 'HIK_PLATFORM',
        candidates: [{ candidateId: 'p1', name: '平台相机', mappingRequired: false, profiles: [] }],
        page: { pageNumber: 1, pageSize: 100, total: 101, hasMore: true },
      })
      .mockResolvedValueOnce({
        ...accessJob,
        jobId: '902',
        method: 'HIK_PLATFORM',
        candidates: [],
        page: { pageNumber: 2, pageSize: 100, total: 101, hasMore: false },
      })
    api.importCandidates.mockResolvedValueOnce({
      sourceId: '70',
      sourceVersion: '9',
      createdCount: 1,
      existingCount: 0,
      cameras: [
        { candidateId: 'p1', channelId: '71', deviceId: '100', version: '0', status: 'CREATED' },
      ],
    })
    const root = await mount(CreateDialog, { mode: 'platform' })
    expect(text(field(root, '平台地址'))).toBe('HTTPS')
    expect(text(root)).not.toContain('协议默认 HTTPS')
    await setField(root, '连接协议', 'http', 'ElSelect')
    expect(text(field(root, '平台地址'))).toBe('HTTP')
    await setField(root, '连接协议', 'https', 'ElSelect')
    await setField(root, '平台地址', 'platform.test')
    await setField(root, 'AppKey', 'test-key')
    await setField(root, 'AppSecret', 'test-secret')
    await click(root, '保存密钥并打开目录')
    const tree = nodes(root).find((item) => item.type === 'ElTree')!
    const load = tree.props.load as (
      node: unknown,
      resolve: unknown,
      reject: unknown,
    ) => Promise<void>
    const resolve = vi.fn()
    const reject = vi.fn()
    await load({ level: 0 }, resolve, reject)
    expect(resolve).toHaveBeenLastCalledWith([rootRegion])
    await load({ level: 1, data: rootRegion }, resolve, reject)
    expect(resolve).toHaveBeenLastCalledWith([childRegion])
    expect(reject).not.toHaveBeenCalled()
    expect(api.getPlatformRegions).toHaveBeenLastCalledWith({
      connection: { method: 'HIK_PLATFORM', sourceId: '70', sourceVersion: '9' },
      parentCode: rootRegion.indexCode,
      page: 1,
      size: 100,
    })
    expect(api.createAccessJob).not.toHaveBeenCalled()
    await (tree.props.onNodeClick as (data: unknown, node: unknown) => Promise<void>)(
      childRegion,
      {},
    )
    await settle()
    expect(api.createSource).toHaveBeenCalledOnce()
    expect(api.createSource).toHaveBeenCalledWith({
      clientRequestId: expect.any(String),
      name: '海康平台',
      adapterType: 'HIK_PLATFORM',
      connectionCategory: 'PLATFORM',
      enabled: true,
      credentials: [
        {
          purpose: 'PLATFORM_HTTP',
          username: { action: 'REPLACE', value: 'test-key' },
          password: { action: 'REPLACE', value: 'test-secret' },
        },
      ],
      endpoints: [
        {
          purpose: 'PLATFORM_HTTP',
          scheme: 'https',
          host: 'platform.test',
          port: 443,
          basePath: '/artemis',
          authMode: 'DRIVER_NEGOTIATED',
          credentialPurpose: 'PLATFORM_HTTP',
          tlsPolicy: 'SYSTEM_CA',
        },
      ],
    })
    expect(text(root)).not.toMatch(/选择仅对当前页生效|翻页会清空/)
    await click(root, '选择可导入通道')
    expect(text(root)).toContain('已选 1 个')
    expect(text(root).match(/翻页会清空已选的 1 项/g)).toHaveLength(1)
    await click(root, '清空选择')
    expect(text(root)).not.toContain('翻页会清空')
    await click(root, '选择可导入通道')
    await click(root, '查看导入影响')
    await click(root, '确认导入')
    expect(text(root)).not.toContain('翻页会清空')
    await click(root, '下一页')
    expect(button(root, '重新加载本页相机')).toBeDefined()
    await click(root, '重新加载本页相机')
    expect(api.createAccessJob.mock.calls[2]).toEqual(api.createAccessJob.mock.calls[1])
    expect(api.createAccessJob.mock.calls[1]![0].connection).toEqual({
      method: 'HIK_PLATFORM',
      sourceId: '70',
      sourceVersion: '9',
      pageNumber: 2,
      pageSize: 100,
      regionIndexCode: 'region-A',
      includeSubRegions: false,
    })
    expect(text(root)).toContain('已选 0 个')
    expect(api.createAccessJob.mock.calls[1]![0]).not.toHaveProperty('password')
  })
  it('opens the platform directory using a saved source selected in the import dialog', async () => {
    const platformSource = {
      ...source,
      sourceId: '70',
      version: '9',
      name: '海康平台',
      adapterType: 'HIK_PLATFORM',
      connectionCategory: 'PLATFORM',
      endpoints: [{ ...source.endpoints[0], purpose: 'PLATFORM_HTTP', scheme: 'https' }],
    }
    const legacySource = {
      ...platformSource,
      sourceId: '71',
      endpoints: platformSource.endpoints.map((endpoint) => ({ ...endpoint, scheme: 'http' })),
    }
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['HIK_PLATFORM'],
      adapters: [{ type: 'HIK_PLATFORM', category: 'PLATFORM', discover: true }],
      networkPolicies: [],
      diagnostics: [],
    })
    api.getSources.mockResolvedValue({
      items: [platformSource, legacySource],
      total: 2,
      page: 1,
      size: 100,
    })
    api.getSource.mockResolvedValue(platformSource)

    const root = await mount(CreateDialog, { mode: 'platform' })
    const fields = nodes(root).filter((item) => item.type === 'ElFormItem')
    expect(fields.findIndex((item) => item.props.label === '已有连接')).toBe(0)
    await click(root, '使用已保存连接')
    expect(api.getSources).toHaveBeenCalledWith(
      expect.objectContaining({ adapterType: 'HIK_PLATFORM' }),
    )
    await setField(root, '已保存连接', platformSource.sourceId, 'ElSelect')
    const selector = field(root, '已保存连接', 'ElSelect')
    expect(
      nodes(selector)
        .filter((item) => item.type === 'ElOption')
        .map((item) => item.props.label),
    ).toEqual(['海康平台 · HTTPS', '海康平台 · HTTP'])
    await (selector.props.onChange as (value: string) => Promise<void>)(platformSource.sourceId)
    await click(root, '打开平台目录')

    expect(api.getSource).toHaveBeenCalledWith(platformSource.sourceId)
    expect(api.createSource).not.toHaveBeenCalled()
    expect(nodes(root).find((item) => item.type === 'ElTree')?.props['empty-text']).toBe(
      '正在读取区域…',
    )
  })
  it('retries the same platform source command when its creation response is uncertain', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['HIK_PLATFORM'],
      adapters: [
        {
          type: 'HIK_PLATFORM',
          label: '海康平台',
          category: 'PLATFORM',
          inputKind: 'PLATFORM_APPKEY',
          autoDetect: false,
          paged: true,
          discover: true,
          resolve: true,
          status: true,
        },
      ],
      networkPolicies: [],
      diagnostics: [],
    })
    api.createSource.mockRejectedValueOnce(new Error('source response lost'))
    const root = await mount(CreateDialog, { mode: 'platform' })
    await setField(root, '平台地址', 'platform.test')
    await setField(root, '连接名称', '  厂区平台  ')
    await setField(root, 'AppKey', 'test-key')
    await setField(root, 'AppSecret', 'test-secret')
    await click(root, '保存密钥并打开目录')
    expect(api.createSource).toHaveBeenCalledOnce()
    expect(api.createSource.mock.calls[0]![0].name).toBe('厂区平台')
    expect(api.createAccessJob).not.toHaveBeenCalled()
    expect(text(root)).toContain('暂时无法确认连接是否已保存')
    await click(root, '继续上次操作')
    expect(api.createSource).toHaveBeenCalledTimes(2)
    expect(api.createSource.mock.calls[1]).toEqual(api.createSource.mock.calls[0])
    expect(nodes(root).find((item) => item.type === 'ElTree')?.props['empty-text']).toBe(
      '正在读取区域…',
    )
    expect(text(root)).not.toContain('test-secret')
  })
  it('loads device details only from the row action and switches channels without nesting tables', async () => {
    api.getChannelsForDevice.mockResolvedValue({
      items: [
        { ...camera, channelId: camera.cameraId },
        { ...camera, channelId: '11', name: '通道二' },
      ],
      total: 2,
      page: 1,
      size: 20,
    })
    const root = await mount(CameraManage)
    expect(api.getCameraDevices).toHaveBeenCalledOnce()
    expect(api.getCameras).not.toHaveBeenCalled()
    expect(api.getChannelsForDevice).not.toHaveBeenCalled()
    expect(nodes(root).filter((item) => item.type === 'ElTable')).toHaveLength(1)
    await click(root, '详情')
    await settle()
    expect(api.getChannelsForDevice).toHaveBeenCalledWith(
      '100',
      expect.objectContaining({ page: 1, size: 20 }),
    )
    expect(
      nodes(root).filter(
        (item) => item.type === 'ElTable' && item.props['row-key'] === 'deviceId',
      )[0]?.props.data,
    ).toHaveLength(1)
    expect(text(root)).toContain('通道二')
    expect(nodes(root).filter((item) => item.type === 'ElTable')).toHaveLength(1)
    api.getCamera.mockResolvedValueOnce({
      ...camera,
      cameraId: '11',
      profiles: [{ ...profile, label: '通道二码流' }],
    })
    await click(root, '通道二')
    await settle()
    expect(api.getCamera).toHaveBeenLastCalledWith('11')
    expect(text(root)).toContain('通道二码流')
    await click(root, '编辑通道')
    await settle()
    expect(nodes(root).filter((item) => item.type === 'ElDrawer')).toHaveLength(0)
    expect(nodes(root).filter((item) => item.type === 'ElDialog')).toHaveLength(1)
    await click(root, '关闭')
    await settle()
    expect(nodes(root).filter((item) => item.type === 'ElDrawer')).toHaveLength(1)
  })
  it('keeps the latest channel selection when an earlier detail response arrives late', async () => {
    api.getChannelsForDevice.mockResolvedValue({
      items: [
        { ...camera, channelId: camera.cameraId },
        { ...camera, channelId: '11', name: '通道二' },
      ],
      total: 2,
      page: 1,
      size: 20,
    })
    const root = await mount(DeviceDetailPanel, { device, canManage: true })
    let finish!: (value: unknown) => void
    api.getCamera.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        }),
    )
    const selecting = (button(root, '通道二').props.onClick as () => Promise<void>)()
    await nextTick()
    api.getCamera.mockResolvedValueOnce({
      ...camera,
      profiles: [{ ...profile, label: '当前通道码流' }],
    })
    await click(root, camera.name)
    finish({ ...camera, cameraId: '11', profiles: [{ ...profile, label: '迟到的另一个通道' }] })
    await selecting
    await settle()
    expect(text(root)).toContain('当前通道码流')
    expect(text(root)).not.toContain('迟到的另一个通道')
  })
  it('returns to the remaining channel page after deleting the last item on page two', async () => {
    api.getChannelsForDevice.mockResolvedValue({
      items: [{ ...camera, channelId: camera.cameraId }],
      total: 21,
      page: 1,
      size: 20,
    })
    const root = await mount(DeviceDetailPanel, { device, canManage: true })
    const pager = nodes(root).find((item) => item.type === 'ElPagination')!
    ;(pager.props['onUpdate:currentPage'] as (value: number) => void)(2)
    ;(pager.props.onChange as (page: number, size: number) => void)(2, 20)
    await settle()
    api.getChannelsForDevice
      .mockResolvedValueOnce({ items: [], total: 20, page: 2, size: 20 })
      .mockResolvedValueOnce({
        items: [{ ...camera, channelId: camera.cameraId, name: '剩余通道' }],
        total: 20,
        page: 1,
        size: 20,
      })
    await click(root, '删除通道')
    expect(api.getChannelsForDevice).toHaveBeenLastCalledWith(
      '100',
      expect.objectContaining({ page: 1 }),
    )
    expect(text(root)).toContain('剩余通道')
  })
  it('uses one platform selector and blocks unimplemented DSS and ICC presets', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: true,
      methods: ['HIK_PLATFORM'],
      adapters: [
        {
          type: 'HIK_PLATFORM',
          label: '海康 ISC / Artemis',
          category: 'PLATFORM',
          inputKind: 'PLATFORM_APPKEY',
          autoDetect: false,
          paged: true,
          discover: true,
          resolve: true,
          status: true,
        },
      ],
      platformPresets: [
        {
          type: 'HIK_PLATFORM',
          label: '海康 ISC / Artemis',
          apiFamily: '资源 API v2',
          available: true,
          status: '可读取目录',
        },
        {
          type: 'DAHUA_DSS',
          label: '大华 DSS',
          apiFamily: '版本待确定',
          available: false,
          status: '预设，尚未适配',
        },
        {
          type: 'DAHUA_ICC',
          label: '大华 ICC',
          apiFamily: '版本待确定',
          available: false,
          status: '预设，尚未适配',
        },
      ],
      networkPolicies: [],
      diagnostics: [],
    })
    const root = await mount(CreateDialog, { mode: 'platform' })
    const selector = nodes(root).find(
      (item) => item.type === 'ElSelect' && item.props.id === 'camera-platform-product',
    )!
    expect(
      nodes(selector)
        .filter((item) => item.type === 'ElOption')
        .map((item) => item.props.value),
    ).toEqual(['HIK_PLATFORM'])
    await (selector.props.onChange as (value: string) => void)('DAHUA_ICC')
    await settle()
    expect(text(root)).not.toContain('大华 ICC')
    expect(button(root, '保存密钥并打开目录').props.disabled).toBe(true)
    expect(
      nodes(root).some(
        (item) => item.type === 'ElInput' && item.props.autocomplete === 'new-password',
      ),
    ).toBe(false)
    await click(root, '保存密钥并打开目录')
    expect(api.createAccessJob).not.toHaveBeenCalled()
    expect(api.createSource).not.toHaveBeenCalled()
  })
  it('shows inferred roles without turning a label edit into a manual role override', async () => {
    api.getCamera.mockResolvedValue({
      ...camera,
      profiles: [
        {
          ...profile,
          usageHint: 'UNKNOWN',
          classification: { usageHint: 'MAIN', origin: 'NAME_RULE', rule: 'ONVIF_STREAM_NAME_V1' },
        },
      ],
    })
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: '20' })
    expect(text(root)).toContain('自动识别为主码流')
    expect(field(root, '用途', 'ElSelect').props.modelValue).toBe('MAIN')
    await setField(root, '码流标签', '业务名称')
    await click(root, '保存')
    expect(api.updateProfile.mock.calls[0]![2]).not.toHaveProperty('usageHint')
  })
  it('saves an explicit usage correction after prefilling an inferred role', async () => {
    api.getCamera.mockResolvedValue({
      ...camera,
      profiles: [
        {
          ...profile,
          usageHint: 'UNKNOWN',
          classification: { usageHint: 'MAIN', origin: 'NAME_RULE' },
        },
      ],
    })
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: '20' })
    await setField(root, '用途', 'SUB', 'ElSelect')
    await click(root, '保存')
    expect(api.updateProfile).toHaveBeenCalledWith('10', '20', { version: '2', usageHint: 'SUB' })
  })
  it('edits the device name with its own version while preserving channels and the shared source', async () => {
    const saved = vi.fn()
    const root = await mount(DeviceEditor, { device, onSaved: saved })
    expect(field(root, '相机名称').props.modelValue).toBe('设备一')
    expect(field(root, '备注').props.modelValue).toBe('北门')
    await setField(root, '相机名称', '入口相机')
    await click(root, '保存')
    expect(api.updateCameraDevice).toHaveBeenCalledExactlyOnceWith('100', {
      version: '4',
      localName: '入口相机',
    })
    expect(api.updateCamera).not.toHaveBeenCalled()
    expect(api.updateSource).not.toHaveBeenCalled()
    expect(saved).toHaveBeenCalledWith('入口相机')
  })
  it('opens the device source directly from edit and saves a custom brand without changing its protocol', async () => {
    api.getSource.mockResolvedValue({
      ...source,
      connectionCategory: 'DEVICE',
      adapterType: 'ONVIF',
      vendorHint: null,
      endpointEditable: false,
    })
    const root = await mount(DeviceEditor, { device })
    await deviceTab(root, 'connection')
    expect(api.getCameraDevice).toHaveBeenCalledWith('100')
    expect(api.getSource).toHaveBeenCalledWith('1')
    expect(field(root, '品牌', 'ElSelect').props).toMatchObject({
      filterable: '',
      'allow-create': '',
    })
    expect(field(root, '连接主机').props.disabled).toBe(true)
    await setField(root, '品牌', '自定义品牌', 'ElSelect')
    await click(root, '保存配置')
    expect(api.updateSource).toHaveBeenCalledExactlyOnceWith('1', {
      version: '4',
      vendorHint: '自定义品牌',
    })
    expect(api.updateCameraDevice).not.toHaveBeenCalled()
    expect(api.updateCamera).not.toHaveBeenCalled()
  })
  it('opens a standalone camera connection by its source ID and protects unsaved basic changes', async () => {
    const root = await mount(DeviceEditor, {
      device,
    })
    await setField(root, '相机名称', '未保存的新名称')
    api.confirm.mockRejectedValueOnce('cancel')
    await deviceTab(root, 'connection')
    expect(api.getSource).not.toHaveBeenCalled()
    expect(field(root, '相机名称').props.modelValue).toBe('未保存的新名称')
    api.confirm.mockResolvedValueOnce('confirm')
    await deviceTab(root, 'connection')
    await settle()
    expect(api.getSource).toHaveBeenCalledExactlyOnceWith('1')
    expect(api.updateCamera).not.toHaveBeenCalled()
    await deviceTab(root, 'basic')
    expect(field(root, '相机名称').props.modelValue).toBe(device.name)
  })
  it('replaces only an explicitly selected password and retains the saved account and endpoint', async () => {
    api.getSource.mockResolvedValue({
      ...source,
      adapterType: 'ONVIF',
      connectionCategory: 'DEVICE',
      endpointEditable: false,
      credentials: [{ purpose: 'ONVIF', configured: true, usernameMasked: 'a***' }],
      endpoints: [
        {
          ...source.endpoints[0],
          purpose: 'ONVIF',
          authMode: 'DRIVER_NEGOTIATED',
          credentialPurpose: 'ONVIF',
        },
      ],
    })
    const root = await mount(SourceEditor, { sourceId: '1' })
    expect(field(root, '设备账号').props.modelValue).toBe('')
    expect(field(root, '设备密码').props.modelValue).toBe('')
    await setField(root, '设备密码', ' example-password ')
    await click(root, '保存配置')
    expect(api.updateSource).toHaveBeenCalledExactlyOnceWith('1', {
      version: '4',
      credentialsUpsert: [
        {
          purpose: 'ONVIF',
          username: { action: 'KEEP' },
          password: { action: 'REPLACE', value: ' example-password ' },
        },
      ],
    })
  })
  it('keeps an unsaved connection open on cancel and retains the draft after a version conflict', async () => {
    const closed = vi.fn()
    const root = await mount(SourceEditor, { sourceId: '1', onClose: closed })
    await setField(root, '品牌', '本地品牌', 'ElSelect')
    api.confirm.mockRejectedValueOnce('cancel')
    await click(root, '关闭')
    expect(closed).not.toHaveBeenCalled()
    api.updateSource.mockRejectedValueOnce(new ApiRequestError('VERSION_CONFLICT', '配置已被修改'))
    await click(root, '保存配置')
    expect(text(root)).toContain('资料已更新，请刷新后核对最新内容。')
    expect(field(root, '品牌', 'ElSelect').props.modelValue).toBe('本地品牌')
    expect(closed).not.toHaveBeenCalled()
  })
  it('keeps device edits on their own record and protects unsaved changes', async () => {
    const closed = vi.fn()
    const root = await mount(DeviceEditor, {
      device,
      onClose: closed,
    })
    await setField(root, '相机名称', '独立相机')
    api.confirm.mockRejectedValueOnce('cancel')
    await click(root, '取消')
    expect(closed).not.toHaveBeenCalled()
    await click(root, '保存')
    expect(api.updateCamera).not.toHaveBeenCalled()
    expect(api.updateCameraDevice).toHaveBeenCalledWith(
      '100',
      expect.objectContaining({ localName: '独立相机' }),
    )
  })
  it('blocks moving when current device placements cannot be read', async () => {
    api.getDevicePlacements.mockRejectedValue(new ApiRequestError('NETWORK_ERROR', '读取归属失败'))
    const root = await mount(DeviceMoveDialog, { deviceId: '100', name: device.name })
    expect(button(root, '下一步：确认影响').props.disabled).toBe(true)
    expect(nodes(root).some((n) => n.type === 'ElTreeSelect')).toBe(false)
    expect(api.previewDeviceMove).not.toHaveBeenCalled()
  })
  it('shows visible channel counts and the source brand by default', async () => {
    api.getCameraDevices.mockResolvedValue({
      items: [{ ...device, sourceType: 'HIKVISION', sourceDisplayName: '不应展示的来源名称' }],
      total: 1,
    })
    const root = await mount(CameraManage)
    const labels = nodes(root)
      .filter((node) => node.type === 'ElTableColumn')
      .map((node) => node.props.label)
    expect(labels).toContain('品牌')
    expect(labels).toContain('可见通道')
    expect(labels).toContain('连接状态')
    expect(labels).not.toContain('所属分组')
    expect(labels).toContain('接入地址')
    expect(labels).not.toContain('端口')
    expect(labels).not.toContain('配置状态')
    expect(labels).not.toContain('通道状态')
    expect(text(root)).toContain('未检测')
    expect(text(root)).not.toContain('2 启用')
    expect(text(root)).toContain('海康')
    expect(text(root)).not.toContain('不应展示的来源名称')
    expect(text(root)).not.toContain('海康设备')
  })
  it('shows addresses on management cards and detail without reading each row separately', async () => {
    const accessAddress = { kind: 'DEVICE', host: '10.0.2.8', port: 80 }
    api.getCameraDevices.mockResolvedValue({ items: [{ ...device, accessAddress }], total: 1 })
    api.getCamera.mockResolvedValue({ ...camera, accessAddress })
    const root = await mount(CameraManage)
    expect(text(root)).toContain('10.0.2.8:80')
    expect(api.getCamera).not.toHaveBeenCalled()
    await click(root, '详情')
    await settle()
    expect(text(root)).toContain('IP / 主机')
    expect(text(root)).toContain('10.0.2.8:80')
  })
  it('identifies a platform address instead of claiming a physical camera IP', async () => {
    api.getCameraDevices.mockResolvedValue({
      items: [{ ...device, accessAddress: { kind: 'PLATFORM', host: 'isc.example', port: 443 } }],
      total: 1,
    })
    const root = await mount(CameraManage)
    expect(text(root)).toContain('平台地址')
    expect(text(root)).toContain('isc.example:443')
  })
  it('opens state in the same device drawer rather than navigating away', async () => {
    api.getCameraDevices.mockResolvedValue({
      items: [
        {
          ...device,
          statusSummary: {
            state: 'FAILED',
            checkedAt: new Date().toISOString(),
            reachableCount: 0,
            failedCount: 1,
            unknownCount: 0,
          },
        },
      ],
      total: 1,
    })
    const root = await mount(CameraManage)
    await click(root, '上次连接异常')
    await settle()
    expect(text(root)).toContain('IP / 主机')
    expect(api.getChannelsForDevice).toHaveBeenCalledWith(device.deviceId, { page: 1, size: 20 })
    expect(text(root)).not.toContain('查看状态')
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('creates patrol only on explicit action and retries an uncertain request with the same key', async () => {
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '入口', reasonCode: null }],
      limitExceeded: false,
    })
    api.getStatusPlans.mockResolvedValue([])
    api.createStatusPlan.mockRejectedValueOnce(new Error('lost')).mockResolvedValue({ planId: '1' })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await choosePatrolPage(root)
    expect(api.createStatusPlan).not.toHaveBeenCalled()
    await click(root, '提交任务')
    expect(text(root)).toContain('暂时无法确认巡检任务是否创建成功')
    expect(button(root, '上一步').props.disabled).toBe(true)
    await click(root, '继续上次提交')
    expect(api.createStatusPlan.mock.calls[1]).toEqual(api.createStatusPlan.mock.calls[0])
    expect(api.createStatusPlan.mock.calls[0]![0]).toMatchObject({
      deviceIds: ['100'],
      intervalMinutes: 60,
      durationHours: 24,
    })
  })
  it('creates a sequential video plan only after completing the dialog steps', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '入口', reasonCode: null }],
      limitExceeded: false,
    })
    api.createStatusPlan.mockResolvedValue({ planId: '1' })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await click(root, '下一步')
    expect(field(root, '检查方式', 'ElSelect')).toBeDefined()
    expect(text(root)).not.toContain('检测间隔')
    await setField(root, '检查方式', 'PARALLEL', 'ElSelect')
    expect(text(root)).not.toMatch(/选择逐台检查或同时检查多台设备|检查视频时，每次检查 1 台/)
    await setField(root, '同时检查数量', 2, 'ElSelect')
    await click(root, '下一步')
    await setField(root, '连接成功后检查视频', true, 'ElSwitch')
    expect(api.createStatusPlan).not.toHaveBeenCalled()
    expect(text(root)).not.toContain('每台相机检测一路视频')
    await click(root, '上一步')
    expect(field(root, '同时检查数量', 'ElSelect').props.disabled).toBe(true)
    expect(text(root)).toContain('检查视频时，每次检查 1 台')
    await click(root, '下一步')
    await click(root, '下一步')
    expect(field(root, '检测间隔', 'ElSelect')).toBeDefined()
    await click(root, '提交任务')
    expect(api.createStatusPlan).toHaveBeenCalledWith(
      expect.objectContaining({
        layer: 'CONTROL',
        checkVideo: true,
        parallelism: 1,
        intervalMinutes: 60,
      }),
    )
  })
  it('keeps camera selections across group pages and back navigation without creating a task', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.getPatrolDevices
      .mockResolvedValueOnce({
        items: Array.from({ length: 50 }, (_, index) => ({
          ...device,
          deviceId: String(100 + index),
          groupIds: [],
          name: `设备${index + 1}`,
        })),
        total: 51,
      })
      .mockResolvedValue({ items: [{ ...device, deviceId: '200', name: '设备二' }], total: 51 })
    api.inspectPlanTargets.mockResolvedValue({
      targets: [
        { deviceId: '100', name: '设备一', reasonCode: null },
        { deviceId: '200', name: '设备二', reasonCode: null },
      ],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: [] })
    await expandPatrolGroup(root)
    await patrolCheck(root, '选择 设备1', true)
    await click(root, '加载更多（50 / 51）')
    await settle()
    expect(api.getPatrolDevices).toHaveBeenLastCalledWith(
      expect.objectContaining({
        page: 2,
        size: 50,
        groupId: '3',
      }),
      expect.any(AbortSignal),
    )
    await patrolCheck(root, '选择 设备二', true)
    expect(text(root)).toContain('已选 2 台')
    await click(root, '下一步')
    expect(api.inspectPlanTargets).toHaveBeenCalledWith({
      scope: 'PAGE',
      deviceIds: ['100', '200'],
    })
    expect(field(root, '检查方式', 'ElSelect')).toBeDefined()
    expect(text(root)).not.toContain('检测间隔')
    await click(root, '上一步')
    expect(text(root)).toContain('已选 2 台')
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('ignores a late camera search response and prevents changes when the picker is locked', async () => {
    vi.useFakeTimers()
    let finish!: (value: unknown) => void
    api.getPatrolDevices
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finish = resolve
        }),
      )
      .mockResolvedValue({ items: [{ ...device, name: '新查询' }], total: 1 })
    const update = vi.fn()
    const state = reactive({ disabled: false })
    const root = await mount(
      defineComponent({
        setup: () => () =>
          h(PlanCameraPicker, {
            modelValue: [],
            disabled: state.disabled,
            'onUpdate:modelValue': update,
          }),
      }),
    )
    const search = () => nodes(root).find((item) => item.props['aria-label'] === '搜索巡检相机')!
    ;(search().props['onUpdate:modelValue'] as (value: string) => void)('旧')
    await settle()
    await vi.advanceTimersByTimeAsync(200)
    ;(search().props['onUpdate:modelValue'] as (value: string) => void)('新')
    await settle()
    await vi.advanceTimersByTimeAsync(200)
    finish({ items: [{ ...device, name: '旧查询' }], total: 1 })
    await settle()
    expect(text(root)).toContain('新查询')
    expect(text(root)).not.toContain('旧查询')
    expect(api.getPatrolDevices).toHaveBeenLastCalledWith(
      {
        page: 1,
        size: 20,
        name: '新',
      },
      expect.any(AbortSignal),
    )
    state.disabled = true
    await settle()
    expect(search().props.disabled).toBe(true)
    await patrolCheck(root, '选择 新查询', true)
    expect(update).not.toHaveBeenCalled()
  })
  it('blocks a patrol period shorter than its interval after step navigation', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '设备', reasonCode: null }],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await choosePatrolPage(root)
    await setField(root, '检测间隔', 1440, 'ElSelect')
    await setField(root, '持续时间', 1, 'ElSelect')
    expect(button(root, '提交任务').props.disabled).toBe(true)
    await click(root, '提交任务')
    expect(api.createStatusPlan).not.toHaveBeenCalled()
    expect(text(root)).toContain('持续时间不能小于检测间隔')
  })
  it('keeps the compact patrol dialog free of redundant notes without enabling an empty task', async () => {
    api.getStatusPlans.mockResolvedValue([])
    const root = await mount(PlanDialog, { deviceIds: [] })
    expect(nodes(root).find((item) => item.type === 'ElDialog')?.props.width).toBe('1180px')
    expect(text(root)).not.toContain('每台检查一路代表通道')
    expect(text(root)).not.toContain('当前范围没有可检测目标')
    expect(text(root)).not.toContain('当前检查 RTSP 连接')
    expect(button(root, '下一步').props.disabled).toBe(true)
    expect(button(root, '取消')).toBeDefined()
  })
  it('requires a nonblank session task name and only shows close in the tasks footer', async () => {
    api.getStatusPlans.mockResolvedValue([])
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    expect(field(root, '任务名称').props.modelValue).toMatch(/^巡检任务_\d{8}$/)
    await setField(root, '任务名称', '   ')
    expect(button(root, '下一步').props.disabled).toBe(true)
    await click(root, '下一步')
    expect(api.inspectPlanTargets).toHaveBeenCalledOnce() // Initial selection metadata only.
    expect(api.createStatusPlan).not.toHaveBeenCalled()
    await patrolTab(root, 'tasks')
    const footer = nodes(root).find((item) => item.props.class === 'patrol-footer')!
    const footerButtons = nodes(footer).filter((item) => item.type === 'ElButton')
    expect(footerButtons).toHaveLength(1)
    expect(text(footerButtons[0]!)).toBe('关闭')
  })
  it('shows zero selected cameras after an empty group preview and prevents task submission', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({ targets: [], limitExceeded: false })
    const root = await mount(PlanDialog, { deviceIds: [] })
    await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
    expect(api.inspectPlanTargets).toHaveBeenCalledWith({ scope: 'GROUPS', groupIds: ['3'] })
    const footer = nodes(root).find((item) => item.props.class === 'patrol-footer')!
    expect(text(footer)).toContain('已选择 0 台相机设备')
    expect(text(footer)).not.toContain('待核对设备数')
    await click(root, '下一步')
    expect(
      nodes(root).some((item) => item.type === 'ElFormItem' && item.props.label === '检查方式'),
    ).toBe(false)
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('clears a selected child group when its checkbox is toggled off again', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.getGroupTree.mockResolvedValue([
      { groupId: '3', name: '视频组', parentId: null, sortOrder: 0, version: '0' },
      { groupId: '4', name: '子分组', parentId: '3', sortOrder: 0, version: '0' },
    ])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '设备一', reasonCode: null, groupIds: ['4'] }],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: [] })
    await expandPatrolGroup(root, '3')
    const label = '选择 子分组 分组及子分组全部相机'
    await patrolCheck(root, label, true)
    expect(text(root)).toContain('已选 1 台')
    await patrolCheck(root, label, false)
    expect(text(root)).toContain('已选 0 台')
    expect(
      nodes(root).find((item) => item.type === 'ElCheckbox' && item.props['aria-label'] === label)
        ?.props['model-value'],
    ).toBe(false)
  })
  it.each(['clear', 'camera'])(
    'discards a late group expansion after %s replaces the selection',
    async (action) => {
      let finish!: (value: unknown) => void
      api.getStatusPlans.mockResolvedValue([])
      api.inspectPlanTargets.mockImplementation(async (query) => ({
        targets: (query.deviceIds ?? []).map((deviceId: string) => ({
          deviceId,
          name: deviceId,
          reasonCode: null,
        })),
        limitExceeded: false,
      }))
      api.getPatrolDevices.mockResolvedValue({
        items: [device, { ...device, deviceId: '200', name: '设备二' }],
        total: 2,
      })
      const root = await mount(PlanDialog, { deviceIds: ['100'] })
      await expandPatrolGroup(root)
      api.inspectPlanTargets.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finish = resolve
          }),
      )
      await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
      if (action === 'clear') await click(root, '清空')
      else await patrolCheck(root, '选择 设备二', true)
      const expected = action === 'clear' ? 0 : 2
      expect(text(root)).toContain(`已选 ${expected} 台`)
      finish({
        targets: [{ deviceId: '999', name: '旧解析设备', reasonCode: null }],
        limitExceeded: false,
      })
      await settle()
      expect(text(root)).toContain(`已选 ${expected} 台`)
      if (action === 'clear') expect(button(root, '下一步').props.disabled).toBe(true)
      else {
        await click(root, '下一步')
        expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({
          scope: 'PAGE',
          deviceIds: ['100', '200'],
        })
      }
    },
  )
  it('keeps next-step navigation available during a background preview and ignores its late result', async () => {
    let finish!: (value: unknown) => void
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        }),
    )
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    expect(button(root, '下一步').props.disabled).toBe(false)
    expect(button(root, '下一步').props.loading).toBe(false)
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '当前设备', reasonCode: null }],
      limitExceeded: false,
    })
    await click(root, '下一步')
    expect(field(root, '检查方式', 'ElSelect')).toBeDefined()
    finish({
      targets: [{ deviceId: '999', name: '旧设备', reasonCode: 'TARGET_UNAVAILABLE' }],
      limitExceeded: false,
    })
    await settle()
    expect(text(root)).not.toContain('旧设备')
    expect(text(root)).toContain('1 台可检测')
  })
  it('submits the trimmed task name and renders the persisted plan name', async () => {
    const plan = {
      planId: '18',
      name: '夜间厂区巡检',
      state: 'ACTIVE',
      targetCount: 1,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      layer: 'CONTROL',
      dispatchMode: 'POLLING',
      parallelism: 1,
      version: '1',
    }
    api.getStatusPlans.mockResolvedValueOnce([]).mockResolvedValue([plan])
    api.createStatusPlan.mockResolvedValue(plan)
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '设备一', reasonCode: null }],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await setField(root, '任务名称', ' 夜间厂区巡检 ')
    await choosePatrolPage(root)
    await click(root, '提交任务')
    expect(text(root)).toContain('夜间厂区巡检')
    expect(api.createStatusPlan.mock.calls[0]![0]).toMatchObject({ name: '夜间厂区巡检' })
  })
  it('shows address and online status in the tree and allows deselecting or clearing cameras', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.getPatrolDevices.mockResolvedValue({
      items: [
        {
          ...device,
          accessAddress: { kind: 'DEVICE', host: '192.0.2.11', port: 80 },
          statusSummary: { state: 'ACCESSIBLE' },
        },
        { ...device, deviceId: '200', name: '设备二' },
      ],
      total: 2,
    })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await expandPatrolGroup(root)
    expect(text(root)).toContain('设备一192.0.2.11:80上次连接正常')
    await patrolCheck(root, '选择 设备二', true)
    expect(text(root)).toContain('已选 2 台')
    await patrolCheck(root, '选择 设备一', false)
    expect(text(root)).toContain('已选 1 台')
    await click(root, '清空')
    expect(button(root, '下一步').props.disabled).toBe(true)
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('switches a group preview to explicit camera selection when removing a target', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [
        { deviceId: '100', name: '设备一', reasonCode: null },
        { deviceId: '200', name: '设备二', reasonCode: null },
      ],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: [] })
    api.getPatrolDevices.mockResolvedValue({
      items: [device, { ...device, deviceId: '200', name: '设备二' }],
      total: 2,
    })
    await expandPatrolGroup(root)
    await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
    await patrolCheck(root, '选择 设备二', false)
    await click(root, '下一步')
    expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({ scope: 'PAGE', deviceIds: ['100'] })
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('waits for the complete group scope before removing a single device', async () => {
    let deliver!: (value: unknown) => void
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockImplementationOnce(
      () => new Promise((resolve) => (deliver = resolve)),
    )
    const root = await mount(PlanDialog, { deviceIds: [] })
    api.getPatrolDevices.mockResolvedValue({
      items: [device, { ...device, deviceId: '200', name: '设备二' }],
      total: 3,
    })
    await expandPatrolGroup(root)
    await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
    expect(text(root)).toContain('待核对设备数')
    await patrolCheck(root, '选择 设备二', false)
    expect(api.inspectPlanTargets).toHaveBeenCalledOnce()

    const retained = [
      { deviceId: '100', name: '设备一', reasonCode: null },
      { deviceId: '300', name: '尚未加载的设备', reasonCode: null },
    ]
    api.inspectPlanTargets.mockResolvedValue({ targets: retained, limitExceeded: false })
    deliver({
      targets: [...retained, { deviceId: '200', name: '设备二', reasonCode: null }],
      limitExceeded: false,
    })
    await settle()
    expect(text(root)).toContain('已选 3 台')
    await patrolCheck(root, '选择 设备二', false)
    expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({
      scope: 'PAGE',
      deviceIds: ['100', '300'],
    })
  })
  it('merges a whole group including unloaded cameras into an existing manual selection without duplicates', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [
        { deviceId: '100', name: '设备一', reasonCode: null },
        { deviceId: '200', name: '未加载设备', reasonCode: null },
      ],
      limitExceeded: false,
    })
    api.createStatusPlan.mockResolvedValue({ planId: '28' })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
    expect(api.inspectPlanTargets).toHaveBeenCalledWith({ scope: 'GROUPS', groupIds: ['3'] })
    expect(api.getPatrolDevices).not.toHaveBeenCalled()
    expect(text(root)).toContain('已选 2 台')
    await choosePatrolPage(root)
    expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({
      scope: 'PAGE',
      deviceIds: ['100', '200'],
    })
    await click(root, '提交任务')
    const request = api.createStatusPlan.mock.calls[0]![0]
    expect(request.deviceIds).toEqual(['100', '200'])
    expect(request).not.toHaveProperty('groupIds')
  })
  it.each(['failed', 'oversized'])(
    'preserves prior camera selections when a mixed group preview is %s',
    async (outcome) => {
      api.getStatusPlans.mockResolvedValue([])
      api.inspectPlanTargets.mockResolvedValueOnce({
        targets: [{ deviceId: '100', name: '设备一', reasonCode: null }],
        limitExceeded: false,
      })
      if (outcome === 'failed') api.inspectPlanTargets.mockRejectedValueOnce(new Error('读取失败'))
      else api.inspectPlanTargets.mockResolvedValueOnce({ targets: [], limitExceeded: true })
      const root = await mount(PlanDialog, { deviceIds: ['100'] })
      await patrolCheck(root, '选择 视频组 分组及子分组全部相机', true)
      expect(text(root)).toContain('已选 1 台')
      expect(api.createStatusPlan).not.toHaveBeenCalled()
      api.inspectPlanTargets.mockResolvedValue({
        targets: [{ deviceId: '100', name: '设备一', reasonCode: null }],
        limitExceeded: false,
      })
      await click(root, '下一步')
      expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({
        scope: 'PAGE',
        deviceIds: ['100'],
      })
      await click(root, '上一步')
      await click(root, '清空')
      expect(button(root, '下一步').props.disabled).toBe(true)
    },
  )
  it('filters expired and active tasks separately and never invents missing receipt counts', async () => {
    const plan = {
      planId: '18',
      state: 'ACTIVE',
      targetCount: 4,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      layer: 'CONTROL',
      dispatchMode: 'POLLING',
      parallelism: 1,
      version: '1',
    }
    api.getStatusPlans.mockResolvedValue([
      plan,
      {
        ...plan,
        planId: '19',
        endAt: new Date(Date.now() - 1000).toISOString(),
        progress: { success: 1, failed: 1, pending: 0, skipped: 1, unknown: 1 },
      },
    ])
    const root = await mount(PlanDialog, { deviceIds: [] })
    await patrolTab(root, 'tasks')
    const receipt = nodes(root).find((item) => item.props['aria-label'] === '暂无最近回执')!
    expect(text(receipt).match(/—/g)).toHaveLength(5)
    expect(
      nodes(root).find((item) => item.type === 'ElDropdownItem' && text(item) === '立即巡检')?.props
        .disabled,
    ).toBeDefined()
    expect(
      nodes(root).find((item) => item.type === 'ElDropdownItem' && text(item) === '删除')?.props
        .disabled,
    ).toBe(false)
    const state = nodes(root).find((item) => item.props['aria-label'] === '任务状态')!
    ;(state.props['onUpdate:modelValue'] as (value: string) => void)('EXPIRED')
    await settle()
    expect(text(root)).toContain('巡检任务 #19')
    expect(text(root)).not.toContain('巡检任务 #18')
    expect(text(root)).toContain('已到期')
    const search = nodes(root).find((item) => item.props['aria-label'] === '搜索任务名称')!
    ;(search.props['onUpdate:modelValue'] as (value: string) => void)('不存在的任务')
    await settle()
    expect(nodes(root).find((item) => item.type === 'ElEmpty')?.props.description).toBe(
      '没有符合条件的任务',
    )
    expect(api.getStatusPlans).toHaveBeenCalledTimes(1)
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('offers the existing five and ten minute patrol intervals without extending fact freshness', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.createStatusPlan.mockResolvedValue({ planId: '1' })
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '入口', reasonCode: null }],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await choosePatrolPage(root)
    const options = nodes(root).filter((item) => item.type === 'ElOption')
    expect(options.some((item) => item.props.value === 5 && item.props.label === '每 5 分钟')).toBe(
      true,
    )
    expect(
      options.some((item) => item.props.value === 10 && item.props.label === '每 10 分钟'),
    ).toBe(true)
    const field = nodes(root).find(
      (item) => item.type === 'ElSelect' && item.props['aria-label'] === '检测间隔',
    )!
    ;(field.props['onUpdate:modelValue'] as (value: number) => void)(5)
    await click(root, '提交任务')
    expect(api.createStatusPlan.mock.calls[0]![0]).toMatchObject({ intervalMinutes: 5 })
    expect(text(root)).not.toContain('检测间隔不延长结果有效期')
  })
  it('does not restore an active plan from a poll after stopping it', async () => {
    vi.useFakeTimers()
    const plan = {
      planId: '1',
      state: 'ACTIVE',
      targetCount: 1,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      version: '1',
    }
    api.getStatusPlans.mockResolvedValue([plan])
    api.stopStatusPlan.mockResolvedValue({ ...plan, state: 'STOPPED', version: '2' })
    const root = await mount(PlanDialog, { deviceIds: [] })
    await patrolTab(root, 'tasks')
    let complete!: (value: (typeof plan)[]) => void
    api.getStatusPlans.mockReturnValueOnce(
      new Promise((resolve) => {
        complete = resolve
      }),
    )
    await vi.advanceTimersByTimeAsync(30000)
    expect(api.getStatusPlans).toHaveBeenCalledTimes(2)
    api.getStatusPlans.mockResolvedValueOnce([{ ...plan, state: 'STOPPED', version: '2' }])
    await click(root, '暂停')
    expect(button(root, '恢复执行')).toBeDefined()
    complete([plan])
    await settle()
    expect(button(root, '暂停')).toBeUndefined()
    expect(button(root, '恢复执行')).toBeDefined()
    expect(api.getStatusPlans).toHaveBeenCalledTimes(3)
  })
  it('passes the plan version when stopping and permits correcting a rejected new plan', async () => {
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '入口', reasonCode: null }],
      limitExceeded: false,
    })
    const plan = {
      planId: '1',
      state: 'ACTIVE',
      targetCount: 2,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      version: '3',
    }
    api.getStatusPlans.mockResolvedValue([plan])
    api.stopStatusPlan.mockResolvedValue({ ...plan, state: 'STOPPED' })
    api.createStatusPlan.mockRejectedValueOnce(
      new ApiRequestError('RATE_LIMITED', '繁忙', { status: 429 }),
    )
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await choosePatrolPage(root)
    await patrolTab(root, 'tasks')
    await click(root, '暂停')
    expect(api.stopStatusPlan).toHaveBeenCalledWith(plan)
    await patrolTab(root, 'create')
    await click(root, '提交任务')
    expect(text(root)).not.toContain('暂时无法确认巡检任务是否创建成功')
    expect(button(root, '提交任务')).toBeDefined()
    expect(text(root)).toContain('增大检测间隔')
  })
  it('expires patrol controls using server time and releases the refresh timer on close', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-10-14T00:00:00Z'))
    const plan = {
      planId: '1',
      state: 'ACTIVE',
      targetCount: 1,
      intervalMinutes: 60,
      startAt: '2026-10-14T08:00:00Z',
      endAt: '2026-10-14T08:00:05Z',
      serverNow: '2026-10-14T08:00:00Z',
      version: '1',
      progress: { success: 0, failed: 0, pending: 0, skipped: 1, unknown: 0 },
    }
    api.getStatusPlans.mockResolvedValue([plan])
    const root = await mount(PlanDialog, { deviceIds: [] })
    await patrolTab(root, 'tasks')
    expect(button(root, '暂停')).toBeDefined()
    expect(text(root).replace(/\s+/g, '')).toContain('未执行1')
    await vi.advanceTimersByTimeAsync(6000)
    await settle()
    expect(text(root)).toContain('已到期')
    expect(button(root, '暂停')).toBeUndefined()
    app?.unmount()
    app = null
    expect(vi.getTimerCount()).toBe(0)
  })
  it('reloads a stop conflict and does not mislabel it as an unsupported RTSP target', async () => {
    const plan = {
      planId: '1',
      state: 'ACTIVE',
      targetCount: 1,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      version: '1',
    }
    api.getStatusPlans
      .mockResolvedValueOnce([plan])
      .mockResolvedValue([{ ...plan, state: 'EXPIRED', version: '2' }])
    api.stopStatusPlan.mockRejectedValue(new ApiRequestError('CONFLICT', '冲突', { status: 409 }))
    const root = await mount(PlanDialog, { deviceIds: [] })
    await patrolTab(root, 'tasks')
    await click(root, '暂停')
    expect(api.getStatusPlans).toHaveBeenCalledTimes(2)
    expect(text(root)).toContain('任务状态已变化')
    expect(text(root)).not.toContain('RTSP 地址')
    expect(button(root, '暂停')).toBeUndefined()
  })
  it('pauses patrol reads after three failures without submitting checks', async () => {
    vi.useFakeTimers()
    const plan = {
      planId: '1',
      state: 'ACTIVE',
      targetCount: 1,
      intervalMinutes: 60,
      startAt: new Date().toISOString(),
      endAt: new Date(Date.now() + 3600000).toISOString(),
      version: '1',
    }
    api.getStatusPlans.mockResolvedValueOnce([plan]).mockRejectedValue(new Error('unavailable'))
    const root = await mount(PlanDialog, { deviceIds: [] })
    await patrolTab(root, 'tasks')
    await vi.advanceTimersByTimeAsync(120000)
    await settle()
    expect(api.getStatusPlans).toHaveBeenCalledTimes(4)
    expect(text(root)).toContain('已暂停自动刷新')
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('excludes unsupported representatives and prevents an empty patrol request', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({
      targets: [
        {
          deviceId: '100',
          name: 'ONVIF相机',
          reasonCode: 'SOURCE_PROTOCOL_NOT_SUPPORTED',
        },
      ],
      limitExceeded: false,
    })
    const root = await mount(PlanDialog, { deviceIds: ['100', '100'] })
    await choosePatrolPage(root)
    expect(api.inspectPlanTargets).toHaveBeenCalledTimes(2)
    expect(text(root).replace(/\s+/g, ' ')).toContain('0 台可检测 / 1 台 · 1 台跳过')
    expect(text(root)).toContain('此接入方式的连接检测尚未适配')
    expect(button(root, '提交任务')).toBeUndefined()
    await click(root, '下一步')
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('shows excluded targets before creating a supported subset', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockResolvedValue({
      targets: ['100', '200'].map((deviceId) => ({
        deviceId,
        name: deviceId,
        reasonCode: deviceId === '200' ? 'LOCATOR_NOT_CONFIGURED' : null,
      })),
      limitExceeded: false,
    })
    api.createStatusPlan.mockResolvedValue({ planId: '1' })
    const root = await mount(PlanDialog, { deviceIds: ['100', '200'] })
    await choosePatrolPage(root)
    expect(text(root).replace(/\s+/g, ' ')).toContain('1 台可检测 / 2 台 · 1 台跳过')
    expect(text(root)).toContain('200：请先填写视频地址')
    await click(root, '提交任务')
    expect(api.createStatusPlan.mock.calls[0]![0].deviceIds).toEqual(['100'])
  })
  it('blocks submission when target inspection fails without claiming offline', async () => {
    api.getStatusPlans.mockResolvedValue([])
    api.inspectPlanTargets.mockRejectedValue(new ApiRequestError('REQUEST_TIMEOUT', '核对超时'))
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await choosePatrolPage(root)
    expect(button(root, '提交任务')).toBeUndefined()
    expect(text(root)).not.toContain('离线')
    expect(button(root, '重新核对目标')).toBeDefined()
  })
  it('previews the full scope without submitting and refuses an oversized scope', async () => {
    api.getStatusPlans.mockResolvedValue([])
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    api.inspectPlanTargets.mockResolvedValue({ targets: [], limitExceeded: true })
    await patrolCheck(root, '选择全部已授权相机', true)
    await click(root, '下一步')
    await settle()
    expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({ scope: 'ALL' })
    expect(text(root)).toContain('超过 2000 台')
    expect(button(root, '提交任务')).toBeUndefined()
    expect(api.createStatusPlan).not.toHaveBeenCalled()
  })
  it('rechecks a stopped task range and requires confirmation to start a fresh finite task', async () => {
    const plan = {
      planId: '9',
      state: 'STOPPED',
      targetCount: 1,
      intervalMinutes: 30,
      startAt: '2026-10-14T08:00:00Z',
      endAt: '2026-10-14T14:00:00Z',
      version: '1',
      layer: 'MEDIA',
      dispatchMode: 'POLLING',
      parallelism: 1,
    }
    api.getStatusPlans.mockResolvedValue([plan])
    api.createStatusPlan.mockResolvedValue({ planId: '10' })
    const root = await mount(PlanDialog, { deviceIds: [] })
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '900', name: '模拟设备', reasonCode: null }],
      limitExceeded: false,
    })
    await patrolTab(root, 'tasks')
    await click(root, '复用范围')
    await settle()
    expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({ scope: 'PLAN', planId: '9' })
    expect(button(root, '下一步')).toBeDefined()
    expect(api.createStatusPlan).not.toHaveBeenCalled()
    await choosePatrolPage(root)
    await click(root, '提交任务')
    expect(api.createStatusPlan).toHaveBeenCalledWith(
      expect.objectContaining({ deviceIds: ['900'], intervalMinutes: 30, durationHours: 6 }),
    )
  })
  it('supersedes an in-flight scope inspection when a new scope is selected', async () => {
    let resolve: (value: unknown) => void = () => {}
    api.inspectPlanTargets.mockReturnValueOnce(
      new Promise((done) => {
        resolve = done
      }),
    )
    api.getStatusPlans.mockResolvedValue([])
    const root = await mount(PlanDialog, { deviceIds: ['100'] })
    await patrolCheck(root, '选择全部已授权相机', true)
    expect(api.inspectPlanTargets).toHaveBeenCalledTimes(2)
    expect(api.inspectPlanTargets).toHaveBeenLastCalledWith({ scope: 'ALL' })
    resolve({
      targets: [{ deviceId: '100', name: '旧目标', reasonCode: null }],
      limitExceeded: false,
    })
    await settle()
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '100', name: '旧目标', reasonCode: null }],
      limitExceeded: false,
    })
    await click(root, '下一步')
    await click(root, '上一步')
    api.inspectPlanTargets.mockResolvedValue({
      targets: [{ deviceId: '200', name: '全量目标', reasonCode: null }],
      limitExceeded: false,
    })
    await patrolCheck(root, '选择全部已授权相机', true)
    await choosePatrolPage(root)
    await click(root, '提交任务')
    expect(api.createStatusPlan).toHaveBeenCalledWith(
      expect.objectContaining({ deviceIds: ['200'] }),
    )
  })
  it.each([true, false])(
    'shows one authorized add action and no pager for an empty camera list (manage=%s)',
    async (canManageShared) => {
      api.getCameraOptions.mockResolvedValue({ canManageShared })
      api.getCameraDevices.mockResolvedValue({ items: [], total: 0 })
      const root = await mount(CameraManage)
      expect(
        nodes(root).filter((item) => item.type === 'ElButton' && text(item) === '添加相机'),
      ).toHaveLength(canManageShared ? 1 : 0)
      expect(nodes(root).some((item) => item.type === 'ElPagination')).toBe(false)
      expect(nodes(root).find((item) => item.type === 'ElEmpty')?.props.description).toBe(
        '暂无可访问相机',
      )
      expect(button(root, '清空筛选')).toBeUndefined()
      await setField(root, '相机', '北门')
      expect(button(root, '清空筛选')).toBeUndefined()
      await click(root, '刷新')
      expect(nodes(root).find((item) => item.type === 'ElEmpty')?.props.description).toBe(
        '未找到符合条件的相机',
      )
      await click(root, '清空筛选')
      await settle()
      expect(api.getCameraDevices.mock.lastCall![0].name).toBeUndefined()
      expect(button(root, '清空筛选')).toBeUndefined()
    },
  )
  it('does not mistake an unread camera list for an empty one and offers a retry', async () => {
    api.getCameraDevices.mockRejectedValueOnce(new ApiRequestError('NETWORK_ERROR', 'read failed'))
    const root = await mount(CameraManage)
    expect(text(root)).not.toMatch(/共 0 台|read failed/)
    expect(
      nodes(root).some((item) => item.type === 'ElEmpty' || item.type === 'ElPagination'),
    ).toBe(false)
    const retry = nodes(root).find((item) => item.type === 'button' && text(item) === '重新加载')!
    await (retry.props.onClick as () => void)()
    await settle()
    expect(text(root)).toContain(device.name)
  })
  it('shows only local edits to ordinary camera managers and no unavailable operations', async () => {
    api.getCameraOptions.mockResolvedValue({ canManageShared: false })
    const root = await mount(CameraManage)
    expect(button(root, '详情')).toBeDefined()
    await click(root, '详情')
    await settle()
    expect(button(root, '编辑通道')).toBeDefined()
    expect(button(root, '新增相机')).toBeUndefined()
    expect(button(root, '删除通道')).toBeUndefined()
    expect(text(root)).not.toMatch(/播放|>在线<|网段搜索|海康接入/)
  })
  it('discards a stale list response when a newer filter completes first', async () => {
    let finish!: (value: unknown) => void
    api.getCameraDevices.mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve
      }),
    )
    const root = await mount(CameraManage)
    api.getCameraDevices.mockResolvedValue({ items: [{ ...device, name: '新筛选' }], total: 1 })
    await click(root, '刷新')
    finish({ items: [{ ...device, name: '迟到旧筛选' }], total: 1 })
    await settle()
    expect(text(root)).toContain('新筛选')
    expect(text(root)).not.toContain('迟到旧筛选')
  })
  it('does not delete after the confirmation was cancelled or the identity changed', async () => {
    const root = await mount(CameraManage)
    await click(root, '详情')
    await settle()
    api.confirm.mockRejectedValueOnce('cancel')
    await click(root, '删除通道')
    expect(api.deleteCamera).not.toHaveBeenCalled()
    api.confirm.mockImplementationOnce(async () => {
      clearIdentity()
      return 'confirm'
    })
    await click(root, '删除通道')
    expect(api.deleteCamera).not.toHaveBeenCalled()
  })
  it.each([true, false])(
    'saves a deliberate change to recording permission from %s',
    async (initial) => {
      const detail = { ...camera, sourceId: '1', recordingAllowed: initial }
      api.getCamera.mockResolvedValueOnce(detail)
      api.updateCamera.mockResolvedValueOnce({
        ...detail,
        version: '4',
        recordingAllowed: !initial,
      })
      const root = await mount(DetailDialog, { cameraId: '10', canManage: true })
      const recording = () => field(root, '允许告警录像', 'ElSwitch').props.modelValue
      expect(recording()).toBe(initial)
      await setField(root, '允许告警录像', !initial, 'ElSwitch')
      await click(root, '撤销修改')
      expect(recording()).toBe(initial)
      expect(api.updateCamera).not.toHaveBeenCalled()
      await setField(root, '允许告警录像', !initial, 'ElSwitch')
      await click(root, '保存本地资料')
      expect(api.updateCamera).toHaveBeenCalledWith('10', {
        version: '3',
        name: camera.name,
        remark: null,
        recordingAllowed: !initial,
      })
      expect(recording()).toBe(!initial)
      expect(button(root, '撤销修改')).toBeUndefined()
      await setField(root, '通道名称', '修改名称')
      await click(root, '保存本地资料')
      expect(api.updateCamera).toHaveBeenLastCalledWith('10', {
        version: '4',
        name: '修改名称',
        remark: null,
      })
    },
  )
  it('hides recording permission on older camera responses', async () => {
    api.getCamera.mockResolvedValueOnce({ ...camera, sourceId: '1' })
    const root = await mount(DetailDialog, { cameraId: '10', canManage: true })
    expect(nodes(root).some((item) => item.props.label === '允许告警录像')).toBe(false)
  })
  it('submits only name, remark and default Profile for ordinary local editing', async () => {
    api.getCamera.mockResolvedValueOnce({ ...camera, sourceId: '1', recordingAllowed: true })
    const root = await mount(DetailDialog, { cameraId: '10', canManage: false })
    expect(nodes(root).some((item) => item.props.label === '允许告警录像')).toBe(false)
    await setField(root, '通道名称', '新名称')
    await click(root, '保存本地资料')
    expect(api.updateCamera).toHaveBeenCalledWith('10', {
      version: '3',
      name: '新名称',
      remark: null,
    })
    expect(button(root, '增加码流')).toBeUndefined()
    expect(api.getSources).not.toHaveBeenCalled()
  })
  it('retains full grant selections when the options only show one page', async () => {
    api.getScopeGroupTree.mockResolvedValue([
      {
        groupId: '30',
        parentId: null,
        name: '厂区',
        sortOrder: 0,
        version: '0',
        visibleDeviceCount: 2,
      },
      {
        groupId: '31',
        parentId: '30',
        name: '深层',
        sortOrder: 0,
        version: '0',
        visibleDeviceCount: 1,
      },
      {
        groupId: '32',
        parentId: null,
        name: '独立区',
        sortOrder: 0,
        version: '0',
        visibleDeviceCount: 100,
      },
    ])
    api.getScopeCameras.mockResolvedValue({
      items: [
        {
          cameraId: '12',
          deviceId: '12',
          name: '新通道',
          groupId: '32',
          path: '独立区',
          lifecycle: 'ENABLED',
        },
      ],
      total: 100,
      page: 1,
      size: 20,
    })
    const root = await mount(ScopeManage)
    await click(root, '配置范围')
    await settle()
    const checkbox = nodes(root).find(
      (item) => item.type === 'ElCheckbox' && item.props['aria-label'] === '选择 新通道',
    )!
    ;(checkbox.props['onUpdate:modelValue'] as (value: boolean) => void)(true)
    await nextTick()
    await click(root, '保存相机范围')
    expect(api.updateCameraScope).toHaveBeenCalledWith('5', {
      version: '6',
      groupIds: ['30', '31'],
      deviceIds: ['10', '11', '12'],
    })
    expect(text(root)).toContain('已停用，保留授权')
  })
  it('shows departments and checks a parent without adding child group grants', async () => {
    api.getCameraScope.mockResolvedValue({ ...scope, groupIds: [], groupGrants: [] })
    const root = await mount(ScopeManage)
    expect(text(root)).toContain('研发部门')
    expect(text(root)).toContain('运维部门')
    expect(text(root)).not.toContain('直接授权与分组授权取并集')
    await click(root, '配置范围')
    await settle()
    const dialog = nodes(root).find((item) => item.type === 'ElDialog')!
    expect(dialog.props.title).toBe('相机范围 · 安全处（safety）')
    expect(text(dialog)).not.toMatch(/安全处|safety/)
    expect(text(dialog)).toContain('研发部门')
    const tree = nodes(root).find((item) => item.type === 'ElTree')!
    expect(tree.props['check-strictly']).toBe('')
    const groups = tree.props.data as { groupId: string; children: { groupId: string }[] }[]
    expect(groups[0]!.children[0]!.groupId).toBe('31')
    ;(tree.props.onCheck as (data: unknown, state: unknown) => void)(groups[0], {
      checkedKeys: ['30'],
    })
    await nextTick()
    await click(root, '保存相机范围')
    expect(api.updateCameraScope).toHaveBeenCalledWith('5', {
      version: '6',
      groupIds: ['30'],
      deviceIds: ['10', '11'],
    })
  })
  it('shows the account once when no distinct nickname exists and keeps the disabled warning', async () => {
    api.getScopeUsers.mockResolvedValue({
      items: [
        {
          userId: '5',
          username: 'night-duty',
          nickname: '',
          enabled: false,
          isSuperAdmin: false,
          departments: [],
        },
      ],
      total: 1,
      page: 1,
      size: 20,
    })
    const root = await mount(ScopeManage)
    await click(root, '配置范围')
    await settle()
    const dialog = nodes(root).find((item) => item.type === 'ElDialog')!
    expect(dialog.props.title).toBe('相机范围 · night-duty')
    expect(text(dialog)).not.toContain('night-duty')
    expect(text(dialog)).toContain('账号已停用')
  })
  it('saves stable device grants and clears them explicitly without enumerating NVR channels', async () => {
    api.getCameraScope.mockResolvedValue({
      ...scope,
      groupIds: [],
      groupGrants: [],
      deviceIds: ['90'],
      deviceGrants: [
        {
          cameraId: '10',
          deviceId: '90',
          name: '厂区 NVR',
          groupId: '30',
          groupIds: ['30'],
          path: '厂区',
          lifecycle: 'ENABLED',
        },
      ],
      effectiveSummary: {
        ...scope.effectiveSummary,
        effectiveDeviceCount: 1,
        enabledDeviceCount: 1,
      },
    })
    const root = await mount(ScopeManage)
    await click(root, '配置范围')
    await settle()
    expect(text(root)).toContain('厂区 NVR')
    const checkbox = nodes(root).find(
      (item) => item.type === 'ElCheckbox' && item.props['aria-label'] === '选择 厂区 NVR',
    )!
    expect(checkbox.props['model-value']).toBe(true)
    await click(root, '清空已选')
    await nextTick()
    expect(text(root)).toContain('当前已授权')
    expect(text(root)).toContain('待保存的选择 · 0 个分组，单独选择 0 台相机')
    expect(text(root)).toContain('保存后将清空授权')
    api.confirm.mockRejectedValueOnce('cancel')
    await click(root, '保存相机范围')
    expect(api.confirm).toHaveBeenCalledWith(
      expect.stringContaining('账号「safety」将无法查看任何相机'),
      '清空相机授权',
      expect.objectContaining({ confirmButtonText: '确认清空并保存' }),
    )
    expect(api.updateCameraScope).not.toHaveBeenCalled()
    await click(root, '还原修改')
    expect(text(root)).not.toContain('待保存的选择')
    await click(root, '清空已选')
    await click(root, '保存相机范围')
    expect(api.updateCameraScope).toHaveBeenCalledWith('5', {
      version: '6',
      groupIds: [],
      deviceIds: [],
    })
  })
  it('keeps changes when closing is cancelled and discards only after confirmation', async () => {
    const root = await mount(ScopeManage)
    await click(root, '配置范围')
    await settle()
    await click(root, '清空已选')
    await nextTick()
    api.confirm.mockRejectedValueOnce('cancel')
    await click(root, '关闭')
    expect(nodes(root).some((item) => item.type === 'ElDialog')).toBe(true)
    await click(root, '关闭')
    expect(nodes(root).some((item) => item.type === 'ElDialog')).toBe(false)
    expect(api.updateCameraScope).not.toHaveBeenCalled()
  })
  it('ignores a scope response that arrives after its dialog is closed', async () => {
    let resolve!: (value: typeof scope) => void
    api.getCameraScope.mockReturnValueOnce(
      new Promise((done) => {
        resolve = done
      }),
    )
    const root = await mount(ScopeManage)
    const opening = (button(root, '配置范围').props.onClick as () => Promise<void>)()
    await settle()
    await click(root, '关闭')
    resolve(scope)
    await opening
    await settle()
    expect(nodes(root).some((item) => item.type === 'ElDialog')).toBe(false)
    expect(api.updateCameraScope).not.toHaveBeenCalled()
  })
  it('discards an old ingress inspection when the protocol changes twice', async () => {
    let reject!: (cause: unknown) => void
    api.getIngressStatus.mockReturnValueOnce(
      new Promise((_, fail) => {
        reject = fail
      }),
    )
    const draft = reactive({ ...newConnection(), method: 'CRTSP' })
    const root = await mount(ConnectionForm, {
      modelValue: draft,
      disabled: false,
      options: {
        methods: ['CRTSP', 'RTSP'],
        adapters: [],
        networkPolicies: [],
        diagnostics: [],
        ready: true,
      },
    })
    const reading = click(root, '读取主动接入配置')
    await settle()
    for (const label of ['RTSP', 'CRTSP']) {
      const method = nodes(root).find((item) => item.type === 'button' && text(item) === label)!
      ;(method.props.onClick as () => void)()
      await settle()
    }
    reject(new ApiRequestError('DEPENDENCY_UNAVAILABLE', '旧主动接入请求失败'))
    await reading
    await settle()
    expect(text(root)).not.toContain('旧主动接入请求失败')
  })
  it('shows ingress inspection errors for a new connection instead of failing silently', async () => {
    api.getIngressStatus.mockRejectedValueOnce(
      new ApiRequestError('DEPENDENCY_UNAVAILABLE', '无法读取主动接入配置'),
    )
    const root = await mount(ConnectionForm, {
      modelValue: reactive({ ...newConnection(), method: 'CRTSP' }),
      disabled: false,
      options: {
        methods: ['CRTSP'],
        adapters: [],
        networkPolicies: [],
        diagnostics: [],
        ready: true,
      },
    })
    await click(root, '读取主动接入配置')
    expect(text(root)).toContain('无法读取主动接入配置')
  })
  it('requires impact preview before updating a channel lifecycle', async () => {
    const root = await mount(ChannelLifecycleDialog, { cameraId: '10', action: 'disable' })
    await click(root, '查看影响')
    expect(api.updateCamera).not.toHaveBeenCalled()
    expect(api.previewCameraLifecycle).toHaveBeenCalledWith('10', '3', 'DISABLED')
    await click(root, '确认并应用')
    expect(api.updateCamera).toHaveBeenCalledWith('10', {
      version: '3',
      lifecycle: 'DISABLED',
      confirmation: 'proof',
    })
  })
  it('retries an uncertain access request with the same key and full URL without creating a source first', async () => {
    api.createAccessJob
      .mockRejectedValueOnce(new Error('response lost'))
      .mockResolvedValueOnce({ jobId: '900' })
    const root = await mount(CreateDialog, { mode: 'stream' })
    await setField(root, '相机名称', '炉前')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/channel%2F2?channel=1')
    await click(root, '解析视频地址')
    await click(root, '继续上次操作')
    expect(api.createAccessJob).toHaveBeenCalledTimes(2)
    expect(api.createAccessJob.mock.calls[1]![0]).toEqual(api.createAccessJob.mock.calls[0]![0])
    expect(api.createAccessJob.mock.calls[0]![0].connection.rtspUrls).toEqual([
      'rtsp://camera.test/channel%2F2?channel=1',
    ])
    expect(api.createCamera).not.toHaveBeenCalled()
    expect(api.getSources).not.toHaveBeenCalled()
  })
  it('selects fetched profiles and default, previews group impact, then retries the original import', async () => {
    api.importCandidates.mockRejectedValueOnce(new Error('response lost')).mockResolvedValueOnce({
      sourceId: '1',
      cameras: [
        {
          candidateId: 'channel-a',
          channelId: '10',
          deviceId: '100',
          version: '0',
          status: 'CREATED',
        },
      ],
      createdCount: 1,
      existingCount: 0,
      createdDeviceCount: 1,
      reusedDeviceCount: 0,
    })
    const saved = vi.fn(),
      root = await mount(CreateDialog, { mode: 'stream', onSaved: saved })
    await setField(root, '相机名称', '炉前')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/main')
    await click(root, '解析视频地址')
    await settle()
    expect(text(root)).toContain('2048 kbps')
    expect(text(root)).not.toContain('码率未获取')
    expect(
      nodes(root).some(
        (item) => item.type === 'ElTooltip' && item.props.content === '保存后可预览视频。',
      ),
    ).toBe(false)
    await setField(root, '默认码流', 'stream-b', 'ElSelect')
    const select = nodes(root).find((item) => item.type === 'ElTreeSelect')!
    ;(select.props['onUpdate:modelValue'] as (value: string) => void)('30')
    await click(root, '查看导入影响')
    expect(api.importCandidates).not.toHaveBeenCalled()
    expect(api.previewImport).toHaveBeenCalledWith('900', {
      version: '2',
      groupId: '30',
      selections: [
        {
          candidateId: 'channel-a',
          profileIds: ['stream-a', 'stream-b'],
          defaultProfileId: 'stream-b',
        },
      ],
    })
    await click(root, '确认导入')
    expect(button(root, '返回选择').props.disabled).toBe(true)
    await click(root, '继续上次导入')
    expect(api.importCandidates.mock.calls[1]).toEqual(api.importCandidates.mock.calls[0])
    expect(api.importCandidates.mock.calls[0]![1]).not.toHaveProperty('rtspUrls')
    await click(root, '完成')
    expect(saved).toHaveBeenCalledWith(['10'])
  })
  it('imports selected profiles without a default while rejecting a default outside the selection', async () => {
    const root = await mount(CreateDialog, { mode: 'stream' })
    await setField(root, '相机名称', '仅登记码流')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/main')
    await click(root, '解析视频地址')
    expect(field(root, '默认码流', 'ElSelect').props).toHaveProperty('clearable')
    await setField(root, '默认码流', 'not-selected', 'ElSelect')
    await click(root, '查看导入影响')
    expect(api.previewImport).not.toHaveBeenCalled()
    expect(text(root)).toContain('必须选择已勾选的码流')
    await setField(root, '默认码流', '', 'ElSelect')
    await click(root, '查看导入影响')
    const selections = [{ candidateId: 'channel-a', profileIds: ['stream-a', 'stream-b'] }]
    expect(api.previewImport).toHaveBeenCalledWith('900', { version: '2', selections })
    await click(root, '确认导入')
    expect(api.importCandidates.mock.calls[0]![1].selections).toEqual(selections)
  })
  it('allows editing after explicit access validation rejection and does not offer missing adapters', async () => {
    api.createAccessJob.mockRejectedValueOnce(
      new ApiRequestError('VALIDATION_ERROR', '地址错误', { status: 400 }),
    )
    const root = await mount(CreateDialog, { mode: 'stream' })
    expect(text(root)).not.toContain('海康设备')
    await setField(root, '相机名称', '炉前')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/main')
    await click(root, '解析视频地址')
    expect(button(root, '继续上次操作')).toBeUndefined()
    expect(button(root, '解析视频地址')).toBeDefined()
  })
  it('imports exactly the selection that received the signed impact even if a late form event arrives', async () => {
    let complete!: (value: unknown) => void
    api.previewImport.mockReturnValue(
      new Promise((resolve) => {
        complete = resolve
      }),
    )
    const root = await mount(CreateDialog, { mode: 'stream' })
    await setField(root, '相机名称', '炉前')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/main')
    await click(root, '解析视频地址')
    const group = nodes(root).find((item) => item.type === 'ElTreeSelect')!
    const setGroup = group.props['onUpdate:modelValue'] as (value: string) => void
    setGroup('30')
    const pending = (button(root, '查看导入影响').props.onClick as () => Promise<void>)()
    await nextTick()
    expect(group.props.disabled).toBe(true)
    setGroup('31')
    complete({
      confirmation: 'signed-original-group',
      groupPath: '原目标',
      affectedUserCount: 1,
      deviceCount: 1,
      selectedChannelCount: 1,
      unresolvedCount: 0,
    })
    await pending
    await nextTick()
    await click(root, '确认导入')
    expect(api.importCandidates.mock.calls[0]![1].groupId).toBe('30')
  })
  it('displays a deployment blocker outside the connection form', async () => {
    api.getAccessOptions.mockResolvedValue({
      ready: false,
      methods: ['RTSP'],
      adapters: [
        {
          type: 'RTSP',
          label: 'RTSP',
          category: 'RTSP',
          inputKind: 'RTSP_URL',
          autoDetect: false,
          paged: false,
          discover: false,
          resolve: true,
          status: true,
        },
      ],
      networkPolicies: [],
      diagnostics: ['请配置接入密钥'],
    })
    const root = await mount(CreateDialog, { mode: 'stream' })
    expect(text(root)).toContain('请联系系统管理员')
    expect(nodes(root).filter((item) => item.type === 'ElInput')).toHaveLength(0)
    expect(button(root, '解析视频地址')).toBeUndefined()
  })
  it('cancels a running job on explicit close and stops further reads', async () => {
    api.getAccessJob.mockResolvedValue({ ...accessJob, status: 'RUNNING', candidates: [] })
    const close = vi.fn(),
      root = await mount(CreateDialog, { mode: 'stream', onClose: close })
    await setField(root, '相机名称', '炉前')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/main')
    await click(root, '解析视频地址')
    await click(root, '取消读取并关闭')
    expect(api.cancelAccessJob).toHaveBeenCalledWith('900')
    expect(close).toHaveBeenCalledOnce()
    expect(api.getAccessJob).toHaveBeenCalledTimes(1)
  })
  it('does not offer locator changes for discovered profiles even when their locator is RTSP', async () => {
    api.getCamera.mockResolvedValue({
      ...camera,
      profiles: [{ ...profile, locatorSummary: { ...profile.locatorSummary, editable: false } }],
    })
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: '20' })
    expect(text(root)).not.toContain('RTSP 路径')
    await setField(root, '码流标签', '现场主画面')
    await click(root, '保存')
    expect(api.updateProfile).toHaveBeenCalledWith('10', '20', {
      version: '2',
      label: '现场主画面',
    })
  })
  it('explicitly clears the default when disabling its Profile', async () => {
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: '20' })
    await setField(root, '允许新使用', false, 'ElSwitch')
    await click(root, '保存')
    expect(api.updateProfile).toHaveBeenCalledWith(
      '10',
      '20',
      expect.objectContaining({
        version: '2',
        cameraVersion: '3',
        enabled: false,
        replacementDefaultProfileId: null,
      }),
    )
    expect(api.updateProfile.mock.calls[0]![2]).not.toHaveProperty('locator')
  })
  it('adds a full RTSP URL to the existing camera and supplies an automatic local label', async () => {
    api.createProfile.mockResolvedValue({ streamProfileId: '21' })
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: null })
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/channel%2F2?sub=1')
    await click(root, '保存')
    expect(api.createProfile).toHaveBeenCalledWith(
      '10',
      expect.objectContaining({
        cameraVersion: '3',
        label: '码流 2',
        locatorKind: 'RTSP',
        locator: { fullUrl: 'rtsp://camera.test/channel%2F2?sub=1', transport: 'TCP' },
      }),
    )
    expect(api.createCamera).not.toHaveBeenCalled()
    expect(api.createAccessJob).not.toHaveBeenCalled()
    expect(text(root)).not.toContain('RTSP 路径')
  })
  it('replaces an existing manual profile address only after explicit replacement selection', async () => {
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: '20' })
    expect(
      nodes(root).some((item) => item.type === 'ElFormItem' && item.props.label === 'RTSP 地址'),
    ).toBe(false)
    await setField(root, '视频地址', true, 'ElSelect')
    await setField(root, 'RTSP 地址', 'rtsp://different.test:8554/sub?track=2')
    await click(root, '保存')
    expect(api.updateProfile).toHaveBeenCalledWith('10', '20', {
      version: '2',
      locator: { fullUrl: 'rtsp://different.test:8554/sub?track=2', transport: 'TCP' },
    })
  })
  it('retries adding a Profile with the same full URL and idempotency key', async () => {
    api.createProfile
      .mockRejectedValueOnce(new Error('response lost'))
      .mockResolvedValueOnce({ streamProfileId: '21' })
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: null })
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/third')
    await click(root, '保存')
    await click(root, '继续上次保存')
    expect(api.createProfile.mock.calls[1]).toEqual(api.createProfile.mock.calls[0])
  })
  it('allows correcting a rejected Profile URL without reopening the editor', async () => {
    api.createProfile
      .mockRejectedValueOnce(
        new ApiRequestError('VALIDATION_ERROR', '地址未获批准', { status: 400 }),
      )
      .mockResolvedValueOnce({ streamProfileId: '21' })
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: null })
    await setField(root, 'RTSP 地址', 'rtsp://127.0.0.1/third')
    await click(root, '保存')
    expect(button(root, '继续上次保存')).toBeUndefined()
    expect(nodes(root).find((item) => item.type === 'ElForm')!.props.disabled).toBe(false)
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/third')
    await click(root, '保存')
    const first = api.createProfile.mock.calls[0]![1],
      corrected = api.createProfile.mock.calls[1]![1]
    expect(corrected.locator.fullUrl).toBe('rtsp://camera.test/third')
    expect(corrected.clientRequestId).not.toBe(first.clientRequestId)
  })
  it('does not resend a locator or observed usage when only a Profile label changes', async () => {
    const root = await mount(ProfileEditor, { cameraId: '10', profileId: '20' })
    await setField(root, '码流标签', '标签已改')
    await click(root, '保存')
    expect(api.updateProfile).toHaveBeenCalledWith('10', '20', { version: '2', label: '标签已改' })
  })
  it('keeps credentials and network settings untouched when only a source name changes', async () => {
    const root = await mount(SourceEditor, { sourceId: '1' })
    await settle()
    await setField(
      nodes(root).find((item) => item.type === 'ElDialog')!,
      '连接名称',
      '来源改名',
    )
    await click(root, '保存配置')
    expect(api.updateSource).toHaveBeenCalledWith('1', { version: '4', name: '来源改名' })
  })
  it('shows partial catalog warnings but excludes ambiguous channels from import', async () => {
    api.getAccessJob.mockResolvedValue({
      ...accessJob,
      status: 'PARTIAL',
      complete: false,
      candidates: [
        ...accessJob.candidates,
        {
          candidateId: 'ambiguous',
          name: '需人工映射的通道',
          mappingRequired: true,
          profiles: accessJob.candidates[0]!.profiles,
        },
      ],
    })
    const root = await mount(CreateDialog, { mode: 'stream' })
    await setField(root, '相机名称', '炉前')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/main')
    await click(root, '解析视频地址')
    expect(text(root)).toContain('目录不完整')
    expect(text(root)).toContain('通道映射待确认')
    await click(root, '查看导入影响')
    expect(api.previewImport.mock.calls[0]![1].selections).toHaveLength(1)
  })
  it('presents a device diagnostic without pretending an HTTP-successful job discovered channels', async () => {
    api.getAccessJob.mockResolvedValue({
      ...accessJob,
      status: 'FAILED',
      candidates: [],
      diagnostic: {
        reasonCode: 'AUTHENTICATION_FAILED',
        actionHint: '请核对设备账户',
        originTraceId: 'a'.repeat(32),
        occurredAt: '2026-10-06T00:00:00Z',
      },
    })
    const root = await mount(CreateDialog, { mode: 'stream' })
    await setField(root, '相机名称', '炉前')
    await setField(root, 'RTSP 地址', 'rtsp://camera.test/main')
    await click(root, '解析视频地址')
    expect(text(root)).toContain('登录未通过，请核对账号和密码。')
    expect(text(root)).not.toContain('请核对设备账户')
    expect(text(root)).toContain('a'.repeat(32))
    expect(button(root, '查看导入影响')).toBeUndefined()
  })
  it('updates a platform endpoint using its original purpose and base path', async () => {
    const platformSource = {
      ...source,
      adapterType: 'HIK_PLATFORM',
      credentials: [{ purpose: 'PLATFORM_HTTP', configured: true, usernameMasked: 'k***' }],
      endpoints: [
        {
          ...source.endpoints[0],
          purpose: 'PLATFORM_HTTP',
          scheme: 'https',
          port: 443,
          basePath: '/artemis',
          authMode: 'DRIVER_NEGOTIATED',
          credentialPurpose: 'PLATFORM_HTTP',
        },
      ],
    }
    api.getSources.mockResolvedValue({ items: [platformSource], total: 1 })
    api.getSource.mockResolvedValue(platformSource)
    const root = await mount(SourceEditor, { sourceId: '1' })
    await settle()
    expect(field(root, 'AppKey').props.modelValue).toBe('')
    expect(field(root, 'AppSecret').props.modelValue).toBe('')
    expect(field(root, '需要认证', 'ElSwitch').props.disabled).toBe(true)
    await setField(root, '连接主机', 'platform-new.test')
    await click(root, '保存配置')
    expect(api.updateSource).toHaveBeenCalledWith('1', {
      version: '4',
      endpointsUpsert: [
        {
          purpose: 'PLATFORM_HTTP',
          scheme: 'https',
          host: 'platform-new.test',
          port: 443,
          basePath: '/artemis',
          authMode: 'DRIVER_NEGOTIATED',
          credentialPurpose: 'PLATFORM_HTTP',
          tlsPolicy: 'SYSTEM_CA',
        },
      ],
    })
  })
  it('locks an imported native device origin while retaining local metadata editing', async () => {
    api.getSource.mockResolvedValue({
      ...source,
      adapterType: 'ONVIF',
      endpointEditable: false,
      endpoints: [
        {
          ...source.endpoints[0],
          purpose: 'ONVIF',
          scheme: 'http',
          port: 80,
          basePath: '/onvif/device_service',
        },
      ],
    })
    const root = await mount(SourceEditor, { sourceId: '1' })
    await settle()
    expect(field(root, '连接主机').props.disabled).toBe(true)
    expect(field(root, '服务端口', 'ElInputNumber').props.disabled).toBe(true)
    expect(field(root, '连接协议', 'ElSelect').props.disabled).toBe(true)
    expect(text(root)).not.toContain('已有通道的设备地址不可修改')
    await setField(
      nodes(root).find((item) => item.type === 'ElDialog')!,
      '连接名称',
      '设备新标签',
    )
    await click(root, '保存配置')
    expect(api.updateSource).toHaveBeenCalledWith('1', { version: '4', name: '设备新标签' })
  })
  it('shows the exact deletion impact and reports each confirmed or failed device separately', async () => {
    const secondDevice = { ...device, deviceId: '200', name: '设备二' }
    api.getCameraDevices.mockResolvedValue({ items: [device, secondDevice], total: 2 })
    api.getDeviceDeleteImpact
      .mockResolvedValueOnce({
        deviceId: '100',
        channelCount: 101,
        removesSource: true,
        revision: 'r-abc',
      })
      .mockResolvedValueOnce({
        deviceId: '200',
        channelCount: 2,
        removesSource: false,
        revision: 'k-abc',
      })
    api.deleteCameraDeviceAsset
      .mockResolvedValueOnce(true)
      .mockRejectedValueOnce(
        new ApiRequestError('PRECONDITION_FAILED', '设备资料已变化', { status: 412 }),
      )
    const root = await mount(CameraManage)
    const table = nodes(root).find((item) => item.type === 'ElTable')!
    expect(button(root, '批量删除')).toBeUndefined()
    ;(table.props.onSelectionChange as (rows: unknown[]) => void)([device, secondDevice])
    await nextTick()
    expect(button(root, '批量删除 (2)').props.disabled).toBe(false)
    await click(root, '批量删除 (2)')
    await settle()
    expect(text(root)).toContain('101 个通道')
    expect(text(root)).toContain('保留连接配置')
    expect(api.deleteCameraDeviceAsset).not.toHaveBeenCalled()
    await click(root, '确认删除 2 台')
    await settle()
    expect(api.deleteCameraDeviceAsset.mock.calls).toEqual([
      ['100', 'r-abc'],
      ['200', 'k-abc'],
    ])
    expect(text(root)).toContain('已确认删除 1 台')
    expect(text(root)).toContain('设备资料已变化')
    api.getDeviceDeleteImpact.mockResolvedValueOnce({
      deviceId: '200',
      channelCount: 3,
      removesSource: false,
      revision: 'k-current',
    })
    await click(root, '重新核对')
    expect(text(root)).toContain('3 个通道')
    expect(api.deleteCameraDeviceAsset).toHaveBeenCalledTimes(2)
    api.deleteCameraDeviceAsset.mockResolvedValueOnce(false)
    await click(root, '确认删除 1 台')
    expect(api.deleteCameraDeviceAsset.mock.calls.slice(2)).toEqual([['200', 'k-current']])
    expect(text(root)).toContain('已确认删除 2 台')
    expect(api.getDeviceChannels).not.toHaveBeenCalled()
    expect(api.deleteCamera).not.toHaveBeenCalled()
  })
  it('distinguishes group-focused entry from standard camera management workspace', async () => {
    const root = await mount(CameraGroupManage)
    expect(text(root)).toContain('分组视图')
    expect(text(root)).toContain('1 组')
    expect(button(root, '新建分组')).toBeDefined()
  })
  it('opens targeted access tabs from the split quick-add menu with progressive dialog width and masked stream input', async () => {
    const root = await mount(CameraManage)
    const splitDropdown = nodes(root).find(
      (item) =>
        item.type === 'ElDropdown' &&
        nodes(item).some((child) => child.props['aria-label'] === '选择添加相机方式'),
    )!
    ;(splitDropdown.props.onCommand as (entry: string) => void)('stream')
    await settle()
    const dialog = nodes(root).find((item) => item.type === 'ElDialog')!
    expect(accessMethod(dialog, '使用视频流地址').props['aria-pressed']).toBe(true)
    expect(dialog.props.width).toBe('min(920px, calc(100vw - 32px))')
    expect(text(dialog)).not.toContain('使用已保存连接')
    expect(field(dialog, 'RTSP 地址').props.type).toBe('password')
    await chooseAccessMethod(dialog, '网段搜索')
    expect(dialog.props.width).toBe('min(920px, calc(100vw - 32px))')
    const portInput = nodes(dialog).find(
      (item) => item.type === 'input' && item.props['aria-label'] === '输入管理端口',
    )!
    ;(portInput.props.onInput as (event: unknown) => void)({ target: { value: '8000' } })
    ;(portInput.props.onKeydown as (event: unknown) => void)({
      key: 'Enter',
      preventDefault() {},
    })
    await nextTick()
    ;(portInput.props.onInput as (event: unknown) => void)({ target: { value: '8443' } })
    await nextTick()
    api.getAccessJob.mockResolvedValueOnce({
      ...accessJob,
      kind: 'SCAN',
      candidates: [],
      hosts: [
        {
          candidateId: 'h1',
          host: '192.0.2.1',
          openPorts: [80],
          identityConfidence: 'PORT_OPEN_ONLY',
        },
      ],
      scannedTargets: 1,
      totalTargets: 1,
    })
    await setScanAddress(dialog, '起始 IP', '192.0.2.1')
    await setScanAddress(dialog, '结束 IP', '192.0.2.1')
    await click(dialog, '开始搜索')
    await settle()
    expect(api.createScanJob.mock.lastCall![0].ports).toEqual([80, 443, 8000, 8443])
    expect(dialog.props.width).toBe('min(1040px, calc(100vw - 32px))')
  })
})
