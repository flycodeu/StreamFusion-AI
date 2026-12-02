/**
 * API clients for managing dedicated ZLM preview instances and rotating secrets.
 */
import { request } from '../../../../api/client'
import {
  parseDirectZlmInstances,
  policyReceipt,
  requireApplied,
  type DirectZlmInput,
  type DirectZlmInstance,
} from './types'

export async function getDirectZlmInstances(signal?: AbortSignal) {
  return (
    await request({
      path: '/preview-node/zlm-instances',
      method: 'GET',
      successStatus: 200,
      signal,
      decode: parseDirectZlmInstances,
    })
  ).data
}

export async function createDirectZlmInstance(input: DirectZlmInput) {
  requireApplied(
    await request({
      path: '/preview-node/zlm-instances',
      method: 'POST',
      body: input,
      successStatus: 200,
      timeoutMs: 20000,
      decode: policyReceipt,
    }),
  )
}

export async function saveDirectZlmInstance(
  instance: DirectZlmInstance,
  changes: Partial<Pick<DirectZlmInstance, 'mode' | 'priority' | 'budget' | 'installPath'>>,
) {
  requireApplied(
    await request({
      path: `/preview-node/zlm-instances/${encodeURIComponent(instance.nodeId)}`,
      method: 'PUT',
      body: {
        mode: changes.mode ?? instance.mode,
        priority: changes.priority ?? instance.priority,
        budget: changes.budget ?? instance.budget,
        installPath: changes.installPath ?? instance.installPath,
        version: instance.version,
      },
      successStatus: 200,
      timeoutMs: 10000,
      decode: policyReceipt,
    }),
  )
}

export async function rotateDirectZlmSecret(instance: DirectZlmInstance, secret: string) {
  requireApplied(
    await request({
      path: `/preview-node/zlm-instances/${encodeURIComponent(instance.nodeId)}/credential`,
      method: 'PUT',
      body: { secret, version: instance.version },
      successStatus: 200,
      timeoutMs: 20000,
      decode: policyReceipt,
    }),
  )
}

export async function deleteDirectZlmInstance(instance: DirectZlmInstance) {
  requireApplied(
    await request({
      path: `/preview-node/zlm-instances/${encodeURIComponent(instance.nodeId)}?version=${instance.version}`,
      method: 'DELETE',
      successStatus: 200,
      timeoutMs: 10000,
      decode: policyReceipt,
    }),
  )
}
