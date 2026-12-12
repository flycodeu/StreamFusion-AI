import { expect, it, vi } from 'vitest'
import { allVisible } from './model'
import { getResult, searchResults } from './api'

const fixture = vi.hoisted(() => ({ rows: [] as Record<string, unknown>[] }))
vi.mock('../../../api/client', () => ({
  request: async <T>(opts: { path: string; decode: (value: unknown) => T }) => ({
    data: opts.decode(
      opts.path.endsWith('/search')
        ? { page: 1, size: 20, total: fixture.rows.length, items: fixture.rows }
        : fixture.rows[0],
    ),
  }),
}))

const event = '00000000-0000-4000-8000-000000000003'
const clip = {
  evidenceId: '00000000-0000-4000-8000-000000000004',
  state: 'READY',
  preMs: 1000,
  postMs: 2500,
  sizeBytes: 1024,
  url: '/api/algorithm/events/' + event + '/video',
}

function readClip(video: unknown, kind = 'ALARM') {
  fixture.rows = [
    {
      eventId: event,
      taskId: '1',
      cameraId: '2',
      taskName: '试验任务',
      cameraName: '东门',
      scenarioName: '烟火',
      scenarioCode: 'fire_smoke',
      resultKind: kind,
      runMode: 'PRODUCTION',
      observedAt: '2026-12-12T09:00:00',
      video,
    },
  ]
  return getResult(event)
}

it('仅解析告警事件的站内录像，独立处理已有、部分、缺失和历史无录像结果', async () => {
  expect((await readClip(clip)).video).toMatchObject(clip)
  const partial = { ...clip, state: 'PARTIAL', preMs: 0 }
  expect((await readClip(partial)).video).toMatchObject(partial)
  const missing = {
    ...clip,
    state: 'MISSING',
    preMs: 0,
    postMs: 0,
    sizeBytes: undefined,
    url: null,
  }
  expect((await readClip(missing)).video).toMatchObject({
    state: 'MISSING',
    sizeBytes: null,
    url: null,
  })
  expect((await readClip(undefined)).video).toBeNull()
  expect((await readClip(clip, 'RECOGNITION')).video).toBeNull()
})

it('事件详情与请求不一致时阻止加载其他告警的录像', async () => {
  await readClip(clip)
  await expect(getResult(clip.evidenceId)).rejects.toThrow('eventId')
})

it.each([
  { url: 'https://example.test/clip.mp4' },
  { url: clip.url.replace(event, clip.evidenceId) },
  { url: clip.url + '?source=other' },
  { state: 'MISSING' },
  { state: 'UNEXPECTED' },
  { postMs: -1 },
])('拒绝跨事件、站外及无效录像元数据 %o', async (change) => {
  await expect(readClip({ ...clip, ...change })).rejects.toThrow()
})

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

it('carries the real recognition type, trial mode and structured content independently of image delivery', async () => {
  const eventId = '00000000-0000-4000-8000-000000000002'
  const output = {
    schemaVersion: 7,
    data: { mark: '000731', segments: ['A07', '002'], values: [12, 34] },
  }
  fixture.rows = [
    {
      eventId,
      taskId: '1',
      cameraId: '11',
      cameraName: '东门',
      taskName: '核验',
      scenarioName: '喷码识别',
      scenarioCode: 'mark',
      resultKind: 'RECOGNITION',
      output,
      runMode: 'SHADOW',
      annotatedState: 'PENDING',
      observedAt: '2026-12-12T09:00:00',
    },
  ]
  const list = await searchResults({
    ...allVisible(),
    page: 1,
    size: 20,
    dateFrom: '2026-12-06',
    dateTo: '2026-12-12',
  })
  expect(list.items[0]).toMatchObject({ resultKind: 'RECOGNITION', runMode: 'SHADOW' })
  expect(list.items[0]).not.toHaveProperty('output')
  expect(await getResult(eventId)).toMatchObject({
    resultKind: 'RECOGNITION',
    runMode: 'SHADOW',
    output,
    annotatedImageUrl: null,
  })
  fixture.rows[0]!.resultKind = 'ALARM'
  delete fixture.rows[0]!.output
  expect(await getResult(eventId)).toMatchObject({ resultKind: 'ALARM', output: null })
  delete fixture.rows[0]!.resultKind
  expect((await getResult(eventId)).resultKind).toBeUndefined()
})
