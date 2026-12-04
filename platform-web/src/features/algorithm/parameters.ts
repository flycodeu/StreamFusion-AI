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
