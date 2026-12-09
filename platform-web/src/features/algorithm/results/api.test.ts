import { expect, it, vi } from 'vitest'
import { allVisible } from './model'
import { searchResults } from './api'

const fixture = vi.hoisted(() => ({ rows: [] as Record<string, unknown>[] }))
vi.mock('../../../api/client', () => ({
  request: async <T>(opts: { decode: (value: unknown) => T }) => ({
    data: opts.decode({ page: 1, size: 20, total: fixture.rows.length, items: fixture.rows }),
  }),
}))

it('keeps Shanghai observation time independent of browser zone and accepts UTC timestamps', async () => {
  fixture.rows = [
    {
      eventId: '00000000-0000-4000-8000-000000000001',
      taskId: '1',
      cameraId: '11',
      taskName: '任务',
      cameraName: '左一',
      scenarioName: '火焰',
      scenarioCode: 'fire',
      runMode: 'PRODUCTION',
      annotatedState: 'DISABLED',
      confidence: 0,
      observedAt: '2026-12-02T00:01:02.123456',
      receivedAt: '2026-12-01T16:02:00Z',
    },
  ]
  const page = await searchResults({
    ...allVisible(),
    page: 1,
    size: 20,
    dateFrom: '2026-12-02',
    dateTo: '2026-12-08',
  })
  expect(page.items[0]).toMatchObject({
    observedAt: '2026-12-02T00:01:02.123456+08:00',
    receivedAt: '2026-12-01T16:02:00Z',
    confidence: 0,
    annotatedImageUrl: null,
  })
})
