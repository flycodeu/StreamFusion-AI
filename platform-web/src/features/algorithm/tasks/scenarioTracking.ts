import { resolveDefaults } from '../parameters'
import type { Binding, NodeOption, Scene } from './model'

export type TrackingRequirement = 'required' | 'optional' | 'mixed' | 'unknown'
export type TrackingLookup = (scenarioCode?: string) => TrackingRequirement

export function trackingLookup(
  nodes: readonly NodeOption[],
  targetId: string | null,
): TrackingLookup {
  const byScene = new Map<string, Set<boolean>>()
  let unknown = false
  for (const node of nodes) {
    if (!node.online || node.runtimeState === 'UNAVAILABLE') continue
    if (targetId ? node.id !== targetId : (node.schedulable ?? 'ACTIVE') !== 'ACTIVE') continue
    // Older nodes lack declarations. Populated catalogs only cover installed scenes.
    const declarations = Object.entries(node.scenarioTracking ?? {})
    if (!declarations.length) unknown = true
    for (const [code, required] of declarations) {
      if (typeof required !== 'boolean') {
        unknown = true
        continue
      }
      const values = byScene.get(code) ?? new Set<boolean>()
      byScene.set(code, values.add(required))
    }
  }
  return (code) => {
    const values = code && byScene.get(code)
    if (!values) return 'unknown'
    if (values.size > 1) return 'mixed'
    if (unknown) return 'unknown'
    return values.has(true) ? 'required' : 'optional'
  }
}

const advice = {
  required: '已关闭跟踪，仅画框，不会产生持续判定结果。',
  mixed: '处理设备对跟踪的要求不同。若分配到需要跟踪的设备，关闭跟踪后只能画框，无法持续判定。',
  unknown: '暂时无法确认处理设备的跟踪要求。若此场景需要跟踪，关闭跟踪后只能画框，无法持续判定。',
}

export function trackingWarning(
  binding: Binding,
  scene?: Scene,
  requirement: TrackingRequirement = 'unknown',
  validatedHold?: unknown,
): string {
  if (binding.trackFps !== 0 || requirement === 'optional') return ''
  const hold = validatedHold ?? binding.holdSeconds ?? resolveDefaults(scene?.defaults).holdSeconds
  if (typeof hold !== 'number' || hold <= 0) return ''
  return advice[requirement] + '可在高级选项中开启跟踪，或将持续判定设为 0 秒以启用单帧判定。'
}
