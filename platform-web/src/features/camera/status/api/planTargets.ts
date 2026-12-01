import {
  parseCameraAddress,
  parseDeviceStatus,
  type CameraAddress,
  type DeviceStatusSummary,
} from '../../device/api/types'
import { request } from '../../../../api/client'
import { boolean, id, integer, object, page, string } from '../../../../api/parse'

export interface TargetSelection {
  deviceId: string
  channelId: string
  streamProfileId: string
}

export interface PlanTarget {
  deviceId: string
  name: string
  reasonCode: string | null
  groupIds?: string[]
  channelId?: string | null
  channelName?: string | null
  streamProfileId?: string | null
  profileName?: string | null
  videoSupported?: boolean
}

export type TargetScope = (
  | { scope: 'PAGE'; deviceIds: string[] }
  | { scope: 'ALL' }
  | { scope: 'PLAN'; planId: string }
  | { scope: 'GROUPS'; groupIds: string[] }
) & { targetSelections?: TargetSelection[] }

export function parsePlanTargets(value: unknown) {
  const row = object(value)
  if (!Array.isArray(row.targets) || row.targets.length > 2000)
    throw new Error('plan target bounds')
  const targets = row.targets.map((value): PlanTarget => {
    const item = object(value),
      deviceId = id(item.deviceId)
    let groupIds: string[] | undefined
    if (item.groupIds != null) {
      if (!Array.isArray(item.groupIds) || item.groupIds.length > 10000)
        throw new Error('target groups')
      groupIds = item.groupIds.map(id)
    }
    return {
      deviceId,
      name: string(item.name),
      reasonCode: item.reasonCode == null ? null : string(item.reasonCode),
      groupIds,
      channelId: item.channelId == null ? null : id(item.channelId),
      channelName: item.channelName == null ? null : string(item.channelName),
      streamProfileId: item.streamProfileId == null ? null : id(item.streamProfileId),
      profileName: item.profileName == null ? null : string(item.profileName),
      videoSupported: item.videoSupported == null ? undefined : boolean(item.videoSupported),
    }
  })
  const limitExceeded = boolean(row.limitExceeded)
  if (
    targets.length > 2000 ||
    new Set(targets.map((item) => item.deviceId)).size !== targets.length ||
    (limitExceeded && targets.length > 0)
  )
    throw new Error('plan target bounds')
  const totalCount = row.totalCount == null ? undefined : integer(row.totalCount)
  if (totalCount != null && totalCount < 0) throw new Error('plan total count')
  return { targets, limitExceeded, ...(totalCount == null ? {} : { totalCount }) }
}

export async function inspectPlanTargets(scope: TargetScope) {
  return (
    await request({
      path: '/camera-status/plans/targets/preview',
      method: 'POST',
      body: scope,
      successStatus: 200,
      decode: parsePlanTargets,
    })
  ).data
}

export interface PatrolDevice {
  deviceId: string
  name: string
  groupIds: string[]
  accessAddress?: CameraAddress | null
  statusSummary?: DeviceStatusSummary | null
}

export async function getPatrolDevices(
  params: {
    page: number
    size: number
    name?: string
    groupId?: string
  },
  signal?: AbortSignal,
) {
  return (
    await request({
      path: '/camera-status/plans/targets/devices',
      method: 'GET',
      params,
      signal,
      successStatus: 200,
      decode: (value) =>
        page(value, (entry): PatrolDevice => {
          const row = object(entry)
          if (!Array.isArray(row.groupIds) || row.groupIds.length > 200)
            throw new Error('patrol device groups')
          return {
            deviceId: id(row.deviceId),
            name: string(row.name),
            groupIds: row.groupIds.map(id),
            accessAddress: parseCameraAddress(row.accessAddress),
            statusSummary: parseDeviceStatus(row.statusSummary),
          }
        }),
    })
  ).data
}
