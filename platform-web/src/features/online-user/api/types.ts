import { boolean, id, integer, list, object, optionalString, string } from '../../../api/parse'
import { parseDepartmentOption } from '../../department/api/types'
import type { DepartmentOption } from '../../department/api/types'

export type RegionType =
  'LOOPBACK' | 'PRIVATE' | 'LINK_LOCAL' | 'LOCAL_NETWORK' | 'PUBLIC' | 'UNKNOWN'

export interface OnlineUserItem {
  sessionRecordId: string
  userId: string
  username: string
  nickname: string | null
  userVersion: string
  isSuperAdmin: boolean
  isCurrentUser: boolean
  canForceLogout: boolean
  departments: DepartmentOption[]
  sourceIp: string
  regionType: string
  region: string
  browser: string
  os: string
  loginAt: string
  lastActivityAt: string
  durationSeconds: number
}

export interface BatchForceLogoutFailedItem {
  userId: string
  code: string
  message: string
}

export interface BatchForceLogoutResult {
  succeededUserIds: string[]
  failedItems: BatchForceLogoutFailedItem[]
}

export function parseOnlineUserItem(value: unknown): OnlineUserItem {
  const row = object(value)
  const durationSeconds = integer(row.durationSeconds)
  if (durationSeconds < 0) throw new Error('durationSeconds')
  return {
    sessionRecordId: id(row.sessionRecordId),
    userId: id(row.userId),
    username: string(row.username),
    nickname: optionalString(row.nickname),
    userVersion: id(row.userVersion),
    isSuperAdmin: boolean(row.isSuperAdmin),
    isCurrentUser: boolean(row.isCurrentUser),
    canForceLogout: boolean(row.canForceLogout),
    departments: list(row.departments ?? [], parseDepartmentOption),
    sourceIp: string(row.sourceIp),
    regionType: string(row.regionType),
    region: string(row.region),
    browser: string(row.browser),
    os: string(row.os),
    loginAt: string(row.loginAt),
    lastActivityAt: string(row.lastActivityAt),
    durationSeconds,
  }
}

export function parseBatchForceLogoutResult(value: unknown): BatchForceLogoutResult {
  const row = object(value)
  return {
    succeededUserIds: list(row.succeededUserIds ?? [], id),
    failedItems: list(row.failedItems ?? [], (entry): BatchForceLogoutFailedItem => {
      const item = object(entry)
      return {
        userId: id(item.userId),
        code: string(item.code),
        message: string(item.message),
      }
    }),
  }
}
