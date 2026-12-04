import { sessionState } from '../../../session/state'
import { request } from '../../../api/client'
import { empty, id, page } from '../../../api/parse'
import {
  parseAnswer,
  parseLease,
  parsePreviewChannel,
  parsePreviewDevices,
  parseStats,
  parsePreviewCapacity,
} from './types'
import type { PreviewUsage } from './types'
import type { PreviewLease } from './types'
import type { ApiResult } from '../../../lib/http/types'
import { ApiRequestError } from '../../../lib/http/error'

export async function getPreviewCapacity(signal?: AbortSignal) {
  return (
    await request({
      path: '/preview/capacity',
      method: 'GET',
      successStatus: 200,
      timeoutMs: 10000,
      signal,
      decode: parsePreviewCapacity,
    })
  ).data
}

export function isUnknownPreviewReceipt(cause: unknown): boolean {
  return (
    cause instanceof ApiRequestError &&
    (cause.status === undefined || (cause.status >= 200 && cause.status < 300)) &&
    (cause.code === 'NETWORK_ERROR' ||
      cause.code === 'REQUEST_TIMEOUT' ||
      (cause.code === 'INVALID_RESPONSE' && cause.status === 201))
  )
}

function withLeaseReceipt(result: ApiResult<PreviewLease>): PreviewLease {
  const { status, traceId, timestamp } = result.meta
  return { ...result.data, receipt: { status, traceId, timestamp } }
}

export async function getPreviewDevices(
  params: { page: number; size: number; name?: string },
  signal?: AbortSignal,
) {
  return (
    await request({
      path: '/preview/devices',
      method: 'GET',
      params,
      successStatus: 200,
      timeoutMs: 15000,
      signal,
      decode: parsePreviewDevices,
    })
  ).data
}

export async function getPreviewDeviceChannels(
  deviceId: string,
  params: { page: number; size: number },
  signal?: AbortSignal,
) {
  return (
    await request({
      path: `/preview/devices/${id(deviceId)}/channels`,
      method: 'GET',
      params,
      successStatus: 200,
      timeoutMs: 15000,
      signal,
      decode: (value) => page(value, parsePreviewChannel),
    })
  ).data
}

export async function getPreviewChannel(channelId: string, signal?: AbortSignal) {
  return (
    await request({
      path: `/preview/channels/${id(channelId)}`,
      method: 'GET',
      successStatus: 200,
      timeoutMs: 15000,
      signal,
      decode: parsePreviewChannel,
    })
  ).data
}

export async function createPreviewLease(input: {
  clientRequestId: string
  channelId: string
  streamProfileId?: string
  usage?: PreviewUsage
  videoCodecs: string[]
}) {
  const epoch = sessionState.epoch
  const body = { ...input, videoCodecs: [...input.videoCodecs] }
  const create = () =>
    request({
      path: '/preview/leases',
      method: 'POST',
      body,
      successStatus: 201,
      timeoutMs: 25000,
      decode: parseLease,
    })
  try {
    return withLeaseReceipt(await create())
  } catch (cause) {
    if (sessionState.epoch !== epoch || !isUnknownPreviewReceipt(cause)) throw cause
    return withLeaseReceipt(await create())
  }
}
export async function exchangeWebRtc(leaseId: string, sdp: string) {
  return (
    await request({
      path: `/preview/leases/${encodeURIComponent(leaseId)}/webrtc`,
      method: 'POST',
      body: { sdp },
      successStatus: 200,
      timeoutMs: 15000,
      decode: parseAnswer,
    })
  ).data
}
export async function getPreviewStats(leaseId: string) {
  return (
    await request({
      path: `/preview/leases/${encodeURIComponent(leaseId)}/stats`,
      method: 'GET',
      successStatus: 200,
      timeoutMs: 10000,
      decode: parseStats,
    })
  ).data
}
export async function renewPreviewLease(leaseId: string) {
  return withLeaseReceipt(
    await request({
      path: `/preview/leases/${encodeURIComponent(leaseId)}/renew`,
      method: 'POST',
      successStatus: 200,
      timeoutMs: 10000,
      decode: parseLease,
    }),
  )
}
export async function deletePreviewLease(leaseId: string) {
  // Retry only this retired viewer. Replacing a tile uses a different lease.
  const epoch = sessionState.epoch
  const retryDelays = [500, 1500, 9000]
  for (let attempt = 0; ; attempt++) {
    try {
      await request({
        path: `/preview/leases/${encodeURIComponent(leaseId)}`,
        method: 'DELETE',
        successStatus: 200,
        timeoutMs: 15000,
        decode: empty,
      })
      return
    } catch (cause) {
      if (
        attempt >= retryDelays.length ||
        !(cause instanceof ApiRequestError) ||
        !(
          cause.code === 'NETWORK_ERROR' ||
          cause.code === 'REQUEST_TIMEOUT' ||
          (cause.code === 'INVALID_RESPONSE' && cause.status === 200) ||
          cause.status === 429 ||
          (cause.status !== undefined && cause.status >= 500)
        )
      )
        throw cause
      await new Promise((resolve) => globalThis.setTimeout(resolve, retryDelays[attempt]))
      if (sessionState.epoch !== epoch) throw cause
    }
  }
}
