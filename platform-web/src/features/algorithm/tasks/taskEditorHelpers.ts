import {
  formatExtraValue,
  formatHitRule,
  numericParameters,
  resolveDefaults,
  type HitRule,
} from '../parameters'
import type { Binding, Scene } from './model'

export interface ValidationIssueItem {
  message: string
  actionLabel?: string
  action?: () => void
}

export interface DefaultChangeNotice {
  target: string
  before: string
  after: string
}

export interface ValidatedScenarioEffect {
  id: string
  params: Record<string, unknown>
  hitRule: string | null
  overlapFraction: unknown
}

export function regionModeLabel(b: Binding): string {
  if (b.regionMode === 'INHERIT') return '共用区域'
  if (b.regionMode === 'FULL') return '全画面'
  return b.regions.length ? `单独画区 (${b.regions.length})` : '待画区'
}

export function hasScenarioOverrides(b: Binding): boolean {
  return (
    b.confidence != null ||
    b.holdSeconds != null ||
    b.cooldownSeconds != null ||
    b.hitRule != null ||
    Object.keys(b.extraOverrides ?? {}).length > 0
  )
}

export function advancedOverrideCount(b: Binding): number {
  let count = 0
  if (b.trackFps !== 1) count += 1
  if (b.sampling) count += 1
  if (b.evidence) count += 1
  return count
}

export function scenarioSummary(b: Binding, scene?: Scene): string {
  const defaults = resolveDefaults(scene?.defaults)
  const parts: string[] = []
  const conf = b.confidence ?? defaults.confidence
  const hold = b.holdSeconds ?? defaults.holdSeconds
  if (conf != null) parts.push(`置信度 ${conf.toFixed(2)}`)
  if (hold != null) parts.push(`持续 ${hold}s`)
  parts.push(regionModeLabel(b))
  return parts.join(' · ')
}

export function formatParamValueForNotice(keyName: string, val: unknown): string {
  if (val == null) return '—'
  if (keyName === 'confidence' && typeof val === 'number') return val.toFixed(2)
  if ((keyName === 'holdSeconds' || keyName === 'cooldownSeconds') && typeof val === 'number')
    return `${val}s`
  return String(val)
}

export function buildPublishChangeNotices(
  draftScenarios: readonly Binding[],
  knownScenes: Readonly<Record<string, Scene>>,
  inheritedChanges: readonly string[],
  validatedScenarios: readonly ValidatedScenarioEffect[],
): DefaultChangeNotice[] {
  const notices: DefaultChangeNotice[] = inheritedChanges.map((change) => ({
    target: '相对上一发布版变更',
    before: '上一版配置',
    after: change,
  }))
  for (const current of validatedScenarios) {
    const b = draftScenarios.find((item) => item.taskScenarioId === current.id)
    if (!b) continue
    const sceneTitle = knownScenes[b.scenarioId]?.name || b.scenarioId
    const shown = resolveDefaults(knownScenes[b.scenarioId]?.defaults)
    for (const field of numericParameters) {
      const value = current.params[field.key] ?? null
      if (b[field.key] == null && shown[field.key] !== value) {
        notices.push({
          target: `${sceneTitle} · ${field.label}`,
          before: formatParamValueForNotice(field.key, shown[field.key]),
          after: formatParamValueForNotice(field.key, value),
        })
      }
    }
    const extras = new Map(shown.extras?.map((d) => [d.key, d]))
    const fields = new Set([...extras.keys(), ...Object.keys(current.params)])
    for (const k of fields) {
      if (numericParameters.some((f) => f.key === k) || b.extraOverrides?.[k] != null) continue
      const def = extras.get(k)
      const before = def?.defaultValue ?? null
      const after = current.params[k] ?? null
      if (before !== after) {
        notices.push({
          target: `${sceneTitle} · ${def?.label ?? k}`,
          before: def ? formatExtraValue(def.type, before) : String(before ?? '算法默认'),
          after: def
            ? formatExtraValue(def.type, after as string | number | boolean | null)
            : String(after ?? '算法默认'),
        })
      }
    }
    const hitRule = current.hitRule
    if (
      b.hitRule == null &&
      (shown.hitRule !== hitRule || shown.overlapFraction !== current.overlapFraction)
    ) {
      notices.push({
        target: `${sceneTitle} · 区域命中方式`,
        before: formatHitRule(shown.hitRule, shown.overlapFraction),
        after: formatHitRule(hitRule as HitRule | null, current.overlapFraction as number | null),
      })
    }
  }
  return notices
}
