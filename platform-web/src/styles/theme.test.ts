import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  THEME_STORAGE_KEY,
  applyTheme,
  currentTheme,
  initTheme,
  readStoredTheme,
  setTheme,
  themeOptions,
} from './theme'

function createMemoryStorage() {
  const store = new Map<string, string>()
  return {
    getItem: (key: string) => store.get(key) ?? null,
    setItem: (key: string, value: string) => {
      store.set(key, String(value))
    },
    removeItem: (key: string) => {
      store.delete(key)
    },
    clear: () => {
      store.clear()
    },
  }
}

describe('theme state management', () => {
  let storage: ReturnType<typeof createMemoryStorage>
  let dataset: Record<string, string | undefined>
  let metaThemeColor: { content: string }
  let win: EventTarget

  beforeEach(() => {
    storage = createMemoryStorage()
    dataset = {}
    metaThemeColor = { content: '#2878e8' }
    win = new EventTarget()

    vi.stubGlobal('localStorage', storage)
    vi.stubGlobal('document', {
      documentElement: { dataset },
      querySelector: (selector: string) =>
        selector === 'meta[name="theme-color"]' ? metaThemeColor : null,
    })
    vi.stubGlobal('window', win)

    applyTheme('default')
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('provides default and industrial-blue options with default fallback', () => {
    expect(themeOptions.map((item) => item.id)).toEqual(['default', 'industrial-blue'])
    expect(readStoredTheme()).toBe('default')

    storage.setItem(THEME_STORAGE_KEY, 'unknown-theme')
    expect(initTheme()).toBe('default')
    expect(currentTheme.value).toBe('default')
    expect(dataset.theme).toBeUndefined()
  })

  it('switches to industrial-blue, persists selection, and updates meta theme-color', () => {
    setTheme('industrial-blue')
    expect(currentTheme.value).toBe('industrial-blue')
    expect(storage.getItem(THEME_STORAGE_KEY)).toBe('industrial-blue')
    expect(dataset.theme).toBe('industrial-blue')
    expect(metaThemeColor.content).toBe('#1d4ed8')

    setTheme('default')
    expect(currentTheme.value).toBe('default')
    expect(storage.getItem(THEME_STORAGE_KEY)).toBe('default')
    expect(dataset.theme).toBeUndefined()
    expect(metaThemeColor.content).toBe('#2878e8')
  })

  it('syncs theme updates across tabs via storage event', () => {
    initTheme()
    const event = Object.assign(new Event('storage'), {
      key: THEME_STORAGE_KEY,
      newValue: 'industrial-blue',
    })
    win.dispatchEvent(event)
    expect(currentTheme.value).toBe('industrial-blue')
    expect(dataset.theme).toBe('industrial-blue')
  })
})
