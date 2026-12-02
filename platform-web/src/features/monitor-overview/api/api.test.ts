import { describe, expect, it, vi } from 'vitest'
import { isBusinessApiPath } from '../../../lib/http/path'
import { parseMonitorOverview } from './types'

const mockRequest = vi.hoisted(() => vi.fn())
vi.mock('../../../api/client', () => ({ request: mockRequest }))

import { getMonitorOverview } from './api'

function fullPayload() {
  return {
    generatedAt: '2026-12-01T12:00:00Z',
    trendDays: 7,
    overallStatus: 'HEALTHY',
    system: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        sampledAt: '2026-12-01T11:59:50Z',
        stale: false,
        state: 'READY',
        host: {
          os: 'Linux',
          architecture: 'amd64',
          processors: 8,
          cpuPercent: 24.5,
          memoryTotalBytes: 16_000_000_000,
          memoryUsedBytes: 8_000_000_000,
        },
        jvm: {
          javaVersion: '21.0.2',
          pid: '1024',
          cpuPercent: 4.2,
          heapUsedBytes: 256_000_000,
          heapMaxBytes: 1_024_000_000,
          nonHeapUsedBytes: 96_000_000,
          uptimeMillis: 3600_000,
          startedAt: '2026-12-01T11:00:00Z',
        },
        services: [
          {
            key: 'mysql',
            name: 'MySQL',
            host: '127.0.0.1',
            port: 3306,
            status: 'REACHABLE',
          },
        ],
        gpuStatus: 'UNAVAILABLE',
        gpus: [],
        serviceSummary: { total: 1, healthy: 1, unhealthy: 0, notConfigured: 0 },
        resourceTrend: [
          {
            sampledAt: '2026-12-01T11:59:50Z',
            hostCpuPercent: 24.5,
            hostMemoryPercent: 50.0,
            jvmCpuPercent: 4.2,
            jvmHeapPercent: 25.0,
          },
        ],
      },
    },
    preview: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        capacity: {
          maxSessions: 64,
          occupiedSessions: 4,
          closingSessions: 0,
          maxTranscodes: 64,
          occupiedTranscodes: 1,
          transcodesAvailable: true,
          observedAt: '2026-12-01T12:00:00Z',
        },
        nodeDetailsAuthorized: true,
        nodeSummary: {
          total: 2,
          localCount: 1,
          managedCount: 0,
          zlmDirectCount: 1,
          readyCount: 2,
          drainingCount: 0,
          abnormalCount: 0,
        },
        nodes: [
          {
            nodeId: 'local',
            name: '本机',
            kind: 'LOCAL',
            desiredMode: 'LOCAL',
            actualState: 'READY',
            reasonCode: null,
            viewers: 2,
            maxViewers: 32,
            transcodes: 1,
            maxTranscodes: 16,
            sources: 2,
            maxSources: 32,
            zlmVersion: null,
            observedAt: '2026-12-01T12:00:00Z',
          },
        ],
      },
    },
    storage: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        instanceCount: 1,
        writableCount: 1,
        accessibleCount: 1,
        abnormalCount: 0,
        uncheckedCount: 0,
        scopeCount: 2,
        totalLogicalBytes: 1073741824,
        totalVisibleObjects: 120,
        instances: [
          {
            instanceId: '101',
            name: '主图床',
            writeEnabled: true,
            accessStatus: 'ACCESSIBLE',
            freshness: 'FRESH',
            scopeCount: 2,
            isDefault: true,
            logicalBytes: 1073741824,
            visibleObjects: 120,
            checkedAt: '2026-12-01T11:55:00Z',
          },
        ],
      },
    },
    camera: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        scopedToUser: false,
        deviceCount: 10,
        channelCount: 12,
        groupCount: 3,
        channelLifecycle: { enabled: 10, disabled: 1, pendingAssignment: 1 },
        observation: {
          layer: 'CONTROL',
          accessible: 9,
          failed: 1,
          unsupported: 0,
          neverChecked: 2,
          latestObservedAt: '2026-12-01T11:50:00Z',
        },
        brands: [{ name: 'HIKVISION', count: 8 }],
        accessCategories: [{ name: 'DEVICE', count: 10 }],
      },
    },
    operations: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        todayOperations: { total: 18, success: 16, failure: 1, denied: 1 },
        todayLogins: 5,
        activeIpBlocks: 0,
        securityAlertCount: 0,
        dailyTrend: [
          {
            date: '2026-12-01',
            successCount: 16,
            failureCount: 1,
            deniedCount: 1,
            loginCount: 5,
          },
        ],
        topTargetTypes: [{ name: 'CAMERA', count: 9 }],
        recentFailures: [
          {
            id: '5001',
            action: 'CAMERA_CREATE',
            targetType: 'CAMERA',
            result: 'FAILURE',
            reasonCode: 'VALIDATION_ERROR',
            actorName: '管理员',
            createdAt: '2026-12-01T11:30:00Z',
          },
        ],
      },
    },
    governance: {
      authorized: true,
      status: 'READY',
      reasonCode: null,
      data: {
        users: { total: 6, enabled: 5, pendingPassword: 1, disabled: 0, locked: 0 },
        departmentCount: 3,
        permissions: {
          roleTotal: 4,
          roleEnabled: 4,
          enabledPageCount: 17,
          totalPageCount: 17,
          cameraScopeAccountCount: 3,
        },
        onlineUsers: {
          status: 'READY',
          activeSessionCount: 3,
          distinctUserCount: 2,
          truncated: false,
        },
      },
    },
  }
}

describe('parseMonitorOverview', () => {
  it('parses a complete super-admin overview payload', () => {
    const parsed = parseMonitorOverview(fullPayload())
    expect(parsed.overallStatus).toBe('HEALTHY')
    expect(parsed.trendDays).toBe(7)
    expect(parsed.system.data?.resourceTrend).toHaveLength(1)
    expect(parsed.preview.data?.nodes[0]?.desiredMode).toBe('LOCAL')
    expect(parsed.governance.data?.permissions?.enabledPageCount).toBe(17)
    expect(parsed.governance.data?.onlineUsers?.distinctUserCount).toBe(2)
  })

  it('parses trimmed and degraded sections safely', () => {
    const payload = fullPayload()
    payload.overallStatus = 'DEGRADED'
    payload.system = { authorized: false, status: 'DENIED', reasonCode: null, data: null } as never
    payload.storage = {
      authorized: true,
      status: 'UNAVAILABLE',
      reasonCode: 'SECTION_QUERY_FAILED',
      data: null,
    } as never
    const parsed = parseMonitorOverview(payload)
    expect(parsed.system.authorized).toBe(false)
    expect(parsed.system.data).toBeNull()
    expect(parsed.storage.status).toBe('UNAVAILABLE')
    expect(parsed.storage.reasonCode).toBe('SECTION_QUERY_FAILED')
  })

  it('rejects unknown statuses or out-of-range percentages', () => {
    const badStatus = fullPayload()
    badStatus.overallStatus = 'UNKNOWN'
    expect(() => parseMonitorOverview(badStatus)).toThrow('overallStatus')

    const badPct = fullPayload()
    badPct.system.data.resourceTrend[0].hostCpuPercent = 120
    expect(() => parseMonitorOverview(badPct)).toThrow('percentage')
  })

  it('passes canonical path and query params separately so the HTTP client accepts the request', async () => {
    const parsed = parseMonitorOverview(fullPayload())
    mockRequest.mockResolvedValueOnce({ data: parsed })

    await expect(getMonitorOverview(14)).resolves.toEqual(parsed)
    expect(mockRequest).toHaveBeenCalledWith(
      expect.objectContaining({
        path: '/monitor/overview',
        method: 'GET',
        params: { days: 14 },
        successStatus: 200,
      }),
    )
    expect(isBusinessApiPath('/monitor/overview')).toBe(true)
  })
})
