/* global HTMLMetaElement, StorageEvent, document, localStorage, window */
import { readonly, ref } from 'vue'

export type ThemeId = 'default' | 'industrial-blue'

export interface ThemeOption {
  id: ThemeId
  name: string
  description: string
  topbarColor: string
  sidebarColor: string
  canvasColor: string
  accentColor: string
}

export const THEME_STORAGE_KEY = 'sf:ui:theme'

export const themeOptions: readonly ThemeOption[] = [
  {
    id: 'default',
    name: '默认浅色',
    description: '现代 Slate 浅色工作台',
    topbarColor: '#ffffff',
    sidebarColor: '#ffffff',
    canvasColor: '#f4f6f9',
    accentColor: '#2563eb',
  },
  {
    id: 'industrial-blue',
    name: '工业蓝',
    description: '深蓝工业侧栏与顶栏',
    topbarColor: '#1d4ed8',
    sidebarColor: '#132033',
    canvasColor: '#eef2f7',
    accentColor: '#1d4ed8',
  },
] as const

const themeState = ref<ThemeId>('default')
let boundTarget: typeof window | null = null

export const currentTheme = readonly(themeState)

export function isThemeId(value: unknown): value is ThemeId {
  return value === 'default' || value === 'industrial-blue'
}

export function readStoredTheme(): ThemeId {
  if (typeof localStorage === 'undefined') return 'default'
  try {
    const raw = localStorage.getItem(THEME_STORAGE_KEY)
    return isThemeId(raw) ? raw : 'default'
  } catch {
    return 'default'
  }
}

export function applyTheme(theme: ThemeId): ThemeId {
  const next = isThemeId(theme) ? theme : 'default'
  themeState.value = next
  if (typeof document !== 'undefined') {
    const root = document.documentElement
    if (next === 'default') {
      delete root.dataset.theme
    } else {
      root.dataset.theme = next
    }
    const meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')
    if (meta) {
      meta.content = next === 'industrial-blue' ? '#1d4ed8' : '#2878e8'
    }
  }
  return next
}

export function setTheme(theme: ThemeId): ThemeId {
  const next = applyTheme(theme)
  if (typeof localStorage !== 'undefined') {
    try {
      localStorage.setItem(THEME_STORAGE_KEY, next)
    } catch {
      // Ignore storage quota or private-mode restrictions.
    }
  }
  return next
}

function handleStorage(event: StorageEvent): void {
  if (event.key !== THEME_STORAGE_KEY) return
  applyTheme(isThemeId(event.newValue) ? event.newValue : 'default')
}

export function initTheme(): ThemeId {
  const next = applyTheme(readStoredTheme())
  if (typeof window !== 'undefined' && boundTarget !== window) {
    boundTarget?.removeEventListener('storage', handleStorage)
    window.addEventListener('storage', handleStorage)
    boundTarget = window
  }
  return next
}
