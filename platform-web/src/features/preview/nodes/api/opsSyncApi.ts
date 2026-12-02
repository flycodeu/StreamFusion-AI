/**
 * API clients for Ops catalog listing, one-click import, and provenance synchronization.
 */
import { request } from '../../../../api/client'
import { boolean, object, optionalString } from '../../../../api/parse'
import { ApiRequestError } from '../../../../lib/http/error'
import { previewReason } from '../../../../lib/media/previewReason'
import {
  parseNodeAction,
  parseOpsPreviewInstances,
  parseOpsSyncReview,
  parseOpsZlmInstances,
  policyReceipt,
  requireApplied,
  unwrapNodeAction,
  type OpsSyncInput,
} from './types'

export async function synchronizeOpsNode(nodeId: string, input: OpsSyncInput, apply = false) {
  const result = await request({
    path: `/preview-node/nodes/${encodeURIComponent(nodeId)}/ops-sync${apply ? '' : '/check'}`,
    method: 'POST',
    body: input,
    successStatus: 200,
    timeoutMs: 35000,
    decode: (value) => {
      const row = object(value)
      return {
        applied: boolean(row.applied),
        reasonCode: optionalString(row.reasonCode),
        review: row.review == null ? null : parseOpsSyncReview(row.review),
      }
    },
  })
  if (!result.data.applied || !result.data.review) {
    const code = result.data.reasonCode ?? 'OPS_SYNC_REVIEW_REQUIRED'
    throw new ApiRequestError(code, previewReason(code), result.meta)
  }
  return result.data.review
}

export async function getOpsZlmInstances(signal?: AbortSignal) {
  return (
    await request({
      path: '/preview-node/ops-zlm-instances',
      method: 'GET',
      successStatus: 200,
      signal,
      decode: parseOpsZlmInstances,
    })
  ).data
}

export async function importOpsZlmInstance(instanceId: string, releaseId: string) {
  requireApplied(
    await request({
      path: '/preview-node/ops-zlm-import',
      method: 'POST',
      body: { instanceId, releaseId },
      successStatus: 200,
      timeoutMs: 30000,
      decode: policyReceipt,
    }),
  )
}

export async function getOpsPreviewInstances(signal?: AbortSignal) {
  return (
    await request({
      path: '/preview-node/ops-instances',
      method: 'GET',
      successStatus: 200,
      signal,
      decode: parseOpsPreviewInstances,
    })
  ).data
}

export async function importOpsPreviewInstance(instanceId: string, releaseId: string) {
  return unwrapNodeAction(
    await request({
      path: '/preview-node/ops-import',
      method: 'POST',
      body: { instanceId, releaseId },
      successStatus: 200,
      timeoutMs: 20000,
      decode: parseNodeAction,
    }),
  )
}
