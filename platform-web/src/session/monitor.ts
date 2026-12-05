import { onScopeDispose, ref, watch } from 'vue'
import { request } from '../api/client'
import { parseDisplay } from '../features/watermark/api'
import { sessionState } from './state'

export const watermarkText = ref('')
export const watermarkChanged = 'sf-watermark-changed'

const watermarkChannelName = 'sf-watermark-change-v1'
let senderId = ''

function ownId(): string {
  return (senderId ||= crypto.randomUUID())
}

interface WatermarkSignal {
  version: 1
  sender: string
  id: string
}

function parseSignal(value: unknown): WatermarkSignal | null {
  if (!value || typeof value !== 'object') return null
  const row = value as Record<string, unknown>
  const validId = (id: unknown): id is string =>
    typeof id === 'string' && /^[a-f0-9-]{36}$/.test(id)
  if (row.version !== 1 || !validId(row.sender) || !validId(row.id)) return null
  return { version: 1, sender: row.sender, id: row.id }
}

export function notifyWatermarkChanged(): void {
  if (typeof window === 'undefined') return
  window.dispatchEvent(new Event(watermarkChanged))
  const signal: WatermarkSignal = { version: 1, sender: ownId(), id: crypto.randomUUID() }
  try {
    const channel = new BroadcastChannel(watermarkChannelName)
    try {
      channel.postMessage(signal)
    } finally {
      channel.close()
    }
  } catch {
    /* Storage fallback covers environments without BroadcastChannel. */
  }
  try {
    localStorage.setItem(watermarkChannelName, JSON.stringify(signal))
    localStorage.removeItem(watermarkChannelName)
  } catch {
    /* Ignore storage quota or private-mode restrictions. */
  }
}

/** The server's read-only endpoint does not renew the session's idle timeout. */
export function useSessionMonitor(): void {
  const stop = watch(
    [() => sessionState.me?.user.id, () => sessionState.epoch],
    ([userId], _, cleanup) => {
      watermarkText.value = ''
      if (!userId) return
      let active = true
      let timer: ReturnType<typeof setTimeout> | undefined
      let pending: AbortController | null = null
      let lastCheckedAt = 0
      let refreshQueued = false
      const seenSignals = new Set<string>()
      const check = async () => {
        if (!active || pending || document.visibilityState === 'hidden') return
        clearTimeout(timer)
        pending = new AbortController()
        try {
          const result = await request({
            params: { watermark: true },
            path: '/auth/session',
            method: 'GET',
            successStatus: 200,
            decode: parseDisplay,
            timeoutMs: 8000,
            signal: pending.signal,
          })
          if (active) {
            watermarkText.value = result.data.text
          }
          lastCheckedAt = Date.now()
        } catch {
          /* Auth failures use the shared redirect; connectivity failures retry quietly. */
        } finally {
          pending = null
          if (active) timer = setTimeout(() => void check(), refreshQueued ? 0 : 15_000)
          refreshQueued = false
        }
      }
      const resume = () => {
        if (lastCheckedAt > 0 && Date.now() - lastCheckedAt < 5_000) return
        void check()
      }
      const changed = () => {
        if (pending) refreshQueued = true
        else void check()
      }
      const receiveCrossTab = (value: unknown) => {
        const signal = parseSignal(value)
        if (!signal || signal.sender === ownId() || seenSignals.has(signal.id)) return
        seenSignals.add(signal.id)
        if (seenSignals.size > 32) seenSignals.delete(seenSignals.values().next().value!)
        changed()
      }
      const onStorage = (event: StorageEvent) => {
        if (event.key !== watermarkChannelName || !event.newValue || event.newValue.length > 512)
          return
        try {
          receiveCrossTab(JSON.parse(event.newValue))
        } catch {
          /* Ignore malformed storage values. */
        }
      }
      let channel: BroadcastChannel | undefined
      try {
        if (typeof BroadcastChannel !== 'undefined') {
          channel = new BroadcastChannel(watermarkChannelName)
          channel.onmessage = (event: MessageEvent<unknown>) => receiveCrossTab(event.data)
        }
      } catch {
        /* Storage event listener still delivers cross-tab updates. */
      }
      window.addEventListener(watermarkChanged, changed)
      window.addEventListener('storage', onStorage)
      document.addEventListener('visibilitychange', resume)
      window.addEventListener('focus', resume)
      void check()
      cleanup(() => {
        active = false
        window.removeEventListener(watermarkChanged, changed)
        window.removeEventListener('storage', onStorage)
        clearTimeout(timer)
        pending?.abort()
        document.removeEventListener('visibilitychange', resume)
        window.removeEventListener('focus', resume)
        if (channel) {
          channel.onmessage = null
          channel.close()
        }
      })
    },
    { immediate: true },
  )
  onScopeDispose(stop)
}
