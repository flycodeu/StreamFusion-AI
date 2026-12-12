import type { Parameters } from '../parameters'
import type { PreviewProfile } from '../../preview/api/types'

export type Sampling = { mode: 'FPS' | 'EVERY_N_SECONDS'; value: number }
export type Region = { type: 'INCLUDE' | 'EXCLUDE'; points: Point[] }
export type Point = { x: number; y: number }
export type Resolution = { width: number; height: number }
export type Frame = { cameraId: string; streamProfileId: string; width: number; height: number }
export type Evidence = {
  saveRawImage: boolean
  saveAnnotatedImage: boolean
  preRecordSeconds: number
  postRecordSeconds: number
}
export interface Schedule {
  mode: 'CONTINUOUS' | 'PATROL' | 'INTERVAL'
  intervalSeconds: number | null
  observeSeconds: number | null
  observeFrames: number | null
  timeoutSeconds: number | null
  times: string[]
  shifts: { days: number[]; start: string; end: string }[]
  shutdowns: { start: string; end: string }[]
}
export interface Binding extends Parameters {
  extraOverrides?: Record<string, import('../parameters').ExtraValue>
  taskScenarioId: string
  scenarioId: string
  sampling: Sampling | null
  trackFps: number
  regionMode: 'INHERIT' | 'FULL' | 'CUSTOM'
  regions: Region[]
  evidence: Evidence | null
}
export interface Draft {
  automaticName?: boolean
  name: string
  cameraId: string
  streamProfileId: string | null
  targetNodeId: string | null
  runMode: 'SHADOW' | 'PRODUCTION'
  schedule: Schedule
  sampling: Sampling
  inferenceResolution: Resolution | null
  previewPolicy: 'OFF' | 'ON_DEMAND' | 'ALWAYS'
  evidence: Evidence
  referenceFrame: Frame | null
  defaultRegions: Region[]
  scenarios: Binding[]
}
export type Scene = {
  id: string
  name: string
  scenarioCode: string
  enabled: boolean
  defaults: Parameters | null
  parameterRevision: string | null
}
export type NodeOption = {
  id: string
  name: string
  online: boolean
  scenarioTracking?: Record<string, boolean> | null
  runningTasks?: number | null
  assignedTasks?: number
  maxTasks?: number | null
  schedulable?: string
  runtimeState?: string | null
  cpuPercent?: number | null
  memoryPercent?: number | null
  gpuPercent?: number | null
  vramPercent?: number | null
  admissionStatus?: string | null
}
export interface SourceHealth {
  sourceState: 'HEALTHY' | 'CONNECTING' | 'RECONNECTING' | 'FAILED' | 'UNKNOWN'
  reasonCode: string | null
  changedAt: string
  lastFrameAt: string | null
  lastObservedAt: string | null
  interruptedAt: string | null
  recoveredAt: string | null
  reportedAt: string
}
export type Task = {
  streamProfileId?: string | null
  previewPolicy?: Draft['previewPolicy'] | null
  id: string
  name: string
  cameraId: string
  cameraName: string
  version: string
  publishedVersion: string
  appliedVersion: string | null
  desiredState: string
  actualState: string
  reason: string | null
  sourceHealth?: SourceHealth | null
  observedAt: string | null
  scenarios?: string[]
  runMode?: string | null
  scheduleMode?: string | null
  inferenceResolution?: Resolution | null
}
export type Receipt = {
  operationId: string
  taskId: string
  version: string
  desiredState: string
  actualState: string
}
export type Run = {
  assignmentId: string
  epoch: number
  taskVersion: string
  nodeId: string
  state: string
  runId: string | null
  sha256: string
  startedAt: string | null
  stoppedAt: string | null
  reasonCode: string | null
  leaseUntil: string | null
}
export type TagTone = 'success' | 'warning' | 'danger' | 'info' | 'primary'

export const statusText: Record<string, string> = {
  DRAFT: '草稿',
  STOPPED: '已停止',
  RUNNING: '运行中',
  DELETED: '已删除',
  STARTING: '正在启动',
  PENDING_SYNC: '等待下发',
  REJECTED: '已被拒绝',
  FAILED: '运行失败',
  STOPPING: '正在停止',
  WAITING_NODE: '等待算力节点',
  LOST: '节点失联',
  LEASE_EXPIRED: '执行租约已到期',
  ACCEPTED: '节点已接收',
  REVOKING: '正在撤回',
}

export function statusLabel(state: string | null | undefined): string {
  if (!state) return '—'
  return statusText[state] ?? state
}

export function desiredStatusTag(state: string): TagTone {
  if (state === 'RUNNING') return 'success'
  if (state === 'STOPPED') return 'info'
  return 'warning'
}

export function actualStatusTag(state: string): TagTone {
  switch (state) {
    case 'RUNNING':
    case 'ACCEPTED':
      return 'success'
    case 'STARTING':
    case 'PENDING_SYNC':
    case 'WAITING_NODE':
    case 'STOPPING':
    case 'REVOKING':
      return 'warning'
    case 'REJECTED':
    case 'FAILED':
    case 'LOST':
    case 'LEASE_EXPIRED':
      return 'danger'
    default:
      return 'info'
  }
}

export const usageLabel: Record<string, string> = {
  MAIN: '主码流',
  SUB: '子码流',
  THIRD: '第三码流',
  CUSTOM: '自定义码流',
  UNKNOWN: '视频流',
}

export function formatProfileSummary(p: PreviewProfile): string {
  const parts = [
    p.label || usageLabel[p.usage] || p.usage,
    p.width && p.height ? `${p.width}×${p.height}` : null,
    p.frameRate ? `${p.frameRate} FPS` : null,
    p.videoCodec || null,
    p.bitrateKbps ? `${p.bitrateKbps} kbps` : null,
  ].filter(Boolean)
  const suffix = !p.enabled ? '（已停用）' : !p.configured ? '（未配置）' : ''
  return parts.join(' · ') + suffix
}

export interface ResolutionPreset {
  key: string
  label: string
  desc: string
  resolution: Resolution | null
}

export const resolutionPresets: ResolutionPreset[] = [
  { key: 'ORIGINAL', label: '原画质', desc: '按码流原始分辨率分析', resolution: null },
  {
    key: '640x360',
    label: '640 × 360',
    desc: '流畅 · 低算力',
    resolution: { width: 640, height: 360 },
  },
  {
    key: '960x540',
    label: '960 × 540',
    desc: '标清 · 均衡',
    resolution: { width: 960, height: 540 },
  },
  {
    key: '1280x720',
    label: '1280 × 720',
    desc: '高清 · 720p',
    resolution: { width: 1280, height: 720 },
  },
  {
    key: '1920x1080',
    label: '1920 × 1080',
    desc: '全高清 · 1080p',
    resolution: { width: 1920, height: 1080 },
  },
  {
    key: '2560x1440',
    label: '2560 × 1440',
    desc: '2K · 精细',
    resolution: { width: 2560, height: 1440 },
  },
]

export function resolutionPresetKey(r: Resolution | null | undefined): string {
  if (!r) return 'ORIGINAL'
  const matched = resolutionPresets.find(
    (p) => p.resolution && p.resolution.width === r.width && p.resolution.height === r.height,
  )
  return matched ? matched.key : 'CUSTOM'
}

export function formatResolution(
  r: Resolution | null | undefined,
  source?: { width?: number | null; height?: number | null } | null,
): string {
  if (r) return `${r.width} × ${r.height}`
  if (source?.width && source?.height) return `原画质（${source.width} × ${source.height}）`
  return '原画质'
}

export function scheduleModeLabel(mode: string | null | undefined): string {
  if (mode === 'CONTINUOUS') return '实时监控'
  if (mode === 'PATROL') return '定时轮巡'
  if (mode === 'INTERVAL') return '定点巡检'
  return '—'
}

export function runModeLabel(mode: string | null | undefined): string {
  if (mode === 'SHADOW') return '试运行'
  if (mode === 'PRODUCTION') return '正式运行'
  return '—'
}

export function recordingHint(evidence: Evidence): string {
  const { preRecordSeconds: before, postRecordSeconds: after } = evidence
  return before || after
    ? `录像设置为告警前 ${before} 秒、告警后 ${after} 秒。`
    : '告警录像已关闭。'
}

export function nextTimePoint(times: string[]): string | undefined {
  if (times.length >= 48) return
  const used = new Set(times.map((t) => t.slice(0, 5)))
  const slots = ['09:00', '12:00', '15:00', '18:00', '21:00']
  for (let hour = 0; hour < 24; hour++) {
    const hh = String(hour).padStart(2, '0')
    slots.push(hh + ':00', hh + ':30')
  }
  return slots.find((time) => !used.has(time))
}

function frameTimeLimit(s: Schedule): string {
  const timeout = s.timeoutSeconds ?? 15
  if (s.intervalSeconds != null || s.times.length < 2)
    return `最长 ${Math.min(timeout, s.intervalSeconds ?? timeout)} 秒`
  const starts = s.times
    .map((t) => {
      const [h, m, sec = 0] = t.split(':').map(Number)
      return (h * 60 + m) * 60 + sec
    })
    .sort((a, b) => a - b)
  const limits = starts.map((t, i) => Math.min(timeout, (starts[i + 1] ?? starts[0] + 86400) - t))
  const min = Math.min(...limits)
  if (min === 0) return '巡检时刻重复，请调整后再保存'
  const max = Math.max(...limits)
  const range = min === max ? `最长 ${max} 秒` : `各时刻观察上限为 ${min}～${max} 秒`
  return range + '，最晚在下次巡检时刻结束'
}

export function observationSummary(s: Schedule): string {
  if (s.observeFrames != null)
    return `每个场景各完成 ${s.observeFrames} 帧有效分析，${frameTimeLimit(s)}`
  return s.observeSeconds != null ? `观察 ${s.observeSeconds} 秒` : ''
}

export function observationConflict(s: Schedule): string {
  if (s.intervalSeconds == null) return ''
  if (s.observeFrames != null) {
    return (s.timeoutSeconds ?? 0) > s.intervalSeconds
      ? '本次巡检最晚在下次触发时结束。如需改用时长，请先缩短超时或延长检查间隔。'
      : ''
  }
  const duration = s.observeSeconds ?? 0
  if (s.mode === 'PATROL' && duration >= s.intervalSeconds) return '轮巡时长须短于检查间隔。'
  return duration > s.intervalSeconds ? '单次巡检时长不能超过检查间隔。' : ''
}

export function setObservationMode(s: Schedule, mode: 'seconds' | 'frames'): void {
  if (s.mode !== 'INTERVAL') return
  if (mode === 'frames' && s.observeFrames == null) {
    s.timeoutSeconds = s.observeSeconds ?? s.timeoutSeconds ?? 15
    s.observeSeconds = null
    s.observeFrames = 3
  } else if (mode === 'seconds' && s.observeFrames != null && !observationConflict(s)) {
    s.observeSeconds = s.timeoutSeconds ?? 15
    s.observeFrames = null
  }
}

export function scheduleSummary(s: Schedule): string {
  if (s.mode === 'CONTINUOUS') return '实时监控'
  if (s.mode === 'PATROL') {
    const cycle = s.intervalSeconds ? `每 ${s.intervalSeconds} 秒` : '按周期'
    const dur = s.observeSeconds ? `分析 ${s.observeSeconds} 秒` : ''
    return `定时轮巡（${cycle}${dur ? '，' + dur : ''}）`
  }
  const trigger =
    s.intervalSeconds !== null
      ? `每 ${s.intervalSeconds} 秒一次`
      : s.times.length
        ? `每日 ${s.times.slice(0, 3).join('、')}${s.times.length > 3 ? ` 等 ${s.times.length} 个时刻` : ''}`
        : '固定时刻'
  const cutoff = observationSummary(s)
  return `定点巡检（${trigger}${cutoff ? '，' + cutoff : ''}）`
}

export const samplingBounds = {
  FPS: { min: 0.0001, max: 60, step: 0.5 },
  EVERY_N_SECONDS: { min: 1 / 60, max: 86400, step: 1 },
}

export function samplingSummary(s: Sampling): string {
  if (s.mode === 'FPS') return `每秒分析 ${s.value} 帧`
  return `每隔 ${s.value} 秒分析 1 帧`
}

export function schedule(mode: Schedule['mode'] = 'CONTINUOUS'): Schedule {
  return {
    mode,
    intervalSeconds: mode === 'CONTINUOUS' ? null : mode === 'PATROL' ? 300 : 7200,
    observeSeconds: mode === 'CONTINUOUS' ? null : 30,
    observeFrames: null,
    timeoutSeconds: mode === 'CONTINUOUS' ? null : 15,
    times: [],
    shifts: [],
    shutdowns: [],
  }
}

export function fresh(): Draft {
  return {
    name: '',
    cameraId: '',
    streamProfileId: null,
    targetNodeId: null,
    runMode: 'PRODUCTION',
    schedule: schedule(),
    sampling: { mode: 'FPS', value: 1 },
    inferenceResolution: null,
    previewPolicy: 'ON_DEMAND',
    evidence: {
      saveRawImage: false,
      saveAnnotatedImage: true,
      preRecordSeconds: 0,
      postRecordSeconds: 0,
    },
    referenceFrame: null,
    defaultRegions: [],
    scenarios: [],
  }
}

export function binding(s: Scene): Binding {
  return {
    taskScenarioId: crypto.randomUUID(),
    scenarioId: s.id,
    sampling: null,
    trackFps: 1,
    confidence: null,
    holdSeconds: null,
    cooldownSeconds: null,
    hitRule: null,
    overlapFraction: null,
    regionMode: 'INHERIT',
    regions: [],
    evidence: null,
  }
}

export function contentRect(
  width: number,
  height: number,
  videoWidth: number,
  videoHeight: number,
) {
  const scale = Math.min(width / videoWidth, height / videoHeight)
  return {
    left: (width - videoWidth * scale) / 2,
    top: (height - videoHeight * scale) / 2,
    width: videoWidth * scale,
    height: videoHeight * scale,
  }
}

export function roundUnit(n: number): number {
  return Math.round(Math.min(1, Math.max(0, n)) * 10000) / 10000
}

export function clampPoint(p: Point): Point {
  return { x: roundUnit(p.x), y: roundUnit(p.y) }
}

export function rectanglePoints(a: Point, b: Point): Point[] {
  const left = roundUnit(Math.min(a.x, b.x))
  const right = roundUnit(Math.max(a.x, b.x))
  const top = roundUnit(Math.min(a.y, b.y))
  const bottom = roundUnit(Math.max(a.y, b.y))
  return [
    { x: left, y: top },
    { x: right, y: top },
    { x: right, y: bottom },
    { x: left, y: bottom },
  ]
}

export function isAxisAlignedRectangle(points: Point[]): boolean {
  if (points.length !== 4) return false
  const xs = new Set(points.map((p) => p.x))
  const ys = new Set(points.map((p) => p.y))
  if (xs.size !== 2 || ys.size !== 2) return false
  for (let i = 0; i < 4; i++) {
    const a = points[i]
    const b = points[(i + 1) % 4]
    const horizontal = a.y === b.y && a.x !== b.x
    const vertical = a.x === b.x && a.y !== b.y
    if (!horizontal && !vertical) return false
  }
  return true
}

export function resizeRectangle(points: Point[], cornerIndex: number, target: Point): Point[] {
  if (points.length !== 4) return points
  const opposite = points[(cornerIndex + 2) % 4]
  const clamped = clampPoint(target)
  const left = Math.min(opposite.x, clamped.x)
  const right = Math.max(opposite.x, clamped.x)
  const top = Math.min(opposite.y, clamped.y)
  const bottom = Math.max(opposite.y, clamped.y)
  if (right - left < 0.01 || bottom - top < 0.01) return points
  return [
    { x: left, y: top },
    { x: right, y: top },
    { x: right, y: bottom },
    { x: left, y: bottom },
  ]
}

export function moveVertex(points: Point[], vertexIndex: number, target: Point): Point[] {
  const next = points.map((p, i) => (i === vertexIndex ? clampPoint(target) : { ...p }))
  return next
}

export function translatePolygon(points: Point[], dx: number, dy: number): Point[] {
  if (!points.length) return points
  let minX = 1
  let maxX = 0
  let minY = 1
  let maxY = 0
  for (const p of points) {
    if (p.x < minX) minX = p.x
    if (p.x > maxX) maxX = p.x
    if (p.y < minY) minY = p.y
    if (p.y > maxY) maxY = p.y
  }
  const safeDx = Math.min(1 - maxX, Math.max(-minX, dx))
  const safeDy = Math.min(1 - maxY, Math.max(-minY, dy))
  return points.map((p) => ({
    x: roundUnit(p.x + safeDx),
    y: roundUnit(p.y + safeDy),
  }))
}

export function regionTypeLabel(type: Region['type']): string {
  return type === 'INCLUDE' ? '检测区' : '屏蔽区'
}

export function regionShapeLabel(points: Point[]): string {
  return isAxisAlignedRectangle(points) ? '矩形' : `${points.length}边形`
}

export function polygonCentroid(points: Point[]): Point {
  if (!points.length) return { x: 0, y: 0 }
  const sum = points.reduce((acc, p) => ({ x: acc.x + p.x, y: acc.y + p.y }), { x: 0, y: 0 })
  return { x: sum.x / points.length, y: sum.y / points.length }
}

export function polygonValid(points: Point[]) {
  if (
    points.length < 3 ||
    points.length > 16 ||
    new Set(points.map((p) => p.x + ',' + p.y)).size !== points.length
  )
    return false
  const turn = (a: Point, b: Point, p: Point) =>
    (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
  let area = 0
  for (let i = 0; i < points.length; i++) {
    const a = points[i],
      b = points[(i + 1) % points.length]
    if (!Number.isFinite(a.x) || !Number.isFinite(a.y) || a.x < 0 || a.x > 1 || a.y < 0 || a.y > 1)
      return false
    area += a.x * b.y - b.x * a.y
    for (let j = i + 2; j < points.length; j++) {
      if (i === 0 && j === points.length - 1) continue
      const c = points[j],
        d = points[(j + 1) % points.length]
      if (
        Math.min(a.x, b.x) <= Math.max(c.x, d.x) &&
        Math.min(c.x, d.x) <= Math.max(a.x, b.x) &&
        Math.min(a.y, b.y) <= Math.max(c.y, d.y) &&
        Math.min(c.y, d.y) <= Math.max(a.y, b.y) &&
        turn(a, b, c) * turn(a, b, d) <= 0 &&
        turn(c, d, a) * turn(c, d, b) <= 0
      )
        return false
    }
  }
  return Math.abs(area / 2) >= 0.000001
}
