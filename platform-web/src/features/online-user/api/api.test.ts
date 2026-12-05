import { beforeEach, describe, expect, it, vi } from 'vitest'
import { batchForceLogoutOnlineUsers, forceLogoutOnlineUser, getOnlineUsersPage } from './api'

const request = vi.hoisted(() => vi.fn())
vi.mock('../../../api/client', () => ({ request }))

describe('online-user api contract', () => {
  beforeEach(() => {
    request.mockReset()
  })

  it('decodes paged online user sessions cleanly', async () => {
    request.mockResolvedValue({
      data: {
        items: [
          {
            sessionRecordId: '9001',
            userId: '2',
            username: 'operator01',
            nickname: '运维员',
            userVersion: '3',
            isSuperAdmin: false,
            isCurrentUser: false,
            canForceLogout: true,
            departments: [{ id: '2002', name: '研发部门' }],
            sourceIp: '10.0.0.12',
            regionType: 'PRIVATE',
            region: '内网地址',
            browser: 'Chrome',
            os: 'Windows',
            loginAt: '2026-12-04T10:00:00Z',
            lastActivityAt: '2026-12-04T10:12:00Z',
            durationSeconds: 720,
          },
        ],
        page: 1,
        size: 20,
        total: 1,
      },
    })

    const result = await getOnlineUsersPage({ page: 1, size: 20, keyword: 'op' })
    expect(result.total).toBe(1)
    expect(result.items[0]?.username).toBe('operator01')
    expect(result.items[0]?.departments[0]?.name).toBe('研发部门')
  })

  it('sends If-Match version header on single force logout and parses batch response', async () => {
    request.mockResolvedValueOnce({ data: null }).mockResolvedValueOnce({
      data: {
        succeededUserIds: ['2'],
        failedItems: [{ userId: '1', code: 'PROTECTED_ACCOUNT', message: '受保护账号' }],
      },
    })

    await forceLogoutOnlineUser({ userId: '2', userVersion: '3' })
    expect(request).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({
        path: '/monitor/online-users/2/force-logout',
        method: 'POST',
        ifMatch: '"3"',
      }),
    )

    const batch = await batchForceLogoutOnlineUsers([
      { userId: '2', version: '3' },
      { userId: '1', version: '5' },
    ])
    expect(batch.succeededUserIds).toEqual(['2'])
    expect(batch.failedItems[0]?.code).toBe('PROTECTED_ACCOUNT')
  })
})
