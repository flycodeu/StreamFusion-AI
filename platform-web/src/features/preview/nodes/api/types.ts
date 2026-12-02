/**
 * Preview node, direct ZLM, and Ops handoff DTO parsers and response guards.
 */
import { boolean, integer, list, object, optionalString, string } from '../../../../api/parse'
import { ApiRequestError } from '../../../../lib/http/error'
import type { ApiResult } from '../../../../lib/http/types'
import { previewReason } from '../../../../lib/media/previewReason'

function resource(value: unknown) {
  const row = object(value)
  return {
    resourceId: string(row.resourceId),
    bootId: string(row.bootId),
    generation: integer(row.generation),
    state: string(row.state),
    expiresAt: integer(row.expiresAt),
    reasonCode: optionalString(row.reasonCode),
  }
}

export function parsePreviewNode(value: unknown) {
  const row = object(value),
    observed = row.observation == null ? null : object(row.observation)
  return {
    mode: string(row.mode),
    version: integer(row.version),
    nodeId: optionalString(row.nodeId),
    name: optionalString(row.name),
    controlUri: optionalString(row.controlUri),
    mediaAddress: optionalString(row.mediaAddress),
    desiredConfigVersion: optionalString(row.desiredConfigVersion),
    state: string(row.state),
    reasonCode: optionalString(row.reasonCode),
    observedAt: optionalString(row.observedAt),
    retainedViewers: integer(row.retainedViewers),
    registrationAvailable: boolean(row.registrationAvailable),
    observation:
      observed == null
        ? null
        : {
            nodeId: string(observed.nodeId),
            bootId: string(observed.bootId),
            version: string(observed.version),
            configVersion: string(observed.configVersion),
            state: string(observed.state),
            maxSessions: integer(observed.maxSessions),
            maxTranscodes: integer(observed.maxTranscodes),
            occupiedTranscodes: integer(observed.occupiedTranscodes),
            observedAt: integer(observed.observedAt),
            resources: list(observed.resources, resource),
          },
  }
}
export type PreviewNodeView = ReturnType<typeof parsePreviewNode>

export function parseNodeAction(value: unknown) {
  const row = object(value)
  return {
    applied: boolean(row.applied),
    reasonCode: optionalString(row.reasonCode),
    node: parsePreviewNode(row.node),
  }
}

export function unwrapNodeAction(result: ApiResult<ReturnType<typeof parseNodeAction>>) {
  if (!result.data.applied) {
    const code = /^[A-Z][A-Z0-9_]{0,79}$/.test(result.data.reasonCode ?? '')
      ? result.data.reasonCode!
      : 'NODE_UNAVAILABLE'
    throw new ApiRequestError(code, previewReason(code), result.meta)
  }
  return result.data.node
}

export function parseBudget(value: unknown) {
  const row = object(value)
  return {
    maxSources: integer(row.maxSources),
    maxViewers: integer(row.maxViewers),
    maxTranscodes: integer(row.maxTranscodes),
    maxStarting: integer(row.maxStarting),
    ingressKbps: integer(row.ingressKbps),
    egressKbps: integer(row.egressKbps),
    sourceUpperKbps: integer(row.sourceUpperKbps),
    outputUpperKbps: integer(row.outputUpperKbps),
  }
}

function loadPercent(value: unknown): number {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0 || value > 100)
    throw new Error('loadPercent')
  return value
}

function parseOpsSource(value: unknown) {
  const row = object(value)
  return {
    controllerId: string(row.controllerId),
    targetId: string(row.targetId),
    instanceId: string(row.instanceId),
    releaseId: string(row.releaseId),
    syncedAt: optionalString(row.syncedAt),
  }
}

function parseZlmLoad(value: unknown) {
  const row = object(value)
  const networkThreadCount = integer(row.networkThreadCount)
  const averageNetworkThreadLoadPercent = loadPercent(row.averageNetworkThreadLoadPercent)
  const peakNetworkThreadLoadPercent = loadPercent(row.peakNetworkThreadLoadPercent)
  const observedAt = string(row.observedAt)
  if (networkThreadCount < 1 || !Number.isFinite(Date.parse(observedAt))) throw new Error('zlmLoad')
  return {
    networkThreadCount,
    averageNetworkThreadLoadPercent,
    peakNetworkThreadLoadPercent,
    observedAt,
  }
}

export function parseCluster(value: unknown) {
  const root = object(value)
  return {
    nodes: list(root.nodes, (item) => {
      const row = object(item),
        used = object(row.usage)
      return {
        nodeId: string(row.nodeId),
        kind: optionalString(row.kind),
        name: string(row.name),
        mode: string(row.mode),
        version: integer(row.version),
        priority: integer(row.priority),
        budget: parseBudget(row.budget),
        usage: {
          sources: integer(used.sources),
          viewers: integer(used.viewers),
          transcodes: integer(used.transcodes),
          starting: integer(used.starting),
          ingressKbps: integer(used.ingressKbps),
          egressKbps: integer(used.egressKbps),
        },
        state: string(row.state),
        reasonCode: optionalString(row.reasonCode),
        observedAt: optionalString(row.observedAt),
        controlUri: optionalString(row.controlUri),
        zlmApiAddress: optionalString(row.zlmApiAddress),
        certificateSha256: optionalString(row.certificateSha256),
        mediaAddress: optionalString(row.mediaAddress),
        desiredConfigVersion: string(row.desiredConfigVersion),
        observation: row.observation == null ? null : object(row.observation),
        protection: row.protection == null ? null : object(row.protection),
        zlmLoad: row.zlmLoad == null ? null : parseZlmLoad(row.zlmLoad),
        opsSource: row.opsSource == null ? null : parseOpsSource(row.opsSource),
      }
    }),
    registrationOptions: list(root.registrationOptions, (item) => {
      const row = object(item)
      return { nodeId: string(row.nodeId), name: string(row.name) }
    }),
    directRegistrationAvailable:
      root.directRegistrationAvailable == null ? false : boolean(root.directRegistrationAvailable),
  }
}
export type PreviewCluster = ReturnType<typeof parseCluster>
export type PreviewNodeStatus = PreviewCluster['nodes'][number]
export type PreviewBudget = PreviewNodeStatus['budget']
export type PreviewNodeConnectionInput = {
  nodeId: string
  name: string
  controlUri: string
  certificateSha256: string
  mediaAddress: string
  version: number | null
}

export type DirectZlmInput = {
  name: string
  apiHost: string
  apiPort: number
  mediaAddress: string
  installPath: string | null
  secret: string
  priority: number
  budget: PreviewBudget
}

export function parseDirectZlmInstances(value: unknown) {
  const root = object(value)
  return {
    registrationAvailable: boolean(root.registrationAvailable),
    items: list(root.items, (item) => {
      const row = object(item),
        used = object(row.usage)
      return {
        nodeId: string(row.nodeId),
        name: string(row.name),
        apiHost: string(row.apiHost),
        apiPort: integer(row.apiPort),
        rtcPort: row.rtcPort == null ? null : integer(row.rtcPort),
        rtspPort: row.rtspPort == null ? null : integer(row.rtspPort),
        portsObservedAt: optionalString(row.portsObservedAt),
        zlmVersion: optionalString(row.zlmVersion),
        mediaAddress: string(row.mediaAddress),
        installPath: optionalString(row.installPath),
        mode: string(row.mode),
        version: integer(row.version),
        priority: integer(row.priority),
        budget: parseBudget(row.budget),
        usage: {
          sources: integer(used.sources),
          viewers: integer(used.viewers),
          transcodes: integer(used.transcodes),
          starting: integer(used.starting),
          ingressKbps: integer(used.ingressKbps),
          egressKbps: integer(used.egressKbps),
        },
        state: string(row.state),
        reasonCode: optionalString(row.reasonCode),
        observedAt: optionalString(row.observedAt),
      }
    }),
  }
}
export type DirectZlmInstances = ReturnType<typeof parseDirectZlmInstances>
export type DirectZlmInstance = DirectZlmInstances['items'][number]

export function policyReceipt(value: unknown) {
  const row = object(value)
  return { applied: boolean(row.applied), reasonCode: optionalString(row.reasonCode) }
}

export function requireApplied(result: ApiResult<ReturnType<typeof policyReceipt>>) {
  if (!result.data.applied) {
    const code = result.data.reasonCode ?? 'NODE_UNAVAILABLE'
    throw new ApiRequestError(code, previewReason(code), result.meta)
  }
}

export function parseOpsPreviewInstances(value: unknown) {
  const root = object(value)
  return {
    available: boolean(root.available),
    reasonCode: optionalString(root.reasonCode),
    items: list(root.items, (item) => {
      const row = object(item)
      return {
        instanceId: string(row.instanceId),
        controllerId: optionalString(row.controllerId),
        targetId: optionalString(row.targetId),
        name: string(row.name),
        targetName: string(row.targetName),
        targetAddress: string(row.targetAddress),
        installRoot: string(row.installRoot),
        releaseId: string(row.releaseId),
        nodeId: string(row.nodeId),
        controlUri: string(row.controlUri),
        mediaAddress: string(row.mediaAddress),
        maxSources: integer(row.maxSources),
        maxViewers: integer(row.maxViewers),
        maxTranscodes: integer(row.maxTranscodes),
      }
    }),
  }
}
export type OpsPreviewInstances = ReturnType<typeof parseOpsPreviewInstances>

export function parseOpsZlmInstances(value: unknown) {
  const root = object(value)
  return {
    available: boolean(root.available),
    reasonCode: optionalString(root.reasonCode),
    items: list(root.items, (item) => {
      const row = object(item)
      return {
        instanceId: string(row.instanceId),
        controllerId: optionalString(row.controllerId),
        targetId: optionalString(row.targetId),
        name: string(row.name),
        targetName: string(row.targetName),
        targetAddress: string(row.targetAddress),
        installRoot: string(row.installRoot),
        installPath: optionalString(row.installPath),
        releaseId: string(row.releaseId),
        apiUrl: string(row.apiUrl),
        mediaAddress: string(row.mediaAddress),
        apiPort: integer(row.apiPort),
        rtcPort: integer(row.rtcPort),
        maxSources: integer(row.maxSources),
        maxViewers: integer(row.maxViewers),
        maxTranscodes: integer(row.maxTranscodes),
      }
    }),
  }
}
export type OpsZlmInstances = ReturnType<typeof parseOpsZlmInstances>

export type OpsSyncInput = {
  controllerId: string
  targetId: string
  instanceId: string
  releaseId: string
  version: number
  digest?: string
}

export function parseOpsSyncReview(value: unknown) {
  const row = object(value)
  return {
    nodeId: string(row.nodeId),
    version: integer(row.version),
    previousSource: row.previousSource == null ? null : parseOpsSource(row.previousSource),
    candidateSource: parseOpsSource(row.candidateSource),
    previousConfigVersion: string(row.previousConfigVersion),
    candidateConfigVersion: string(row.candidateConfigVersion),
    previousName: string(row.previousName),
    candidateName: string(row.candidateName),
    previousInstallPath: optionalString(row.previousInstallPath),
    candidateInstallPath: optionalString(row.candidateInstallPath),
    retainedBudget: parseBudget(row.retainedBudget),
    candidateLimit: parseBudget(row.candidateLimit),
    credentialChanged: boolean(row.credentialChanged),
    digest: string(row.digest),
    checkedAt: string(row.checkedAt),
  }
}
export type OpsSyncReview = ReturnType<typeof parseOpsSyncReview>

export function parseMaintenance(value: unknown) {
  const row = object(value)
  return {
    state: string(row.state),
    nodeId: string(row.nodeId),
    permitId: optionalString(row.permitId),
    bootId: optionalString(row.bootId),
    configVersion: optionalString(row.configVersion),
    jobId: optionalString(row.jobId),
    expiresAt: integer(row.expiresAt),
  }
}
export type PreviewMaintenance = ReturnType<typeof parseMaintenance>
