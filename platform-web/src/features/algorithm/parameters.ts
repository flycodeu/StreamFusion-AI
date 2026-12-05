import { object, optionalString } from '../../api/parse'

export type HitRule = 'CENTER' | 'BOTTOM_CENTER' | 'OVERLAP'
export type ExtraValue = number | string | boolean
export interface ExtraParameter {
  key: string
  label: string
  type: 'NUMBER' | 'BOOLEAN' | 'TEXT'
  defaultValue: ExtraValue | null
  min?: number | null
  max?: number | null
}
export interface Parameters {
  extras?: ExtraParameter[]
  confidence: number | null
  holdSeconds: number | null
  cooldownSeconds: number | null
  hitRule: HitRule | null
  overlapFraction: number | null
}
export interface SceneContract {
  parameterRevision: string | null
  defaults: Parameters | null
}
export const numericParameters = [
  { key: 'confidence', label: '置信度', min: 0.05, max: 0.99, step: 0.01 },
  { key: 'holdSeconds', label: '持续判定（秒）', min: 0, max: 86400, step: 1 },
  { key: 'cooldownSeconds', label: '告警冷却（秒）', min: 0, max: 86400, step: 1 },
] as const
export const initialValues = {
  confidence: 0.6,
  holdSeconds: 2,
  cooldownSeconds: 60,
  hitRule: 'CENTER',
} as const
export type ParameterKey = keyof typeof initialValues
export const emptyParameters = (): Parameters => ({
  confidence: null,
  holdSeconds: null,
  cooldownSeconds: null,
  hitRule: null,
  overlapFraction: null,
})
export const hitLabels: Record<HitRule, string> = {
  BOTTOM_CENTER: '脚底中心',
  CENTER: '目标中心',
  OVERLAP: '面积重合占比',
}

export const EXTRA_KEY_PATTERN = /^[a-z][A-Za-z0-9_]{0,63}$/

export const RESERVED_EXTRA_KEYS = new Set([
  'confidence',
  'holdSeconds',
  'cooldownSeconds',
  'hitRule',
  'overlapFraction',
  'constructor',
  'prototype',
])

export function formatDurationHint(seconds: number | null | undefined): string {
  if (seconds == null || !Number.isFinite(seconds)) return ''
  const total = Math.round(seconds)
  if (total === 0) return '立即触发'
  if (total < 60) return ''
  const hours = Math.floor(total / 3600)
  const mins = Math.floor((total % 3600) / 60)
  const secs = total % 60
  const parts: string[] = []
  if (hours > 0) parts.push(`${hours} 小时`)
  if (mins > 0) parts.push(`${mins} 分钟`)
  if (secs > 0 && hours === 0) parts.push(`${secs} 秒`)
  return parts.join(' ')
}

export function formatExtraValue(
  type: ExtraParameter['type'],
  value: ExtraValue | null | undefined,
): string {
  if (value == null || (type === 'TEXT' && value === '')) return '算法默认'
  if (type === 'BOOLEAN') return value ? '开' : '关'
  return String(value)
}

export function validateExtraParameters(definitions: ExtraParameter[]): Record<number, string> {
  const errors: Record<number, string> = {}
  const seenKeys = new Map<string, number>()

  definitions.forEach((def, index) => {
    const label = def.label.trim()
    const key = def.key.trim()
    if (!label) {
      errors[index] = '请填写显示名称。'
      return
    }
    if (!EXTRA_KEY_PATTERN.test(key)) {
      errors[index] = '参数编码须以小写字母开头，可包含字母、数字和下划线，最多 64 位。'
      return
    }
    if (RESERVED_EXTRA_KEYS.has(key)) {
      errors[index] = `参数编码「${key}」为系统保留字段，请更换编码。`
      return
    }
    if (seenKeys.has(key)) {
      errors[index] = `参数编码「${key}」与第 ${seenKeys.get(key)! + 1} 项重复。`
      return
    }
    seenKeys.set(key, index)

    if (def.type === 'NUMBER') {
      if (def.min != null && def.max != null && def.min > def.max) {
        errors[index] = '最小值不能大于最大值。'
        return
      }
      if (typeof def.defaultValue === 'number') {
        if (def.min != null && def.defaultValue < def.min) {
          errors[index] = `默认值不能小于最小值（${def.min}）。`
          return
        }
        if (def.max != null && def.defaultValue > def.max) {
          errors[index] = `默认值不能大于最大值（${def.max}）。`
          return
        }
      }
    }
  })

  return errors
}

export function resolveDefaults(defaults?: Parameters | null): Parameters {
  const hitRule = defaults?.hitRule ?? initialValues.hitRule
  return {
    ...(defaults?.extras?.length ? { extras: defaults.extras.map((d) => ({ ...d })) } : {}),
    confidence: defaults?.confidence ?? initialValues.confidence,
    holdSeconds: defaults?.holdSeconds ?? initialValues.holdSeconds,
    cooldownSeconds: defaults?.cooldownSeconds ?? initialValues.cooldownSeconds,
    hitRule,
    overlapFraction: hitRule === 'OVERLAP' ? (defaults?.overlapFraction ?? 0.5) : null,
  }
}

export function formatHitRule(
  rule: HitRule | null | undefined,
  overlapFraction?: number | null,
): string {
  if (!rule) return '—'
  if (rule === 'OVERLAP' && overlapFraction != null) {
    return `${hitLabels[rule]} ≥${Math.round(overlapFraction * 100)}%`
  }
  return hitLabels[rule]
}
export function parseContract(input: unknown): SceneContract {
  const r = object(input)
  const parameterRevision = optionalString(r.parameterRevision)
  if (!parameterRevision) return { parameterRevision, defaults: null }
  const d = object(r.defaults)
  function number(key: string) {
    const v = d[key]
    if (v == null) return null
    if (typeof v !== 'number' || !Number.isFinite(v)) throw new Error(key)
    return v
  }
  if (d.hitRule != null && (typeof d.hitRule !== 'string' || !Object.hasOwn(hitLabels, d.hitRule)))
    throw new Error('hitRule')
  return {
    parameterRevision,
    defaults: {
      ...(Array.isArray(d.extras)
        ? {
            extras: d.extras.map((item) => {
              const def = object(item)
              if (
                typeof def.key !== 'string' ||
                typeof def.label !== 'string' ||
                !['NUMBER', 'BOOLEAN', 'TEXT'].includes(String(def.type))
              )
                throw new Error('extras')
              return {
                key: def.key,
                label: def.label,
                type: def.type as ExtraParameter['type'],
                defaultValue: (def.defaultValue ?? null) as ExtraValue | null,
                min: def.min as number | null,
                max: def.max as number | null,
              }
            }),
          }
        : {}),
      confidence: number('confidence'),
      holdSeconds: number('holdSeconds'),
      cooldownSeconds: number('cooldownSeconds'),
      hitRule: (d.hitRule as HitRule | undefined) ?? null,
      overlapFraction: number('overlapFraction'),
    },
  }
}
