import { request } from '../../../api/client'
import { empty, page } from '../../../api/parse'
import type { Page } from '../../../api/parse'
import { parseBatchForceLogoutResult, parseOnlineUserItem } from './types'
import type { BatchForceLogoutResult, OnlineUserItem } from './types'

export async function getOnlineUsersPage(query: {
  page: number
  size: number
  keyword?: string
  sourceIp?: string
  regionType?: string
}): Promise<Page<OnlineUserItem>> {
  return (
    await request({
      path: '/monitor/online-users/page',
      method: 'GET',
      params: query,
      successStatus: 200,
      decode: (value) => page(value, parseOnlineUserItem),
    })
  ).data
}

export async function forceLogoutOnlineUser(item: {
  userId: string
  userVersion: string
}): Promise<void> {
  await request({
    path: `/monitor/online-users/${item.userId}/force-logout`,
    method: 'POST',
    ifMatch: `"${item.userVersion}"`,
    successStatus: 200,
    decode: empty,
  })
}

export async function batchForceLogoutOnlineUsers(
  items: Array<{ userId: string; version: string }>,
): Promise<BatchForceLogoutResult> {
  return (
    await request({
      path: '/monitor/online-users/batch-force-logout',
      method: 'POST',
      body: { items },
      successStatus: 200,
      decode: parseBatchForceLogoutResult,
    })
  ).data
}
