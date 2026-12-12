import {
  formatExtraValue,
  formatHitRule,
  numericParameters,
  resolveDefaults,
  type HitRule,
} from '../parameters'
import type { Binding, Draft, Scene } from './model'
import { trackingWarning, type TrackingLookup } from './scenarioTracking'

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

export interface PublishReview {
  notices: DefaultChangeNotice[]
  trackingWarning: string
}

export interface ValidatedScenarioEffect {
  id: string
  params: Record<string, unknown>
  hitRule: string | null
  overlapFraction: unknown
}

export type StartupTarget = 'schedule' | 'more' | 'scenarios' | 'profile' | 'canvas' | 'evidence'

export function startupIssue(
  path: string,
  draft: Draft,
  scenes: Record<string, Scene>,
  validated: readonly ValidatedScenarioEffect[],
  locate: (target: StartupTarget, index?: number) => void,
): ValidationIssueItem {
  if (path === 'targetNodeId')
    return {
      message: '所选处理设备无法接收这项任务，请选择自动分配或更换设备。',
      actionLabel: '选择处理设备',
      action: () => locate('more'),
    }
  if (path === 'streamProfileId')
    return {
      message: '请选择用于检测的视频画质。',
      actionLabel: '选择画质',
      action: () => locate('profile'),
    }
  if (path === 'referenceFrame')
    return {
      message: '画面比例与画区时不同，请确认视频画质后重新画区。',
      actionLabel: '查看画面',
      action: () => locate('canvas'),
    }
  if (path === 'scenarios')
    return {
      message: '请至少添加一个可用的检测场景。',
      actionLabel: '添加场景',
      action: () => locate('scenarios'),
    }
  const match = /^scenarios\[(\d+)\](?:\.(.+))?$/.exec(path)
  const index = match ? Number(match[1]) : -1
  const binding = draft.scenarios[index]
  if (!binding) return { message: '请核对任务设置，仍无法启动时请联系管理员。' }
  const scene = scenes[binding.scenarioId]
  const name = scene?.name ? '「' + scene.name + '」' : '第 ' + (index + 1) + ' 个场景'
  if (match?.[2] === 'evidence') {
    return {
      message:
        name +
        '所在点位未授权告警录像。请将前后录像时长都设为 0 秒，或请超级管理员在「相机管理 → 通道基本资料」开启「允许告警录像」。',
      actionLabel: binding.evidence ? '调整场景录像' : '调整任务录像',
      action: () => locate('evidence', binding.evidence ? index : undefined),
    }
  }
  if (match?.[2] === 'holdSeconds') {
    if (draft.schedule.observeFrames != null)
      return {
        message:
          name +
          '的持续判定时间超过首帧到最后一帧的间隔，请增加单次帧数、缩短持续判定时间或改用时长。',
        actionLabel: '调整观察方式',
        action: () => locate('schedule'),
      }
    const hold =
      validated.find((row) => row.id === binding.taskScenarioId)?.params.holdSeconds ??
      binding.holdSeconds
    const duration = draft.schedule.observeSeconds ?? draft.schedule.timeoutSeconds
    const message =
      typeof hold === 'number' && duration != null && hold > duration
        ? name +
          '要求持续 ' +
          hold +
          ' 秒，每次只观察 ' +
          duration +
          ' 秒，还差 ' +
          (hold - duration) +
          ' 秒。'
        : name + '每次观察时间太短，无法判断目标是否持续出现。'
    return { message, actionLabel: '调整观察时间', action: () => locate('schedule') }
  }
  if (match?.[2] === 'sampling')
    return {
      message:
        name + '需要在超时或下一次观察开始前取得全部帧。请减少单次帧数、提高分析频率或改用时长。',
      actionLabel: '调整观察时间',
      action: () => locate('schedule'),
    }
  const label = scene?.defaults?.extras?.find((d) => d.key === match?.[2])?.label
  return {
    message:
      scene?.enabled === false
        ? name + '已停用，请更换可用场景。'
        : name + '的' + (label || '设置') + '无法使用，请修改后再启动。',
    actionLabel: '查看场景',
    action: () => locate('scenarios', index),
  }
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

export function buildPublishReview(
  draftScenarios: readonly Binding[],
  knownScenes: Readonly<Record<string, Scene>>,
  inheritedChanges: readonly string[],
  validatedScenarios: readonly ValidatedScenarioEffect[],
  tracking?: TrackingLookup,
): PublishReview {
  const warnings = new Map<string, Set<string>>()
  const notices: DefaultChangeNotice[] = inheritedChanges.map((change) => ({
    target: '相对上一发布版变更',
    before: '上一版配置',
    after: change,
  }))
  for (const current of validatedScenarios) {
    const b = draftScenarios.find((item) => item.taskScenarioId === current.id)
    if (!b) continue
    const scene = knownScenes[b.scenarioId]
    const sceneTitle = scene?.name || b.scenarioId
    const warning = trackingWarning(
      b,
      scene,
      tracking?.(scene?.scenarioCode),
      current.params.holdSeconds,
    )
    if (warning) {
      const titles = warnings.get(warning) ?? new Set<string>()
      warnings.set(warning, titles.add(sceneTitle))
    }
    const shown = resolveDefaults(scene?.defaults)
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
  return {
    notices,
    trackingWarning: [...warnings]
      .map(([message, titles]) => `${[...titles].join('、')} ${message}`)
      .join(' '),
  }
}
