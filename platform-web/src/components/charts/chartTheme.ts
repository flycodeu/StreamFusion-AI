/* global document, getComputedStyle */
import type { ThemeId } from '../../styles/theme'

export interface ChartPalette {
  primary: string
  primaryHover: string
  success: string
  warning: string
  danger: string
  textPrimary: string
  textRegular: string
  textSecondary: string
  textMuted: string
  surface: string
  border: string
  borderLight: string
}

const BASE_PALETTE: Omit<ChartPalette, 'primary' | 'primaryHover' | 'border'> = {
  success: '#059669',
  warning: '#d97706',
  danger: '#dc2626',
  textPrimary: '#0f172a',
  textRegular: '#334155',
  textSecondary: '#64748b',
  textMuted: '#94a3b8',
  surface: '#ffffff',
  borderLight: '#f1f5f9',
}

const FALLBACK_PALETTES: Record<ThemeId, ChartPalette> = {
  default: {
    ...BASE_PALETTE,
    primary: '#2563eb',
    primaryHover: '#3b82f6',
    border: '#e2e8f0',
  },
  'industrial-blue': {
    ...BASE_PALETTE,
    primary: '#1d4ed8',
    primaryHover: '#2563eb',
    border: '#dbe3ee',
  },
}

const TOKEN_VAR_MAP: ReadonlyArray<[keyof ChartPalette, string]> = [
  ['primary', '--sf-primary'],
  ['primaryHover', '--sf-primary-hover'],
  ['success', '--sf-success'],
  ['warning', '--sf-warning'],
  ['danger', '--sf-danger'],
  ['textPrimary', '--sf-text-primary'],
  ['textRegular', '--sf-text-regular'],
  ['textSecondary', '--sf-text-secondary'],
  ['textMuted', '--sf-text-muted'],
  ['surface', '--sf-surface'],
  ['border', '--sf-border'],
  ['borderLight', '--sf-border-light'],
]

export function readChartPalette(theme: ThemeId = 'default'): ChartPalette {
  const fallback = FALLBACK_PALETTES[theme] ?? FALLBACK_PALETTES.default
  if (typeof document === 'undefined' || typeof getComputedStyle !== 'function') {
    return { ...fallback }
  }
  const activeTheme = document.documentElement.dataset.theme
  const matchesDomTheme = (theme === 'default' && !activeTheme) || activeTheme === theme
  if (!matchesDomTheme) {
    return { ...fallback }
  }
  const styles = getComputedStyle(document.documentElement)
  const resolved: ChartPalette = { ...fallback }
  for (const [key, cssVar] of TOKEN_VAR_MAP) {
    const value = styles.getPropertyValue(cssVar).trim()
    if (value) {
      resolved[key] = value
    }
  }
  return resolved
}

export function hexToRgba(color: string, alpha: number): string {
  const trimmed = color.trim()
  const match = /^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$/.exec(trimmed)
  if (!match) return color
  const hex = match[1]
  const full =
    hex.length === 3
      ? hex
          .split('')
          .map((ch) => ch + ch)
          .join('')
      : hex
  const r = Number.parseInt(full.slice(0, 2), 16)
  const g = Number.parseInt(full.slice(2, 4), 16)
  const b = Number.parseInt(full.slice(4, 6), 16)
  return `rgba(${r}, ${g}, ${b}, ${alpha})`
}
