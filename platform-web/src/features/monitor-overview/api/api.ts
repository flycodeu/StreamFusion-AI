import { request } from '../../../api/client'
import { parseMonitorOverview, type MonitorOverview } from './types'

export async function getMonitorOverview(days: 7 | 14 = 7): Promise<MonitorOverview> {
  return (
    await request({
      path: '/monitor/overview',
      method: 'GET',
      params: { days },
      successStatus: 200,
      timeoutMs: 15000,
      decode: parseMonitorOverview,
    })
  ).data
}
