import { request } from '../../api/client'
import {
  boolean,
  empty,
  integer,
  list,
  object,
  optionalString,
  page,
  string,
} from '../../api/parse'

const path = '/nodes/registry'

function optionalBoolean(value: unknown): boolean | null {
  return value === null || value === undefined ? null : boolean(value)
}

function optionalNumber(value: unknown): number | null {
  if (value === null || value === undefined) return null
  if (typeof value === 'number' && Number.isFinite(value)) return value
  return null
}

function optionalInt(value: unknown): number | null {
  return value === null || value === undefined ? null : integer(value)
}

function parseResources(raw: unknown) {
  if (raw == null) return null
  const r = object(raw)
  return {
    cpuPercent: optionalNumber(r.cpuPercent),
    cpuCores: optionalInt(r.cpuCores),
    memoryUsedMiB: optionalInt(r.memoryUsedMiB),
    memoryTotalMiB: optionalInt(r.memoryTotalMiB),
    memoryPercent: optionalNumber(r.memoryPercent),
    diskFreeMiB: optionalInt(r.diskFreeMiB),
    diskTotalMiB: optionalInt(r.diskTotalMiB),
    diskPercent: optionalNumber(r.diskPercent),
    gpuCount: optionalInt(r.gpuCount),
    gpuName: optionalString(r.gpuName),
    gpuPercent: optionalNumber(r.gpuPercent),
    vramUsedMiB: optionalInt(r.vramUsedMiB),
    vramTotalMiB: optionalInt(r.vramTotalMiB),
    vramPercent: optionalNumber(r.vramPercent),
    gpuTempC: optionalNumber(r.gpuTempC),
  }
}

function parseAssignmentCounts(raw: unknown) {
  if (raw == null) return null
  const a = object(raw)
  return {
    pendingSync: integer(a.pendingSync),
    accepted: integer(a.accepted),
    running: integer(a.running),
    revoking: integer(a.revoking),
    failed: integer(a.failed),
  }
}

function parseNode(raw: unknown) {
  const n = object(raw)
  const c = n.capability == null ? null : object(n.capability)
  const models =
    c?.models == null
      ? null
      : list(c.models, (m) => {
          const v = object(m)
          return {
            code: string(v.code),
            name: string(v.name),
            scenarios: list(v.scenarios, string),
          }
        })
  return {
    nodeId: string(n.nodeId),
    name: string(n.name),
    protocol: optionalString(n.protocol),
    host: optionalString(n.host),
    port: optionalInt(n.port),
    version: optionalString(n.version),
    tokenConfigured: boolean(n.tokenConfigured),
    tokenHint: optionalString(n.tokenHint),
    tokenUpdatedAt: optionalString(n.tokenUpdatedAt),
    lastProbeAt: optionalString(n.lastProbeAt),
    lastProbeOk: optionalBoolean(n.lastProbeOk),
    lastProbeMessage: optionalString(n.lastProbeMessage),
    maxTasks: optionalInt(n.maxTasks),
    schedulable: optionalString(n.schedulable) ?? 'ACTIVE',
    allowCredentialedStream: optionalBoolean(n.allowCredentialedStream) ?? true,
    remark: optionalString(n.remark),
    reportedName: optionalString(n.reportedName),
    instanceId: optionalString(n.instanceId),
    connectionState: string(n.connectionState),
    lastHeartbeatAt: optionalString(n.lastHeartbeatAt),
    reportedAt: optionalString(n.reportedAt),
    capabilityStale: boolean(n.capabilityStale),
    reportStatus: optionalString(n.reportStatus),
    scenarios: Object.entries(object(n.scenarios)).map(([code, rev]) => ({
      code,
      revision: string(rev),
    })),
    runtime: optionalString(c?.runtimeState),
    runtimeMode: optionalString(c?.runtimeMode),
    admissionStatus: optionalString(c?.admissionStatus),
    reportedMaxTasks: optionalInt(c?.maxTasks),
    resources: parseResources(c?.resources),
    models,
    runningTasks: optionalInt(c?.runningTasks),
    acceptedAssignments: integer(n.acceptedAssignments),
    assignmentCounts: parseAssignmentCounts(n.assignmentCounts),
  }
}

function parseProbeResult(raw: unknown) {
  const r = object(raw)
  return {
    reachable: boolean(r.reachable),
    httpStatus: r.httpStatus == null ? null : integer(r.httpStatus),
    service: optionalString(r.service),
    mode: optionalString(r.mode),
    latencyMs: r.latencyMs == null ? null : integer(r.latencyMs),
    message: string(r.message),
    probedAt: string(r.probedAt),
  }
}

function parseProvision(raw: unknown) {
  const r = object(raw)
  return {
    node: parseNode(r.node),
    accessToken: string(r.accessToken),
  }
}

function parseProbeResponse(raw: unknown) {
  const r = object(raw)
  return {
    node: parseNode(r.node),
    probe: parseProbeResult(r.probe),
  }
}

export type NodeResources = NonNullable<ReturnType<typeof parseResources>>
export type NodeAssignmentCounts = NonNullable<ReturnType<typeof parseAssignmentCounts>>
export type NodeRow = ReturnType<typeof parseNode>
export type NodeProbeResult = ReturnType<typeof parseProbeResult>
export type NodeProvision = ReturnType<typeof parseProvision>
export type NodeProbeResponse = ReturnType<typeof parseProbeResponse>

export interface NodeProfileInput {
  nodeId: string
  name: string
  protocol: 'http' | 'https'
  host: string
  port: number
  maxTasks?: number | null
  schedulable?: 'ACTIVE' | 'DRAINING' | 'DISABLED'
  allowCredentialedStream?: boolean
  remark: string | null
  version: string | null
}

export interface NodeProbeInput {
  protocol: 'http' | 'https'
  host: string
  port: number
}

export interface NodeQuery {
  page: number
  size: number
  keyword?: string
  state?: string
}

export const loadNodes = async (query: NodeQuery) => {
  const params: Record<string, string | number> = {
    page: query.page,
    size: query.size,
  }
  if (query.keyword?.trim()) params.keyword = query.keyword.trim()
  if (query.state?.trim()) params.state = query.state.trim()
  return (
    await request({
      path,
      method: 'GET',
      successStatus: 200,
      params,
      decode: (v) => page(v, parseNode),
    })
  ).data
}

export const createNode = async (input: NodeProfileInput) =>
  (
    await request({
      path,
      method: 'POST',
      successStatus: 201,
      body: input,
      decode: parseProvision,
    })
  ).data

export const updateNode = async (input: NodeProfileInput) =>
  (
    await request({
      path: `${path}/${encodeURIComponent(input.nodeId)}`,
      method: 'PUT',
      successStatus: 200,
      body: input,
      decode: parseNode,
    })
  ).data

export const deleteNode = async (nodeId: string) =>
  (
    await request({
      path: `${path}/${encodeURIComponent(nodeId)}`,
      method: 'DELETE',
      successStatus: 200,
      decode: empty,
    })
  ).data

export const rotateNodeToken = async (nodeId: string) =>
  (
    await request({
      path: `${path}/${encodeURIComponent(nodeId)}/token/rotate`,
      method: 'POST',
      successStatus: 200,
      decode: parseProvision,
    })
  ).data

export const probeNode = async (nodeId: string) =>
  (
    await request({
      path: `${path}/${encodeURIComponent(nodeId)}/probe`,
      method: 'POST',
      successStatus: 200,
      decode: parseProbeResponse,
    })
  ).data

export const probeNodeAddress = async (input: NodeProbeInput) =>
  (
    await request({
      path: `${path}/probe`,
      method: 'POST',
      successStatus: 200,
      body: input,
      decode: parseProbeResult,
    })
  ).data
