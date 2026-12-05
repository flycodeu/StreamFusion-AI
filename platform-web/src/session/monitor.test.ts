import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, nextTick } from 'vue'
import type { EffectScope } from 'vue'
import { useSessionMonitor, watermarkChanged, watermarkText } from './monitor'
import { sessionState } from './state'
import type { AuthUser } from '../features/auth/api/types'

const request = vi.hoisted(() => vi.fn())
vi.mock('../api/client', () => ({ request }))
let scope: EffectScope
let page: EventTarget & { visibilityState: string }
let win: EventTarget

beforeEach(() => {
  vi.useFakeTimers()
  request.mockReset().mockResolvedValue({
    data: { text: 'operator · 192.0.2.xxx', version: '0' },
  })
  page = Object.assign(new EventTarget(), { visibilityState: 'visible' })
  win = new EventTarget()
  vi.stubGlobal('document', page)
  vi.stubGlobal('window', win)
  sessionState.me = { user: { id: '1' } } as AuthUser
  scope = effectScope()
})

afterEach(() => {
  scope.stop()
  sessionState.me = null
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('session monitor', () => {
  it('polls only while signed in and visible, then resumes on focus and watermark change events', async () => {
    scope.run(useSessionMonitor)
    await vi.advanceTimersByTimeAsync(1000)
    expect(watermarkText.value).toBe('operator · 192.0.2.xxx')
    expect(request).toHaveBeenCalledTimes(1)

    page.visibilityState = 'hidden'
    await vi.advanceTimersByTimeAsync(30000)
    expect(request).toHaveBeenCalledTimes(1)

    page.visibilityState = 'visible'
    page.dispatchEvent(new Event('visibilitychange'))
    await nextTick()
    expect(request).toHaveBeenCalledTimes(2)

    // Immediate duplicate focus right after visibilitychange check is coalesced within 5s window
    win.dispatchEvent(new Event('focus'))
    await nextTick()
    expect(request).toHaveBeenCalledTimes(2)

    win.dispatchEvent(new Event(watermarkChanged))
    await nextTick()
    expect(request).toHaveBeenCalledTimes(3)

    sessionState.me = null
    await nextTick()
    expect(watermarkText.value).toBe('')
    win.dispatchEvent(new Event('focus'))
    await vi.advanceTimersByTimeAsync(30000)
    expect(request).toHaveBeenCalledTimes(3)
  })

  it('never overlaps requests and aborts the old identity request on cleanup', async () => {
    request.mockReturnValue(new Promise(() => {}))
    scope.run(useSessionMonitor)
    win.dispatchEvent(new Event('focus'))
    win.dispatchEvent(new Event('focus'))
    await vi.advanceTimersByTimeAsync(30000)
    expect(request).toHaveBeenCalledTimes(1)
    const signal = request.mock.calls[0]![0].signal as AbortSignal
    sessionState.epoch++
    await nextTick()
    expect(signal.aborted).toBe(true)
    expect(watermarkText.value).toBe('')
    scope.stop()
    win.dispatchEvent(new Event('focus'))
    await vi.advanceTimersByTimeAsync(30000)
    expect(request).toHaveBeenCalledTimes(2)
  })
})
