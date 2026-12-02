/**
 * API clients for preview cluster node inspection, registration, scheduling policy, and maintenance.
 */
import { request } from '../../../../api/client'
import { boolean, object, optionalString } from '../../../../api/parse'
import { ApiRequestError } from '../../../../lib/http/error'
import { previewReason } from '../../../../lib/media/previewReason'
import {
  parseCluster,
  parseMaintenance,
  parseNodeAction,
  parsePreviewNode,
  unwrapNodeAction,
  type PreviewNodeConnectionInput,
  type PreviewNodeStatus,
} from './types'

export async function getPreviewNode(signal?: AbortSignal) {
  return (
    await request({
      path: '/preview-node',
      method: 'GET',
      successStatus: 200,
      signal,
      decode: parsePreviewNode,
    })
  ).data
}

export async function previewNodeAction(
  action: 'check' | 'register' | 'reconcile',
  signal?: AbortSignal,
) {
  if (action === 'check')
    return (
      await request({
        path: '/preview-node/check',
        method: 'POST',
        successStatus: 200,
        timeoutMs: 10000,
        signal,
        decode: parsePreviewNode,
      })
    ).data
  return unwrapNodeAction(
    await request({
      path: `/preview-node/${action}`,
      method: 'POST',
      successStatus: 200,
      timeoutMs: 20000,
      signal,
      decode: parseNodeAction,
    }),
  )
}

export async function selectPreviewNode(mode: string, version: number) {
  return unwrapNodeAction(
    await request({
      path: '/preview-node/mode',
      method: 'PUT',
      body: { mode, version },
      successStatus: 200,
      timeoutMs: 10000,
      decode: parseNodeAction,
    }),
  )
}

export async function configurePreviewNode(input: PreviewNodeConnectionInput) {
  return unwrapNodeAction(
    await request({
      path: '/preview-node/connections',
      method: 'POST',
      body: input,
      successStatus: 200,
      timeoutMs: 10000,
      decode: parseNodeAction,
    }),
  )
}

export async function getPreviewNodes(signal?: AbortSignal) {
  return (
    await request({
      path: '/preview-node/nodes',
      method: 'GET',
      successStatus: 200,
      signal,
      decode: parseCluster,
    })
  ).data
}

export async function registerPreviewNode(nodeId: string) {
  return unwrapNodeAction(
    await request({
      path: `/preview-node/register?nodeId=${encodeURIComponent(nodeId)}`,
      method: 'POST',
      successStatus: 200,
      timeoutMs: 10000,
      decode: parseNodeAction,
    }),
  )
}

export async function savePreviewNode(node: PreviewNodeStatus) {
  const result = await request({
    path: `/preview-node/nodes/${encodeURIComponent(node.nodeId)}`,
    method: 'PUT',
    body: { mode: node.mode, version: node.version, priority: node.priority, budget: node.budget },
    successStatus: 200,
    timeoutMs: 10000,
    decode: (value) => {
      const row = object(value)
      return { applied: boolean(row.applied), reasonCode: optionalString(row.reasonCode) }
    },
  })
  if (!result.data.applied) {
    const code = result.data.reasonCode ?? 'NODE_CONFIGURATION_CHANGED'
    throw new ApiRequestError(code, previewReason(code), result.meta)
  }
}

export async function previewMaintenance(
  node: PreviewNodeStatus,
  action?: 'PREPARE' | 'RELEASE',
  permitId?: string,
) {
  const result = await request({
    path: `/preview-node/nodes/${encodeURIComponent(node.nodeId)}/maintenance`,
    method: action ? 'POST' : 'GET',
    body: action ? { action, permitId, version: node.version } : undefined,
    successStatus: 200,
    timeoutMs: 20000,
    decode: (value) => {
      const row = object(value)
      return {
        applied: boolean(row.applied),
        reasonCode: optionalString(row.reasonCode),
        maintenance: row.maintenance == null ? null : parseMaintenance(row.maintenance),
      }
    },
  })
  if (!result.data.applied || !result.data.maintenance) {
    const code = result.data.reasonCode ?? 'NODE_UNAVAILABLE'
    throw new ApiRequestError(code, previewReason(code), result.meta)
  }
  return result.data.maintenance
}
