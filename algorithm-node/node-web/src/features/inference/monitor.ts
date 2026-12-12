import { computed, shallowRef, ref } from 'vue'
import { errorText, requestJson } from '../../api/client'

export interface Policy {
  version: number
  defaultLimit: number
  overrides: Record<string, number>
}
export interface Binding {
  bindingId: string
  inWindow: boolean
  frameTarget?: number
  frameObserved?: number
  targetFps: number
  trackFps: number
  actualFps: number
  expected: number
  observed: number
  replaced: number
  expired: number
  recentReplaced?: number
  recentExpired?: number
  failures: number
  noFrame: number
  lastObservedAt: string | null
  queueP95Ms: number | null
  inferenceP95Ms: number | null
}
interface Member {
  runId: string
  taskId: string
  actualState: string
  phase: string
  sampledAt: string | null
  bindings: Binding[]
}
export interface Instance {
  modelCode: string
  sha256: string
  provider: string | null
  limit: number
  occupied: number
  availableSlots: number
  waiting: number | null
  inFlight: number | null
  calls: number | null
  failures: number | null
  queueP95Ms: number | null
  inferenceP95Ms: number | null
  throughputFps: number | null
  loadCount: number | null
  runs: Member[]
}
interface RuntimeSnapshot {
  policy: Policy
  sampledAt: string
  occupied: number | null
  maxTasks: number | null
  availableSlots: number | null
  installedModels: string[]
  instances: Instance[]
}
interface Response {
  savedPolicy: Policy
  runtime: RuntimeSnapshot | null
  applied: boolean
  error: string | null
}
export interface Subscription {
  model: Instance
  member: Member
}
export const fmtMetric = (n: number | null | undefined) => n == null ? '—' : Number(n.toFixed(2))

export interface QueueNotice {
  summary: string
  advice: string
}

export function queueNotice(members: Member[], asOf?: string | null): QueueNotice | null {
  if (!asOf) return null
  const now = Date.parse(asOf)
  let replaced = 0
  let expired = 0
  for (const member of members) {
    if (member.actualState !== 'RUNNING' || member.phase !== 'OBSERVING' || !member.sampledAt) continue
    const age = now - Date.parse(member.sampledAt)
    if (!(age >= 0 && age < 60_000)) continue
    for (const binding of member.bindings) {
      if (!binding.inWindow) continue
      replaced += binding.recentReplaced ?? 0
      expired += binding.recentExpired ?? 0
    }
  }
  if (!replaced && !expired) return null
  return {
    summary: `近 60 秒采样替换 ${replaced} 次，过期 ${expired} 次`,
    advice: replaced
      ? '若持续出现替换，请降低采样频率或减少并发任务。'
      : '请核对观察时段和排队耗时。',
  }
}

function hasFrameProgress(b: Binding): b is Binding & { frameTarget: number; frameObserved: number } {
  return Number.isInteger(b.frameTarget) && Number.isInteger(b.frameObserved)
    && (b.frameTarget ?? 0) > 0 && (b.frameObserved ?? -1) >= 0
}

export function observationRatio(b: Binding): number {
  if (hasFrameProgress(b)) return b.frameObserved / b.frameTarget
  return b.expected ? b.observed / b.expected : 1
}

export function observationSummary(b: Binding): string {
  if (hasFrameProgress(b)) {
    const count = `${b.frameObserved} / ${b.frameTarget} 帧`
    if (b.frameObserved >= b.frameTarget) return `本轮 ${count} · 已达标，等待下一轮`
    return b.inWindow ? `本轮 ${count}` : `观察窗外 · 最近一轮 ${count}`
  }
  if (b.inWindow === false) return '观察窗外'
  return b.expected
    ? `实测 / 目标 ${fmtMetric(b.actualFps)} / ${b.targetFps} 帧/秒`
    : `待采样 · 目标 ${b.targetFps} 帧/秒`
}

export function observationTotals(b: Binding): string {
  const observed = `累计有效观察 ${b.observed} 帧`
  // Missing source slots and retries do not reduce a completed frame quota.
  if (hasFrameProgress(b)) return `${observed} · 采样目标 ${b.targetFps} 帧/秒`
  const missing = b.expired + b.failures + b.replaced + b.noFrame
  const pending = Math.max(0, b.expected - b.observed - missing)
  return `${observed} / 应采 ${b.expected} · 漏采 ${missing} · 待处理 ${pending}`
}

export function useInference() {
  const snapshot = shallowRef<RuntimeSnapshot | null>(null)
  const policy = shallowRef<Policy | null>(null)
  const warning = ref('')
  const applied = ref(false)
  const saving = ref(false)
  let sequence = 0

  const subscriptions = computed(() => {
    const byRun = new Map<string, Subscription[]>()
    for (const model of snapshot.value?.instances ?? []) {
      for (const member of model.runs) {
        const list = byRun.get(member.runId) ?? []
        list.push({ model, member })
        byRun.set(member.runId, list)
      }
    }
    return byRun
  })

  async function sync(change?: Policy) {
    if (saving.value) return
    const request = ++sequence
    saving.value = Boolean(change)
    try {
      const data = await requestJson<Response>('/node/api/inference/', {
        method: change ? 'POST' : 'GET',
        body: change,
        signal: AbortSignal.timeout(change ? 20000 : 10000),
      })
      if (request !== sequence) return
      policy.value = data.savedPolicy
      if (data.runtime) snapshot.value = data.runtime
      applied.value = data.applied
      warning.value = data.error || !data.runtime ? '暂时无法确认检测服务状态，请稍后刷新。' : ''
      return data
    } catch (err) {
      if (request !== sequence) return
      warning.value = errorText(err, change ? '未能保存推理配置，请核对设置。' : '暂时无法读取模型占用，请稍后刷新。',change?'write':'read')
      if (change) throw err
    } finally {
      if (request === sequence) saving.value = false
    }
  }
  return { snapshot, policy, applied, warning, subscriptions, saving, sync }
}
