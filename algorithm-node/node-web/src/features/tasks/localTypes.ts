export interface Point {
  x: number
  y: number
}

export interface Region {
  type: 'INCLUDE' | 'EXCLUDE'
  points: Point[]
}

export interface SamplingConfig {
  mode: 'FPS' | 'EVERY_N_SECONDS'
  value: number
}

export interface ShiftConfig {
  days: number[]
  start: string
  end: string
}

export interface ShutdownConfig {
  start: string
  end: string
}

export interface ScheduleConfig {
  mode: 'CONTINUOUS' | 'PATROL' | 'INTERVAL'
  intervalSeconds: number | null
  observeSeconds: number | null
  observeFrames: number | null
  timeoutSeconds: number | null
  times: string[]
  shifts: ShiftConfig[]
  shutdowns: ShutdownConfig[]
}

export interface EvidenceConfig {
  saveRawImage: boolean
  saveAnnotatedImage: boolean
  preRecordSeconds: number
  postRecordSeconds: number
}

export interface ResolutionConfig {
  width: number
  height: number
}

export interface PreviewConfig {
  rawEnabled: boolean
  annotatedMode: 'OFF' | 'ON_DEMAND' | 'ALWAYS'
  width: number
  height: number
  outputFps: number
}

export type ExtraParamValue = number | boolean | string

export interface LocalScenarioBinding {
  taskScenarioId: string
  scenarioCode: string
  scenarioName: string
  modelCode: string | null
  confidence: number
  holdSeconds: number
  cooldownSeconds: number
  hitRule: 'CENTER' | 'BOTTOM_CENTER' | 'OVERLAP'
  overlapFraction: number | null
  sampling: SamplingConfig | null
  trackFps: number
  regionMode: 'INHERIT' | 'FULL' | 'CUSTOM'
  regions: Region[]
  evidence: EvidenceConfig | null
  extraParams: Record<string, ExtraParamValue>
}

export interface LocalTaskConfig {
  runMode: 'PRODUCTION' | 'SHADOW'
  loopPlayback: boolean
  previewPolicy: 'OFF' | 'ON_DEMAND' | 'ALWAYS'
  preview: PreviewConfig
  sampling: SamplingConfig
  schedule: ScheduleConfig
  inferenceResolution: ResolutionConfig | null
  referenceFrame: ResolutionConfig | null
  sourceResolution: ResolutionConfig | null
  defaultRegions: Region[]
  evidence: EvidenceConfig
  scenarios: LocalScenarioBinding[]
}

export interface CatalogModel {
  code: string
  name: string
  version?: string
  sha256?: string
  labels?: string[]
  scenarios: string[]
}

export interface CatalogResponse {
  runtimeOnline: boolean
  models: CatalogModel[]
  scenarios: string[]
  scenarioTracking?: Record<string, boolean>
  runningTasks: number | null
  maxTasks: number | null
  availableSlots: number | null
}

export interface ProbeResult {
  width: number
  height: number
  codec: string
  fps: number | null
  isFile: boolean
  imageDataUrl: string
}

export interface LocalTaskItem {
  id: number
  taskId: string
  name: string
  sourceType: 'RTSP' | 'FILE'
  sourceDisplay: string
  videoUrl?: string | null
  version: number
  desiredState: 'RUNNING' | 'STOPPED'
  actualState: string
  phase: string
  runId: string | null
  workerPid: number | null
  reasonCode: string | null
  message: string | null
  traceId?: string | null
  scenario: string
  digest: string
  digestShort: string
  specJson: string
  previewMode?: 'OFF' | 'ON_DEMAND' | 'ALWAYS'
  previewRawEnabled?: boolean
  updatedAt: string | null
  config?: Partial<LocalTaskConfig>
}

export interface ResolutionPreset {
  key: string
  label: string
  resolution: ResolutionConfig | null
}

export const resolutionPresets: ResolutionPreset[] = [
  { key: 'ORIGINAL', label: '原画质', resolution: null },
  { key: '640x360', label: '640 × 360', resolution: { width: 640, height: 360 } },
  { key: '960x540', label: '960 × 540', resolution: { width: 960, height: 540 } },
  { key: '1280x720', label: '1280 × 720 (720p)', resolution: { width: 1280, height: 720 } },
  { key: '1920x1080', label: '1920 × 1080 (1080p)', resolution: { width: 1920, height: 1080 } },
  { key: '2560x1440', label: '2560 × 1440 (2K)', resolution: { width: 2560, height: 1440 } },
]

export const previewResolutionPresets: { key: string; label: string; width: number; height: number }[] = [
  { key: '640x360', label: '640 × 360', width: 640, height: 360 },
  { key: '960x540', label: '960 × 540', width: 960, height: 540 },
  { key: '1280x720', label: '1280 × 720', width: 1280, height: 720 },
  { key: '1920x1080', label: '1920 × 1080', width: 1920, height: 1080 },
]

export function resolutionPresetKey(r: ResolutionConfig | null | undefined): string {
  if (!r) return 'ORIGINAL'
  const matched = resolutionPresets.find(
    (p) => p.resolution && p.resolution.width === r.width && p.resolution.height === r.height,
  )
  return matched ? matched.key : 'CUSTOM'
}

export function recordingHint(evidence: EvidenceConfig): string {
  const { preRecordSeconds: before, postRecordSeconds: after } = evidence
  return before || after
    ? `当前仅保存图片。历史录像设置（告警前 ${before} 秒、告警后 ${after} 秒）保留但不生效。`
    : '当前仅保存图片，不录制视频。'
}

export function formatDurationHint(seconds: number | null | undefined): string {
  if (!seconds || seconds < 60) return ''
  const mins = Math.floor(seconds / 60)
  const rem = seconds % 60
  if (mins < 60) return rem ? `${mins}分${rem}秒` : `${mins}分钟`
  const hrs = Math.floor(mins / 60)
  const remM = mins % 60
  return remM ? `${hrs}小时${remM}分钟` : `${hrs}小时`
}

const DEFAULT_SCENARIO = 'fire_detect'
const SCENARIO_LABELS: Record<string, string> = {
  [DEFAULT_SCENARIO]: '火焰检测',
  smoke_detect: '烟雾检测',
  fire_smoke: '烟火检测',
  helmet_missing: '未戴安全帽',
  vehicle_recognition: '车辆识别',
}

export function localScenarioOptions(available: string[]): string[] {
  if (!available.length) return Object.keys(SCENARIO_LABELS)
  if (!available.includes(DEFAULT_SCENARIO)) return available
  return [DEFAULT_SCENARIO, ...available.filter((code) => code !== DEFAULT_SCENARIO)]
}

export function scenarioNameOnly(code: string): string {
  return Object.hasOwn(SCENARIO_LABELS, code) ? SCENARIO_LABELS[code] : code
}

export function taskScenarioNames(summary: string): string {
  return (summary || '—').split(/[,、]/).map((item) => {
    const code = item.trim().replace(/\s+\([\w.-]+\)$/, '')
    return scenarioNameOnly(code)
  }).join('、')
}

export function scenarioLabel(code: string): string {
  return SCENARIO_LABELS[code] ? `${SCENARIO_LABELS[code]} (${code})` : code
}

export function defaultHitRule(code: string): LocalScenarioBinding['hitRule'] {
  return code === DEFAULT_SCENARIO ? 'CENTER' : 'BOTTOM_CENTER'
}

export function defaultSchedule(mode: ScheduleConfig['mode'] = 'CONTINUOUS'): ScheduleConfig {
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

function frameTimeLimit(s: ScheduleConfig): string {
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

export function observationSummary(s: ScheduleConfig): string {
  if (s.observeFrames != null)
    return `每个场景各完成 ${s.observeFrames} 帧有效分析，${frameTimeLimit(s)}`
  return s.observeSeconds != null ? `观察 ${s.observeSeconds} 秒` : ''
}

export function observationConflict(s: ScheduleConfig): string {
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

export function setObservationMode(s: ScheduleConfig, mode: 'seconds' | 'frames'): void {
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

export function defaultBinding(
  scenarioCode = DEFAULT_SCENARIO,
  modelCode: string | null = null,
  idx = 1,
  existingIds: readonly { taskScenarioId: string }[] = [],
): LocalScenarioBinding {
  const taskScenarioId = existingIds.length > 0 ? nextBindingId(existingIds) : `bind-${String(idx).padStart(2, '0')}`
  return {
    taskScenarioId,
    scenarioCode,
    scenarioName: SCENARIO_LABELS[scenarioCode] ?? scenarioCode,
    modelCode,
    confidence: 0.6,
    holdSeconds: 2,
    cooldownSeconds: 60,
    hitRule: defaultHitRule(scenarioCode),
    overlapFraction: null,
    sampling: null,
    trackFps: 1,
    regionMode: 'INHERIT',
    regions: [],
    evidence: null,
    extraParams: {},
  }
}

export function defaultPreviewConfig(): PreviewConfig {
  return {
    rawEnabled: false,
    annotatedMode: 'ON_DEMAND',
    width: 1280,
    height: 720,
    outputFps: 10,
  }
}

export function defaultLocalConfig(scenarioCode = DEFAULT_SCENARIO): LocalTaskConfig {
  return {
    runMode: 'PRODUCTION',
    loopPlayback: false,
    previewPolicy: 'ON_DEMAND',
    preview: defaultPreviewConfig(),
    sampling: { mode: 'FPS', value: 1 },
    schedule: defaultSchedule('CONTINUOUS'),
    inferenceResolution: null,
    referenceFrame: null,
    sourceResolution: null,
    defaultRegions: [],
    evidence: {
      saveRawImage: false,
      saveAnnotatedImage: true,
      preRecordSeconds: 0,
      postRecordSeconds: 0,
    },
    scenarios: [defaultBinding(scenarioCode, null, 1)],
  }
}

export function hydrateLocalConfig(
  raw: Partial<LocalTaskConfig> | undefined | null,
  fallbackScenario = DEFAULT_SCENARIO,
): LocalTaskConfig {
  const base = defaultLocalConfig(fallbackScenario)
  if (!raw || typeof raw !== 'object') return base
  const rawSched = raw.schedule
  const schedMode = rawSched?.mode ?? 'CONTINUOUS'
  const legacyPolicy =
    raw.previewPolicy === 'OFF' || raw.previewPolicy === 'ALWAYS' || raw.previewPolicy === 'ON_DEMAND'
      ? raw.previewPolicy
      : 'ON_DEMAND'
  const rawPreview = raw.preview
  const annotatedMode =
    rawPreview?.annotatedMode === 'OFF' ||
    rawPreview?.annotatedMode === 'ALWAYS' ||
    rawPreview?.annotatedMode === 'ON_DEMAND'
      ? rawPreview.annotatedMode
      : legacyPolicy
  return {
    runMode: raw.runMode === 'SHADOW' ? 'SHADOW' : 'PRODUCTION',
    loopPlayback: Boolean(raw.loopPlayback),
    previewPolicy: annotatedMode,
    preview: {
      rawEnabled: Boolean(rawPreview?.rawEnabled ?? false),
      annotatedMode,
      width: typeof rawPreview?.width === 'number' && rawPreview.width >= 160 ? rawPreview.width : 1280,
      height: typeof rawPreview?.height === 'number' && rawPreview.height >= 90 ? rawPreview.height : 720,
      outputFps:
        typeof rawPreview?.outputFps === 'number' && rawPreview.outputFps >= 0.5
          ? rawPreview.outputFps
          : 10,
    },
    sampling: raw.sampling ? { ...raw.sampling } : base.sampling,
    schedule: {
      ...defaultSchedule(schedMode),
      ...(rawSched ?? {}),
      times: Array.isArray(rawSched?.times) ? [...rawSched.times] : [],
      shifts: Array.isArray(rawSched?.shifts) ? rawSched.shifts.map((s) => ({ ...s, days: [...s.days] })) : [],
      shutdowns: Array.isArray(rawSched?.shutdowns)
        ? rawSched.shutdowns.map((s) => ({ ...s }))
        : [],
    },
    inferenceResolution: raw.inferenceResolution ? { ...raw.inferenceResolution } : null,
    referenceFrame: raw.referenceFrame ? { ...raw.referenceFrame } : null,
    sourceResolution: raw.sourceResolution ? { ...raw.sourceResolution } : null,
    defaultRegions: Array.isArray(raw.defaultRegions)
      ? raw.defaultRegions.map((r) => ({ ...r, points: r.points.map((p) => ({ ...p })) }))
      : [],
    evidence: raw.evidence ? { ...base.evidence, ...raw.evidence } : base.evidence,
    scenarios:
      Array.isArray(raw.scenarios) && raw.scenarios.length > 0
        ? raw.scenarios.map((sc, i) => ({
            ...defaultBinding(sc.scenarioCode || fallbackScenario, sc.modelCode ?? null, i + 1),
            ...sc,
            hitRule: sc.hitRule ?? 'BOTTOM_CENTER',
            modelCode: sc.modelCode || null,
            regions: Array.isArray(sc.regions)
              ? sc.regions.map((r) => ({ ...r, points: r.points.map((p) => ({ ...p })) }))
              : [],
            extraParams: sc.extraParams ? { ...sc.extraParams } : {},
          }))
        : base.scenarios,
  }
}

export function roundUnit(n: number): number {
  return Math.round(Math.min(1, Math.max(0, n)) * 10000) / 10000
}

export function clampPoint(p: Point): Point {
  return { x: roundUnit(p.x), y: roundUnit(p.y) }
}

export function rectanglePoints(a: Point, b: Point): Point[] {
  const x1 = roundUnit(Math.min(a.x, b.x))
  const y1 = roundUnit(Math.min(a.y, b.y))
  const x2 = roundUnit(Math.max(a.x, b.x))
  const y2 = roundUnit(Math.max(a.y, b.y))
  return [
    { x: x1, y: y1 },
    { x: x2, y: y1 },
    { x: x2, y: y2 },
    { x: x1, y: y2 },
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
  if (right - left < 0.015 || bottom - top < 0.015) return points
  return [
    { x: left, y: top },
    { x: right, y: top },
    { x: right, y: bottom },
    { x: left, y: bottom },
  ]
}

export function moveVertex(points: Point[], vertexIndex: number, target: Point): Point[] {
  return points.map((p, i) => (i === vertexIndex ? clampPoint(target) : { ...p }))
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

export function nextBindingId(existing: readonly { taskScenarioId: string }[]): string {
  const used = new Set(existing.map((item) => item.taskScenarioId.trim()).filter(Boolean))
  let seq = 1
  while (used.has(`bind-${String(seq).padStart(2, '0')}`)) {
    seq += 1
  }
  return `bind-${String(seq).padStart(2, '0')}`
}

export function pointInPolygon(pt: Point, points: Point[]): boolean {
  let inside = false
  for (let i = 0, j = points.length - 1; i < points.length; j = i++) {
    const xi = points[i].x
    const yi = points[i].y
    const xj = points[j].x
    const yj = points[j].y
    const intersect =
      yi > pt.y !== yj > pt.y && pt.x < ((xj - xi) * (pt.y - yi)) / (yj - yi + 1e-12) + xi
    if (intersect) inside = !inside
  }
  return inside
}

function segmentOrient(a: Point, b: Point, c: Point): number {
  return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
}

function onSegment(a: Point, b: Point, p: Point): boolean {
  return (
    Math.min(a.x, b.x) - 1e-9 <= p.x &&
    p.x <= Math.max(a.x, b.x) + 1e-9 &&
    Math.min(a.y, b.y) - 1e-9 <= p.y &&
    p.y <= Math.max(a.y, b.y) + 1e-9
  )
}

export function segmentsIntersect(a: Point, b: Point, c: Point, d: Point): boolean {
  const o1 = segmentOrient(a, b, c)
  const o2 = segmentOrient(a, b, d)
  const o3 = segmentOrient(c, d, a)
  const o4 = segmentOrient(c, d, b)
  if ((o1 > 1e-9 && o2 < -1e-9 || o1 < -1e-9 && o2 > 1e-9) && (o3 > 1e-9 && o4 < -1e-9 || o3 < -1e-9 && o4 > 1e-9)) {
    return true
  }
  if (Math.abs(o1) <= 1e-9 && onSegment(a, b, c)) return true
  if (Math.abs(o2) <= 1e-9 && onSegment(a, b, d)) return true
  if (Math.abs(o3) <= 1e-9 && onSegment(c, d, a)) return true
  if (Math.abs(o4) <= 1e-9 && onSegment(c, d, b)) return true
  return false
}

export function polygonSelfIntersects(points: Point[]): boolean {
  const n = points.length
  if (n < 4) return false
  for (let i = 0; i < n; i++) {
    const a = points[i]
    const b = points[(i + 1) % n]
    for (let j = i + 2; j < n; j++) {
      if (i === 0 && j === n - 1) continue
      const c = points[j]
      const d = points[(j + 1) % n]
      if (segmentsIntersect(a, b, c, d)) {
        return true
      }
    }
  }
  return false
}

export function polygonValid(points: Point[]): boolean {
  if (
    points.length < 3 ||
    points.length > 16 ||
    new Set(points.map((p) => `${p.x},${p.y}`)).size !== points.length
  ) {
    return false
  }
  if (polygonSelfIntersects(points)) {
    return false
  }
  let area = 0
  for (let i = 0; i < points.length; i++) {
    const a = points[i]
    const b = points[(i + 1) % points.length]
    if (a.x < 0 || a.x > 1 || a.y < 0 || a.y > 1) return false
    area += a.x * b.y - b.x * a.y
  }
  return Math.abs(area / 2) >= 0.0001
}

export interface ContentBox {
  x: number
  y: number
  width: number
  height: number
}

export function contentRect(
  stageW: number,
  stageH: number,
  mediaW: number,
  mediaH: number,
): ContentBox {
  if (stageW <= 0 || stageH <= 0) return { x: 0, y: 0, width: 0, height: 0 }
  if (mediaW <= 0 || mediaH <= 0) return { x: 0, y: 0, width: stageW, height: stageH }
  const stageRatio = stageW / stageH
  const mediaRatio = mediaW / mediaH
  if (mediaRatio > stageRatio) {
    const height = stageW / mediaRatio
    return { x: 0, y: (stageH - height) / 2, width: stageW, height }
  }
  const width = stageH * mediaRatio
  return { x: (stageW - width) / 2, y: 0, width, height: stageH }
}

export function polygonCentroid(points: Point[]): Point {
  if (!points.length) return { x: 0.5, y: 0.5 }
  let sx = 0
  let sy = 0
  for (const p of points) {
    sx += p.x
    sy += p.y
  }
  return { x: sx / points.length, y: sy / points.length }
}

export function regionShapeLabel(points: Point[]): string {
  return isAxisAlignedRectangle(points) ? '矩形' : `${points.length}边形`
}

export function regionTypeLabel(type: Region['type']): string {
  return type === 'EXCLUDE' ? '屏蔽区' : '检测区'
}
