import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { PreviewChannel, PreviewLease } from '../api/types'
import { ApiRequestError } from '../../../lib/http/error'
import { watermarkText } from '../../../session/monitor'
import { createPreviewPlayer } from '../player/player'
import type { PlayerEvents, PreviewPlayer } from '../player/player'
import { usePreviewSlots } from './usePreviewSlots'

const hooks = vi.hoisted(() => ({ cleanup: [] as (() => void)[] }))
vi.mock('vue', async (original) => ({
  ...(await original<typeof import('vue')>()),
  onBeforeUnmount: (callback: () => void) => hooks.cleanup.push(callback),
}))
vi.mock('../player/player', () => ({ createPreviewPlayer: vi.fn() }))
const channel = (cameraId: string): PreviewChannel => ({
  channelId: cameraId,
  name: `通道${cameraId}`,
  deviceId: '1',
  deviceName: '相机',
  profiles: [
    {
      streamProfileId: cameraId,
      label: 'Main',
      usage: 'MAIN',
      enabled: true,
      configured: true,
      videoCodec: 'H264',
      width: null,
      height: null,
      frameRate: null,
      bitrateKbps: null,
    },
  ],
})
const lease: PreviewLease = {
  cameraId: '1',
  streamProfileId: '1',
  leaseId: 'lease-1',
  state: 'READY',
  reasonCode: null,
  expiresAt: null,
  videoCodec: 'H264',
  transcoded: false,
}
let players: PreviewPlayer[], callbacks: PlayerEvents[]
function media(audio = true, video = true): MediaStream {
  return {
    getAudioTracks: () => (audio ? [{ readyState: 'live' }] : []),
    getVideoTracks: () => (video ? [{ readyState: 'live' }] : []),
  } as unknown as MediaStream
}
beforeEach(() => {
  vi.useFakeTimers()
  players = []
  callbacks = []
  vi.stubGlobal(
    'HTMLVideoElement',
    class extends EventTarget {
      srcObject: MediaStream | null = null
      readyState = 2
      videoWidth = 1280
      videoHeight = 720
      muted = true
      play = vi.fn().mockResolvedValue(undefined)
    },
  )
  vi.stubGlobal('HTMLElement', class {})
  vi.mocked(createPreviewPlayer).mockImplementation((events) => {
    const player = {
      connect: vi.fn().mockResolvedValue(lease),
      recoverVideoError: vi.fn().mockResolvedValue(null),
      close: vi.fn().mockResolvedValue(undefined),
      stats: vi.fn().mockResolvedValue(null),
    }
    players.push(player)
    callbacks.push(events)
    return player
  })
})
afterEach(() => {
  for (const callback of hooks.cleanup.splice(0)) callback()
  vi.clearAllMocks()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})
describe('preview slot lifetime and first frame', () => {
  function deferConnections() {
    const pending: ((value: PreviewLease) => void)[] = []
    const create = vi.mocked(createPreviewPlayer).getMockImplementation()!
    vi.mocked(createPreviewPlayer).mockImplementation((events) => {
      const player = create(events)
      vi.mocked(player.connect).mockImplementation(
        () => new Promise((resolve) => pending.push(resolve)),
      )
      return player
    })
    return pending
  }

  it('starts all 64 slots in batches of at most four without sending queued requests', async () => {
    const pending = deferConnections()
    const preview = usePreviewSlots()
    const assignments = Array.from({ length: 64 }, (_, index) =>
      preview.assign(index, channel(String(index + 1)), 'MAIN'),
    )
    await vi.waitUntil(() => pending.length === 4)
    expect(
      players.slice(4).every((player) => vi.mocked(player.connect).mock.calls.length === 0),
    ).toBe(true)
    for (let index = 0; index < 64; index++) {
      await vi.waitUntil(() => pending.length > index)
      expect(pending.length - index).toBeLessThanOrEqual(4)
      pending[index]!(lease)
    }
    await Promise.all(assignments)
    expect(preview.slots.every((slot) => slot.lease?.leaseId === lease.leaseId)).toBe(true)
  })

  it('cancels a queued slot before opening a lease', async () => {
    const pending = deferConnections()
    const preview = usePreviewSlots()
    const assignments = Array.from({ length: 5 }, (_, index) =>
      preview.assign(index, channel(String(index + 1)), 'MAIN'),
    )
    await vi.waitUntil(() => pending.length === 4)
    await preview.stop(4)
    for (const resolve of pending) resolve(lease)
    await Promise.all(assignments)
    expect(players).toHaveLength(4)
    expect(preview.slots[4]!.state).toBe('EMPTY')
  })

  it('unmount cancels queued starts instead of draining them into new requests', async () => {
    const pending = deferConnections()
    const preview = usePreviewSlots()
    const assignments = Array.from({ length: 8 }, (_, index) =>
      preview.assign(index, channel(String(index + 1)), 'MAIN'),
    )
    await vi.waitUntil(() => pending.length === 4)
    for (const cleanup of hooks.cleanup.splice(0)) cleanup()
    for (const resolve of pending) resolve(lease)
    await Promise.all(assignments)
    expect(pending).toHaveLength(4)
    expect(
      players.slice(4).every((player) => vi.mocked(player.connect).mock.calls.length === 0),
    ).toBe(true)
  })

  it('keeps the playing stream attached across renders and repeated track events', async () => {
    const preview = usePreviewSlots(),
      video = new HTMLVideoElement(),
      stream = {} as MediaStream
    let attached: MediaStream | null = null
    const attach = vi.fn((value: MediaStream | null) => {
      attached = value
    })
    Object.defineProperty(video, 'srcObject', { get: () => attached, set: attach })
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]?.stream(stream)
    attach.mockClear()
    preview.setVideoRef(0, null)
    preview.setVideoRef(0, video)
    callbacks[0]?.stream(stream)
    await preview.sampleStats()
    preview.setVideoRef(0, video)
    expect(attach).not.toHaveBeenCalled()
    expect(video.srcObject).toBe(stream)
    await preview.stop(0)
    expect(video.srcObject).toBeNull()
  })
  it('releases hidden leases when shrinking eight by eight to four by four', async () => {
    const preview = usePreviewSlots()
    expect(preview.slots).toHaveLength(64)
    await preview.assign(0, channel('1'), 'MAIN')
    await preview.assign(63, channel('64'), 'MAIN')
    await preview.trim('16')
    expect(preview.slots[0]!.channel?.channelId).toBe('1')
    expect(preview.slots[63]!.state).toBe('EMPTY')
    expect(preview.slots[63]!.lease).toBeNull()
    expect(players[1]?.close).toHaveBeenCalled()
  })
  it('does not consider a successful media lease to be the first video frame', async () => {
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    expect(preview.slots[0]!.state).toBe('CONNECTING')
    await vi.advanceTimersByTimeAsync(20000)
    expect(preview.slots[0]!.state).toBe('ERROR')
    expect(preview.slots[0]!.error?.message).toContain('视频画面')
    expect(preview.slots[0]!.error).toMatchObject({
      code: 'FIRST_FRAME_TIMEOUT',
      leaseId: 'lease-1',
      cameraId: '1',
    })
    expect(players[0]?.close).toHaveBeenCalled()
  })
  it('acknowledges a browser video frame and removes its frame timeout', async () => {
    const preview = usePreviewSlots()
    preview.setVideoRef(0, new HTMLVideoElement())
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]?.stream(media())
    preview.firstFrame(0)
    expect(preview.slots[0]!.state).toBe('PLAYING')
    await vi.advanceTimersByTimeAsync(20000)
    expect(preview.slots[0]!.state).toBe('PLAYING')
  })
  it('ignores a stale assignment after an older player takes longer to close', async () => {
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    let release!: () => void
    vi.mocked(players[0]!.close).mockReturnValueOnce(
      new Promise<void>((resolve) => {
        release = resolve
      }),
    )
    const stale = preview.assign(0, channel('2'), 'MAIN')
    await preview.assign(0, channel('3'), 'MAIN')
    release()
    await stale
    expect(preview.slots[0]!.channel?.channelId).toBe('3')
    expect(players).toHaveLength(2)
    callbacks[0]?.failed('CONNECTION_FAILED')
    expect(preview.slots[0]!.state).toBe('CONNECTING')
  })
  it('does not let a late connection response resurrect a cleared slot', async () => {
    let resolve!: (lease: PreviewLease) => void
    vi.mocked(createPreviewPlayer).mockImplementationOnce((events) => {
      const player = {
        connect: vi.fn().mockReturnValue(
          new Promise<PreviewLease>((ready) => {
            resolve = ready
          }),
        ),
        close: vi.fn().mockResolvedValue(undefined),
        recoverVideoError: vi.fn().mockResolvedValue(null),
        stats: vi.fn().mockResolvedValue(null),
      }
      players.push(player)
      callbacks.push(events)
      return player
    })
    const preview = usePreviewSlots(),
      pending = preview.assign(0, channel('1'), 'MAIN')
    await vi.waitUntil(() => players.length === 1)
    await preview.stop(0)
    resolve(lease)
    await pending
    expect(preview.slots[0]!.state).toBe('EMPTY')
    expect(preview.slots[0]!.lease).toBeNull()
    callbacks[0]?.stream({} as MediaStream)
    preview.firstFrame(0)
    expect(preview.slots[0]!.state).toBe('EMPTY')
  })
  it('replaces a channel even when the old lease release fails', async () => {
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    vi.mocked(players[0]!.close).mockRejectedValueOnce(new Error('unconfirmed'))
    await preview.assign(0, channel('2'), 'MAIN')
    expect(preview.slots[0]).toMatchObject({
      channel: { channelId: '2' },
      state: 'CONNECTING',
      error: null,
    })
    expect(players[1]!.connect).toHaveBeenCalledOnce()
  })
  it('draws visible watermark with timestamp on exported snapshot when enabled and skips when empty', async () => {
    const frame = Uint8Array.from(
      atob(
        'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aFVUAAAAASUVORK5CYII=',
      ),
      (c) => c.charCodeAt(0),
    )
    const fillText = vi.fn()
    const fillRect = vi.fn()
    const tilePen = {
      font: '',
      measureText: (t: string) => ({ width: t.length * 8 }),
      translate: vi.fn(),
      rotate: vi.fn(),
      textAlign: '',
      textBaseline: '',
      lineWidth: 0,
      lineJoin: '',
      strokeStyle: '',
      fillStyle: '',
      strokeText: vi.fn(),
      fillText,
    }
    const canvas = {
      width: 320,
      height: 200,
      getContext: () => ({
        canvas: { width: 320, height: 200 },
        drawImage: vi.fn(),
        createPattern: () => ({}),
        save: vi.fn(),
        scale: vi.fn(),
        restore: vi.fn(),
        fillRect,
      }),
      toBlob: (cb: (blob: Blob) => void) => cb(new Blob([frame])),
    }
    const link = { click: vi.fn(), download: '', href: '' }
    vi.stubGlobal('document', {
      createElement: (tag: string) =>
        tag === 'canvas'
          ? fillText.mock.calls.length === -1
            ? null
            : canvas.getContext().canvas === undefined
              ? canvas
              : Object.assign({ getContext: () => tilePen }, canvas)
          : link,
    })
    let createCount = 0
    vi.stubGlobal('document', {
      createElement: (tag: string) => {
        if (tag === 'canvas') {
          createCount += 1
          return createCount === 1 ? canvas : { width: 0, height: 0, getContext: () => tilePen }
        }
        return link
      },
    })
    const createObjectURL = vi.fn<(blob: Blob) => string>().mockReturnValue('blob:watermark')
    vi.stubGlobal('URL', { createObjectURL, revokeObjectURL: vi.fn() })
    const preview = usePreviewSlots()
    preview.setVideoRef(0, new HTMLVideoElement())
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream(media())

    watermarkText.value = 'operator01 · 192.0.2.xxx'
    expect(await preview.snapshot(0)).toBe(true)
    expect(fillText).toHaveBeenCalledWith('operator01 · 192.0.2.xxx', 0, -9)
    expect(fillRect).toHaveBeenCalledOnce()
    expect(link.click).toHaveBeenCalledOnce()

    createCount = 0
    watermarkText.value = ''
    expect(await preview.snapshot(0)).toBe(true)
    expect(fillRect).toHaveBeenCalledOnce()
    expect(link.click).toHaveBeenCalledTimes(2)
  })
  it('does not download a snapshot completed after the slot was cleared', async () => {
    let finishBlob!: (blob: Blob) => void
    const click = vi.fn()
    const canvas = {
      width: 0,
      height: 0,
      getContext: vi.fn().mockReturnValue({ drawImage: vi.fn() }),
      toBlob: vi.fn((done: (blob: Blob) => void) => {
        finishBlob = done
      }),
    }
    const link = { click }
    vi.stubGlobal('document', {
      createElement: vi.fn().mockReturnValueOnce(canvas).mockReturnValueOnce(link),
    })
    vi.stubGlobal('URL', {
      createObjectURL: vi.fn().mockReturnValue('blob:snapshot'),
      revokeObjectURL: vi.fn(),
    })
    const preview = usePreviewSlots(),
      video = new HTMLVideoElement()
    Object.defineProperty(video, 'srcObject', { writable: true, value: null })
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    const stream = media()
    callbacks[0]?.stream(stream)
    const pending = preview.snapshot(0)
    await vi.waitFor(() => expect(canvas.toBlob).toHaveBeenCalledOnce())
    await preview.clearIdentity()
    finishBlob(new Blob(['stale']))
    expect(await pending).toBe(false)
    expect(click).not.toHaveBeenCalled()
  })
  it('does not let a queued playing event overwrite a failed connection', async () => {
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream({} as MediaStream)
    callbacks[0]!.failed('LEASE_EXPIRED')
    preview.firstFrame(0)
    expect(preview.slots[0]!.state).toBe('ERROR')
  })
  it('routes a current decoder error through bounded recovery and replaces its lease', async () => {
    const preview = usePreviewSlots(),
      video = new HTMLVideoElement()
    Object.defineProperty(video, 'error', { value: { code: 3 } })
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream(media())
    preview.firstFrame(0)
    vi.mocked(players[0]!.recoverVideoError).mockImplementationOnce(async () => {
      callbacks[0]!.state('CONNECTING')
      callbacks[0]!.stream(media())
      return { ...lease, leaseId: 'lease-2', transcoded: true }
    })
    video.dispatchEvent(new Event('error'))
    await vi.waitUntil(() => preview.slots[0]!.lease?.leaseId === 'lease-2')
    expect(players[0]!.recoverVideoError).toHaveBeenCalledWith(3)
    expect(preview.slots[0]!.state).toBe('CONNECTING')
    preview.firstFrame(0)
    await vi.advanceTimersByTimeAsync(20000)
    expect(preview.slots[0]!.state).toBe('PLAYING')
  })
  it('detaches an old video error listener and does not resurrect cleared recovery', async () => {
    const preview = usePreviewSlots(),
      video = new HTMLVideoElement()
    Object.defineProperty(video, 'error', { value: { code: 3 } })
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream({} as MediaStream)
    preview.setVideoRef(0, null)
    video.dispatchEvent(new Event('error'))
    expect(players[0]!.recoverVideoError).not.toHaveBeenCalled()
    preview.setVideoRef(0, video)
    let resolve!: (lease: PreviewLease) => void
    vi.mocked(players[0]!.recoverVideoError).mockReturnValueOnce(
      new Promise((ready) => {
        resolve = ready
      }),
    )
    video.dispatchEvent(new Event('error'))
    await preview.stop(0)
    resolve({ ...lease, leaseId: 'lease-2' })
    await Promise.resolve()
    expect(preview.slots[0]!.state).toBe('EMPTY')
    expect(preview.slots[0]!.lease).toBeNull()
  })
  it('does not ask the player to transcode on a first frame timeout', async () => {
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    await vi.advanceTimersByTimeAsync(20000)
    expect(players[0]!.recoverVideoError).not.toHaveBeenCalled()
    expect(players[0]!.close).toHaveBeenCalledOnce()
  })
  it('plays the selected profile while the previous release is pending and isolates other tiles', async () => {
    const preview = usePreviewSlots()
    const camera = channel('1')
    camera.profiles.push({ ...camera.profiles[0]!, streamProfileId: '2', usage: 'SUB' })
    preview.setVideoRef(0, new HTMLVideoElement())
    preview.setVideoRef(1, new HTMLVideoElement())
    await preview.assign(0, camera, 'MAIN')
    await preview.assign(1, channel('3'), 'MAIN')
    callbacks[1]!.stream(media())
    preview.firstFrame(1)
    await preview.toggleAudio(1)
    let rejectRelease!: (cause: Error) => void
    vi.mocked(players[0]!.close).mockReturnValueOnce(
      new Promise((_resolve, reject) => {
        rejectRelease = reject
      }),
    )
    await preview.switchProfile(0, '2')
    expect(players[2]!.connect).toHaveBeenCalledExactlyOnceWith({
      channelId: '1',
      profileId: '2',
      usage: 'SUB',
    })
    callbacks[2]!.stream(media())
    preview.firstFrame(0)
    rejectRelease(new Error('cleanup pending'))
    await Promise.resolve()
    callbacks[0]!.failed('LEASE_RELEASE_FAILED')
    expect(preview.slots[0]).toMatchObject({
      state: 'PLAYING',
      error: null,
      profile: { streamProfileId: '2' },
    })
    expect(preview.slots[1]).toMatchObject({ state: 'PLAYING', muted: false })
    expect(players[1]!.close).not.toHaveBeenCalled()
    await preview.switchProfile(0, '2')
    expect(players).toHaveLength(3)
  })
  it('applies only the last of two rapid profile changes and ignores late frames after close', async () => {
    const preview = usePreviewSlots()
    const camera = channel('1')
    camera.profiles.push({ ...camera.profiles[0]!, streamProfileId: '2', usage: 'SUB' })
    await preview.assign(0, camera, 'MAIN')
    const sub = preview.switchProfile(0, '2')
    const main = preview.switchProfile(0, '1')
    await Promise.all([sub, main])
    expect(players).toHaveLength(2)
    expect(players[1]!.connect).toHaveBeenCalledExactlyOnceWith({
      channelId: '1',
      profileId: '1',
      usage: 'MAIN',
    })
    expect(players[0]!.close).toHaveBeenCalledOnce()
    preview.stop(0)
    callbacks[1]!.stream(media())
    callbacks[1]!.lease?.(lease)
    expect(preview.slots[0]).toMatchObject({ state: 'EMPTY', lease: null, player: null })
  })
  it.each([false, true])(
    'retries a capacity-limited switch only if still selected (closed=%s)',
    async (close) => {
      const preview = usePreviewSlots()
      const camera = channel('1')
      camera.profiles.push({ ...camera.profiles[0]!, streamProfileId: '2', usage: 'SUB' })
      await preview.assign(0, camera, 'MAIN')
      let release!: () => void
      vi.mocked(players[0]!.close).mockReturnValueOnce(
        new Promise((done) => {
          release = done
        }),
      )
      const create = vi.mocked(createPreviewPlayer).getMockImplementation()!
      vi.mocked(createPreviewPlayer).mockImplementationOnce((events) => {
        const player = create(events)
        vi.mocked(player.connect).mockRejectedValueOnce(
          new ApiRequestError('PREVIEW_CAPACITY', '容量已满'),
        )
        return player
      })
      const switching = preview.switchProfile(0, '2')
      await vi.waitUntil(() => players.length === 2)
      if (close) preview.stop(0)
      release()
      await switching
      expect(players).toHaveLength(close ? 2 : 3)
      expect(preview.slots[0]!.state).toBe(close ? 'EMPTY' : 'CONNECTING')
      if (!close)
        expect(players[2]!.connect).toHaveBeenCalledExactlyOnceWith({
          channelId: '1',
          profileId: '2',
          usage: 'SUB',
        })
    },
  )
  it('sends one request per manual reconnect after a capacity denial without a lease', async () => {
    const preview = usePreviewSlots()
    const create = vi.mocked(createPreviewPlayer).getMockImplementation()!
    vi.mocked(createPreviewPlayer).mockImplementation((events) => {
      const player = create(events)
      vi.mocked(player.connect).mockRejectedValue(
        new ApiRequestError('PREVIEW_CAPACITY', '容量已满'),
      )
      return player
    })
    await preview.assign(0, channel('1'), 'MAIN')
    expect(preview.slots[0]).toMatchObject({ state: 'ERROR', lease: null })
    expect(players).toHaveLength(1)
    await preview.play(0)
    expect(players).toHaveLength(2)
    expect(preview.slots[0]!.state).toBe('ERROR')
  })
  it('clears a hidden tile while its viewer awaits backend cleanup', async () => {
    const preview = usePreviewSlots()
    await preview.assign(63, channel('64'), 'MAIN')
    vi.mocked(players[0]!.close).mockRejectedValueOnce(new Error('unconfirmed'))
    preview.trim('16')
    expect(preview.slots[63]).toMatchObject({
      state: 'EMPTY',
      error: null,
      channel: null,
      lease: null,
    })
    expect(players[0]!.close).toHaveBeenCalledOnce()
  })
  it('does not hide a newly assigned stream during an older layout cleanup', async () => {
    const preview = usePreviewSlots()
    await preview.assign(63, channel('64'), 'MAIN')
    let confirm!: () => void
    vi.mocked(players[0]!.close).mockReturnValueOnce(
      new Promise((resolve) => {
        confirm = resolve
      }),
    )
    preview.trim('16')
    await preview.assign(63, channel('65'), 'MAIN')
    confirm()
    await Promise.resolve()
    expect(preview.slots[63]!.channel?.channelId).toBe('65')
  })

  it('keeps the allocated lease and signaling trace when connection fails', async () => {
    const request = new ApiRequestError('SIGNAL_REJECTED', '信令被拒绝', {
      traceId: 'abcdef0123456789abcdef0123456789',
      timestamp: '2026-10-17T02:00:00Z',
    })
    vi.mocked(createPreviewPlayer).mockImplementationOnce((events) => ({
      connect: vi.fn().mockImplementation(async () => {
        events.lease?.(lease)
        throw request
      }),
      close: vi.fn().mockResolvedValue(undefined),
      recoverVideoError: vi.fn().mockResolvedValue(null),
      stats: vi.fn().mockResolvedValue(null),
    }))
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    expect(preview.slots[0]!.error).toMatchObject({
      code: 'SIGNAL_REJECTED',
      leaseId: 'lease-1',
      cameraId: '1',
      streamProfileId: '1',
      traceId: request.traceId,
      timestamp: request.timestamp,
    })
  })

  it('retains renewal diagnostics but ignores lease and error callbacks from the previous assignment', async () => {
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    const oldCallbacks = callbacks[0]!
    callbacks[0]!.failed(
      'LEASE_EXPIRED',
      new ApiRequestError('FORBIDDEN', '权限已变化', {
        traceId: 'abcdef0123456789abcdef0123456789',
        timestamp: '2026-10-17T02:00:00Z',
      }),
    )
    expect(preview.slots[0]!.error).toMatchObject({
      code: 'LEASE_EXPIRED',
      requestCode: 'FORBIDDEN',
      leaseId: 'lease-1',
      traceId: 'abcdef0123456789abcdef0123456789',
    })
    await preview.assign(0, channel('2'), 'MAIN')
    oldCallbacks.lease?.({ ...lease, leaseId: 'stale-lease' })
    oldCallbacks.failed(
      'LEASE_RELEASE_FAILED',
      new ApiRequestError('REQUEST_TIMEOUT', '旧请求超时'),
    )
    expect(preview.slots[0]!.error).toBeNull()
    expect(preview.slots[0]!.lease?.leaseId).toBe('lease-1')
    expect(preview.slots[0]!.channel?.channelId).toBe('2')
  })

  it('does not treat audio-only playing as a video frame or cancel the first-frame deadline', async () => {
    const preview = usePreviewSlots()
    const video = new HTMLVideoElement()
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream(media(true, false))
    expect(preview.slots[0]!.audio).toBe('AVAILABLE')
    preview.firstFrame(0)
    expect(preview.slots[0]!.state).toBe('CONNECTING')
    await vi.advanceTimersByTimeAsync(20000)
    expect(preview.slots[0]!.error?.code).toBe('FIRST_FRAME_TIMEOUT')
  })
  it('requires a presented video frame where requestVideoFrameCallback is supported', async () => {
    const preview = usePreviewSlots(),
      video = new HTMLVideoElement()
    let rendered!: VideoFrameRequestCallback
    video.requestVideoFrameCallback = vi.fn((callback) => {
      rendered = callback
      return 7
    })
    video.cancelVideoFrameCallback = vi.fn()
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream(media())
    preview.firstFrame(0)
    expect(preview.slots[0]!.state).toBe('CONNECTING')
    rendered(1, {} as VideoFrameCallbackMetadata)
    expect(preview.slots[0]!.state).toBe('PLAYING')
    await vi.advanceTimersByTimeAsync(20000)
    expect(preview.slots[0]!.state).toBe('PLAYING')
  })
  it('requires decoded video dimensions and detaches pending frame observers on close', async () => {
    const preview = usePreviewSlots(),
      video = new HTMLVideoElement()
    Object.defineProperty(video, 'videoWidth', { value: 0 })
    video.requestVideoFrameCallback = vi.fn().mockReturnValue(8)
    video.cancelVideoFrameCallback = vi.fn()
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream(media())
    preview.firstFrame(0, true)
    expect(preview.slots[0]!.state).toBe('CONNECTING')
    await preview.stop(0)
    expect(video.cancelVideoFrameCallback).toHaveBeenCalledWith(8)
  })
  it('starts muted, enables only one viewer locally and never creates a lease when toggling sound', async () => {
    const preview = usePreviewSlots(),
      first = new HTMLVideoElement(),
      second = new HTMLVideoElement()
    preview.setVideoRef(0, first)
    preview.setVideoRef(1, second)
    await preview.assign(0, channel('1'), 'MAIN')
    await preview.assign(1, channel('2'), 'MAIN')
    callbacks[0]!.stream(media())
    callbacks[1]!.stream(media())
    preview.firstFrame(0)
    preview.firstFrame(1)
    expect(first.muted).toBe(true)
    expect(second.muted).toBe(true)
    await preview.toggleAudio(0)
    expect(first.muted).toBe(false)
    await preview.toggleAudio(1)
    expect(first.muted).toBe(true)
    expect(second.muted).toBe(false)
    expect(createPreviewPlayer).toHaveBeenCalledTimes(2)
    expect(players[0]!.connect).toHaveBeenCalledOnce()
    expect(players[1]!.connect).toHaveBeenCalledOnce()
    await preview.stop(1)
    expect(second.muted).toBe(true)
  })
  it('keeps video playing on sound rejection and ignores a late rejection after another viewer is enabled', async () => {
    const preview = usePreviewSlots(),
      first = new HTMLVideoElement(),
      second = new HTMLVideoElement()
    preview.setVideoRef(0, first)
    preview.setVideoRef(1, second)
    await preview.assign(0, channel('1'), 'MAIN')
    await preview.assign(1, channel('2'), 'MAIN')
    callbacks[0]!.stream(media())
    callbacks[1]!.stream(media())
    preview.firstFrame(0)
    preview.firstFrame(1)
    vi.mocked(first.play).mockRejectedValueOnce(new Error('NotAllowedError'))
    await preview.toggleAudio(0)
    expect(preview.slots[0]).toMatchObject({ state: 'PLAYING', muted: true, audio: 'BLOCKED' })
    expect(first.play).toHaveBeenCalledTimes(2)
    let reject!: (reason: Error) => void
    vi.mocked(first.play).mockReturnValueOnce(
      new Promise((_resolve, failure) => {
        reject = failure
      }),
    )
    const pending = preview.toggleAudio(0)
    await preview.toggleAudio(1)
    reject(new Error('late rejection'))
    await pending
    expect(preview.slots[1]).toMatchObject({ state: 'PLAYING', muted: false, audio: 'AVAILABLE' })
    expect(second.muted).toBe(false)
  })
  it('mutes an ended audio track and preserves working video without reconnecting', async () => {
    const preview = usePreviewSlots(),
      video = new HTMLVideoElement()
    preview.setVideoRef(0, video)
    await preview.assign(0, channel('1'), 'MAIN')
    callbacks[0]!.stream(media())
    preview.firstFrame(0)
    await preview.toggleAudio(0)
    callbacks[0]!.stream(media(false))
    expect(preview.slots[0]).toMatchObject({ state: 'PLAYING', muted: true, audio: 'UNKNOWN' })
    expect(video.muted).toBe(true)
    expect(players[0]!.connect).toHaveBeenCalledOnce()
  })
  it('uses the exact stored profile in one connection and does not fall back when it no longer exists', async () => {
    const preview = usePreviewSlots(),
      target = channel('1')
    target.profiles.push({ ...target.profiles[0]!, streamProfileId: '2', usage: 'SUB' })
    await preview.assign(0, target, 'MAIN', '2')
    expect(players[0]!.connect).toHaveBeenCalledExactlyOnceWith({
      channelId: '1',
      profileId: '2',
      usage: 'SUB',
    })
    await preview.assign(1, target, 'MAIN', 'missing')
    expect(preview.slots[1]).toMatchObject({
      state: 'ERROR',
      profile: null,
      savedProfileId: 'missing',
      error: { code: 'PROFILE_UNAVAILABLE', streamProfileId: 'missing' },
    })
    expect(players).toHaveLength(1)
  })
  it('clears the previous identity and ignores late cleanup errors', async () => {
    const preview = usePreviewSlots()
    await preview.assign(0, channel('1'), 'MAIN')
    vi.mocked(players[0]!.close).mockRejectedValueOnce(new Error('unconfirmed'))
    const clearing = preview.clearIdentity()
    expect(preview.slots[0]).toMatchObject({
      channel: null,
      profile: null,
      lease: null,
      muted: true,
    })
    await clearing
    expect(preview.slots[0]).toMatchObject({ state: 'EMPTY', error: null, player: null })
    expect(players[0]!.close).toHaveBeenCalledOnce()
  })
})
