import { boolean, integer, list, object, optionalString, string } from '../../../api/parse'
import type { ServerSnapshot } from '../../server/api/types'
import { parseServerSnapshot } from '../../server/api/types'

export type SectionStatus = 'READY' | 'DEGRADED' | 'UNAVAILABLE' | 'DENIED'
export type OverallStatus = 'HEALTHY' | 'DEGRADED' | 'UNAVAILABLE'

export interface OverviewSection<T> {
  authorized: boolean
  status: SectionStatus
  reasonCode: string | null
  data: T | null
}

export interface NameCount {
  name: string
  count: number
}

export interface ResourceTrendPoint {
  sampledAt: string
  hostCpuPercent: number | null
  hostMemoryPercent: number | null
  jvmCpuPercent: number | null
  jvmHeapPercent: number | null
}

export interface ServiceSummary {
  total: number
  healthy: number
  unhealthy: number
  notConfigured: number
}

export interface SystemOverview extends ServerSnapshot {
  serviceSummary: ServiceSummary
  resourceTrend: ResourceTrendPoint[]
}

export interface PreviewCapacityOverview {
  maxSessions: number
  occupiedSessions: number
  closingSessions: number
  maxTranscodes: number
  occupiedTranscodes: number | null
  transcodesAvailable: boolean
  observedAt: string | null
}

export interface PreviewNodeSummary {
  total: number
  localCount: number
  managedCount: number
  zlmDirectCount: number
  readyCount: number
  drainingCount: number
  abnormalCount: number
}

export interface PreviewNodeOverviewItem {
  nodeId: string
  name: string
  kind: string
  desiredMode: string
  actualState: string
  reasonCode: string | null
  viewers: number
  maxViewers: number
  transcodes: number
  maxTranscodes: number
  sources: number
  maxSources: number
  zlmVersion: string | null
  observedAt: string | null
}

export interface PreviewOverview {
  capacity: PreviewCapacityOverview
  nodeDetailsAuthorized: boolean
  nodeSummary: PreviewNodeSummary | null
  nodes: PreviewNodeOverviewItem[]
}

export interface StorageInstanceOverviewItem {
  instanceId: string
  name: string
  writeEnabled: boolean
  accessStatus: string
  freshness: string
  scopeCount: number
  isDefault: boolean
  logicalBytes: number | null
  visibleObjects: number | null
  checkedAt: string | null
}

export interface StorageOverview {
  instanceCount: number
  writableCount: number
  accessibleCount: number
  abnormalCount: number
  uncheckedCount: number
  scopeCount: number
  totalLogicalBytes: number
  totalVisibleObjects: number
  instances: StorageInstanceOverviewItem[]
}

export interface CameraLifecycleCounts {
  enabled: number
  disabled: number
  pendingAssignment: number
}

export interface CameraObservationCounts {
  layer: string
  accessible: number
  failed: number
  unsupported: number
  neverChecked: number
  latestObservedAt: string | null
}

export interface CameraOverview {
  scopedToUser: boolean
  deviceCount: number
  channelCount: number
  groupCount: number
  channelLifecycle: CameraLifecycleCounts
  observation: CameraObservationCounts
  brands: NameCount[]
  accessCategories: NameCount[]
}

export interface TodayOperations {
  total: number
  success: number
  failure: number
  denied: number
}

export interface DailyTrendPoint {
  date: string
  successCount: number
  failureCount: number
  deniedCount: number
  loginCount: number
}

export interface OperationFailureItem {
  id: string | null
  action: string
  targetType: string
  result: string
  reasonCode: string | null
  actorName: string | null
  createdAt: string | null
}

export interface OperationsOverview {
  todayOperations: TodayOperations
  todayLogins: number
  activeIpBlocks: number
  securityAlertCount: number | null
  dailyTrend: DailyTrendPoint[]
  topTargetTypes: NameCount[]
  recentFailures: OperationFailureItem[]
}

export interface UserStats {
  total: number
  enabled: number
  pendingPassword: number
  disabled: number
  locked: number
}

export interface PermissionStats {
  roleTotal: number | null
  roleEnabled: number | null
  enabledPageCount: number | null
  totalPageCount: number | null
  cameraScopeAccountCount: number | null
}

export interface OnlineUsersStats {
  status: string
  activeSessionCount: number | null
  distinctUserCount: number | null
  truncated: boolean
}

export interface GovernanceOverview {
  users: UserStats | null
  departmentCount: number | null
  permissions: PermissionStats | null
  onlineUsers: OnlineUsersStats | null
}

export interface MonitorOverview {
  generatedAt: string
  trendDays: number
  overallStatus: OverallStatus
  system: OverviewSection<SystemOverview>
  preview: OverviewSection<PreviewOverview>
  storage: OverviewSection<StorageOverview>
  camera: OverviewSection<CameraOverview>
  operations: OverviewSection<OperationsOverview>
  governance: OverviewSection<GovernanceOverview>
}

const sectionStatuses = new Set<SectionStatus>(['READY', 'DEGRADED', 'UNAVAILABLE', 'DENIED'])
const overallStatuses = new Set<OverallStatus>(['HEALTHY', 'DEGRADED', 'UNAVAILABLE'])

function optionalInteger(value: unknown): number | null {
  return value == null ? null : integer(value)
}

function percentage(value: unknown): number | null {
  if (value == null) return null
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0 || value > 100) {
    throw new Error('percentage')
  }
  return value
}

function parseNameCount(value: unknown): NameCount {
  const row = object(value)
  return {
    name: string(row.name),
    count: integer(row.count),
  }
}

function parseSection<T>(value: unknown, parseData: (raw: unknown) => T): OverviewSection<T> {
  const row = object(value)
  const status = string(row.status) as SectionStatus
  if (!sectionStatuses.has(status)) throw new Error('sectionStatus')
  const authorized = boolean(row.authorized)
  return {
    authorized,
    status,
    reasonCode: optionalString(row.reasonCode),
    data: row.data == null ? null : parseData(row.data),
  }
}

function parseSystemOverview(value: unknown): SystemOverview {
  const row = object(value)
  const base = parseServerSnapshot(row)
  const summary = object(row.serviceSummary)
  return {
    ...base,
    serviceSummary: {
      total: integer(summary.total),
      healthy: integer(summary.healthy),
      unhealthy: integer(summary.unhealthy),
      notConfigured: integer(summary.notConfigured),
    },
    resourceTrend: list(row.resourceTrend, (entry) => {
      const point = object(entry)
      return {
        sampledAt: string(point.sampledAt),
        hostCpuPercent: percentage(point.hostCpuPercent),
        hostMemoryPercent: percentage(point.hostMemoryPercent),
        jvmCpuPercent: percentage(point.jvmCpuPercent),
        jvmHeapPercent: percentage(point.jvmHeapPercent),
      }
    }),
  }
}

function parsePreviewOverview(value: unknown): PreviewOverview {
  const row = object(value)
  const cap = object(row.capacity)
  const summary = row.nodeSummary == null ? null : object(row.nodeSummary)
  return {
    capacity: {
      maxSessions: integer(cap.maxSessions),
      occupiedSessions: integer(cap.occupiedSessions),
      closingSessions: integer(cap.closingSessions),
      maxTranscodes: integer(cap.maxTranscodes),
      occupiedTranscodes: optionalInteger(cap.occupiedTranscodes),
      transcodesAvailable: boolean(cap.transcodesAvailable),
      observedAt: optionalString(cap.observedAt),
    },
    nodeDetailsAuthorized: boolean(row.nodeDetailsAuthorized),
    nodeSummary: summary && {
      total: integer(summary.total),
      localCount: integer(summary.localCount),
      managedCount: integer(summary.managedCount),
      zlmDirectCount: integer(summary.zlmDirectCount),
      readyCount: integer(summary.readyCount),
      drainingCount: integer(summary.drainingCount),
      abnormalCount: integer(summary.abnormalCount),
    },
    nodes: list(row.nodes, (entry) => {
      const item = object(entry)
      return {
        nodeId: string(item.nodeId),
        name: string(item.name),
        kind: string(item.kind),
        desiredMode: string(item.desiredMode),
        actualState: string(item.actualState),
        reasonCode: optionalString(item.reasonCode),
        viewers: integer(item.viewers),
        maxViewers: integer(item.maxViewers),
        transcodes: integer(item.transcodes),
        maxTranscodes: integer(item.maxTranscodes),
        sources: integer(item.sources),
        maxSources: integer(item.maxSources),
        zlmVersion: optionalString(item.zlmVersion),
        observedAt: optionalString(item.observedAt),
      }
    }),
  }
}

function parseStorageOverview(value: unknown): StorageOverview {
  const row = object(value)
  return {
    instanceCount: integer(row.instanceCount),
    writableCount: integer(row.writableCount),
    accessibleCount: integer(row.accessibleCount),
    abnormalCount: integer(row.abnormalCount),
    uncheckedCount: integer(row.uncheckedCount),
    scopeCount: integer(row.scopeCount),
    totalLogicalBytes: integer(row.totalLogicalBytes),
    totalVisibleObjects: integer(row.totalVisibleObjects),
    instances: list(row.instances, (entry) => {
      const item = object(entry)
      return {
        instanceId: string(item.instanceId),
        name: string(item.name),
        writeEnabled: boolean(item.writeEnabled),
        accessStatus: string(item.accessStatus),
        freshness: string(item.freshness),
        scopeCount: integer(item.scopeCount),
        isDefault: boolean(item.isDefault),
        logicalBytes: optionalInteger(item.logicalBytes),
        visibleObjects: optionalInteger(item.visibleObjects),
        checkedAt: optionalString(item.checkedAt),
      }
    }),
  }
}

function parseCameraOverview(value: unknown): CameraOverview {
  const row = object(value)
  const lifecycle = object(row.channelLifecycle)
  const observation = object(row.observation)
  return {
    scopedToUser: boolean(row.scopedToUser),
    deviceCount: integer(row.deviceCount),
    channelCount: integer(row.channelCount),
    groupCount: integer(row.groupCount),
    channelLifecycle: {
      enabled: integer(lifecycle.enabled),
      disabled: integer(lifecycle.disabled),
      pendingAssignment: integer(lifecycle.pendingAssignment),
    },
    observation: {
      layer: string(observation.layer),
      accessible: integer(observation.accessible),
      failed: integer(observation.failed),
      unsupported: integer(observation.unsupported),
      neverChecked: integer(observation.neverChecked),
      latestObservedAt: optionalString(observation.latestObservedAt),
    },
    brands: list(row.brands, parseNameCount),
    accessCategories: list(row.accessCategories, parseNameCount),
  }
}

function parseOperationsOverview(value: unknown): OperationsOverview {
  const row = object(value)
  const today = object(row.todayOperations)
  return {
    todayOperations: {
      total: integer(today.total),
      success: integer(today.success),
      failure: integer(today.failure),
      denied: integer(today.denied),
    },
    todayLogins: integer(row.todayLogins),
    activeIpBlocks: integer(row.activeIpBlocks),
    securityAlertCount: optionalInteger(row.securityAlertCount),
    dailyTrend: list(row.dailyTrend, (entry) => {
      const item = object(entry)
      return {
        date: string(item.date),
        successCount: integer(item.successCount),
        failureCount: integer(item.failureCount),
        deniedCount: integer(item.deniedCount),
        loginCount: integer(item.loginCount),
      }
    }),
    topTargetTypes: list(row.topTargetTypes, parseNameCount),
    recentFailures: list(row.recentFailures, (entry) => {
      const item = object(entry)
      return {
        id: optionalString(item.id),
        action: string(item.action),
        targetType: string(item.targetType),
        result: string(item.result),
        reasonCode: optionalString(item.reasonCode),
        actorName: optionalString(item.actorName),
        createdAt: optionalString(item.createdAt),
      }
    }),
  }
}

function parseGovernanceOverview(value: unknown): GovernanceOverview {
  const row = object(value)
  const users = row.users == null ? null : object(row.users)
  const permissions = row.permissions == null ? null : object(row.permissions)
  const onlineUsers = row.onlineUsers == null ? null : object(row.onlineUsers)
  return {
    users: users && {
      total: integer(users.total),
      enabled: integer(users.enabled),
      pendingPassword: integer(users.pendingPassword),
      disabled: integer(users.disabled),
      locked: integer(users.locked),
    },
    departmentCount: optionalInteger(row.departmentCount),
    permissions: permissions && {
      roleTotal: optionalInteger(permissions.roleTotal),
      roleEnabled: optionalInteger(permissions.roleEnabled),
      enabledPageCount: optionalInteger(permissions.enabledPageCount),
      totalPageCount: optionalInteger(permissions.totalPageCount),
      cameraScopeAccountCount: optionalInteger(permissions.cameraScopeAccountCount),
    },
    onlineUsers: onlineUsers && {
      status: string(onlineUsers.status),
      activeSessionCount: optionalInteger(onlineUsers.activeSessionCount),
      distinctUserCount: optionalInteger(onlineUsers.distinctUserCount),
      truncated: boolean(onlineUsers.truncated),
    },
  }
}

export function parseMonitorOverview(value: unknown): MonitorOverview {
  const row = object(value)
  const overallStatus = string(row.overallStatus) as OverallStatus
  if (!overallStatuses.has(overallStatus)) throw new Error('overallStatus')
  return {
    generatedAt: string(row.generatedAt),
    trendDays: integer(row.trendDays),
    overallStatus,
    system: parseSection(row.system, parseSystemOverview),
    preview: parseSection(row.preview, parsePreviewOverview),
    storage: parseSection(row.storage, parseStorageOverview),
    camera: parseSection(row.camera, parseCameraOverview),
    operations: parseSection(row.operations, parseOperationsOverview),
    governance: parseSection(row.governance, parseGovernanceOverview),
  }
}
