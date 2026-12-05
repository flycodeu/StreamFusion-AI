import { request } from '../../../api/client'
import { parseHomeSummary } from './types'
import type { HomeSummary } from './types'

export async function getHomeSummary(signal?: AbortSignal): Promise<HomeSummary> {
  return (
    await request({
      path: '/home/summary',
      method: 'GET',
      signal,
      successStatus: 200,
      decode: parseHomeSummary,
    })
  ).data
}
