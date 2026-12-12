export interface Scope {
  scopeMode: 'ALL_VISIBLE' | 'SELECTED'
  groupIds: string[]
  cameraIds: string[]
}

export const allVisible = (): Scope => ({ scopeMode: 'ALL_VISIBLE', groupIds: [], cameraIds: [] })

export type OptionKind = 'GROUP' | 'CAMERA' | 'TASK' | 'NODE' | 'REASON'
export interface Option {
  id: string
  name: string
  parentId: string | null
  taskCount?: number
  runningCount?: number
}

export interface ResultQuery extends Scope {
  dateFrom: string
  dateTo: string
  eventId?: string
  sourceNodeId?: string
  reasonCode?: string
  taskId?: string
  runMode?: string
  annotatedState?: string
  page: number
  size: number
}

export type ResultKind = 'ALARM' | 'RECOGNITION'
export interface ResultOutput {
  schemaVersion: number
  data: Record<string, unknown>
}

export interface ResultRow {
  resultKind?: ResultKind
  eventId: string
  taskId: string
  cameraId: string
  taskName: string
  cameraName: string
  observedAt: string
  receivedAt: string | null
  scenarioName: string
  scenarioCode: string
  reasonCode: string | null
  confidence: number | null
  runMode: string
  sourceNodeId: string | null
  sourceNodeName: string | null
  annotatedState: string
  annotatedImageUrl: string | null
}

export type ResultTableRow = Pick<
  ResultRow,
  | 'eventId'
  | 'resultKind'
  | 'taskName'
  | 'cameraName'
  | 'scenarioName'
  | 'reasonCode'
  | 'observedAt'
  | 'confidence'
  | 'annotatedState'
  | 'annotatedImageUrl'
> & { runMode?: string }

export interface AlarmVideo {
  evidenceId: string
  state: 'READY' | 'PARTIAL' | 'MISSING'
  preMs: number
  postMs: number
  sizeBytes: number | null
  errorCode: string | null
  url: string | null
}

export interface ResultDetail extends ResultRow {
  video: AlarmVideo | null
  output: ResultOutput | null
  taskVersion: string | null
  assignmentId: string | null
  assignmentEpoch: string | null
  runId: string | null
  bindingId: string | null
  sourceInstanceId: string | null
  subjectKey: string | null
  modelCode: string | null
  modelSha256: string | null
  sourceWidth: number | null
  sourceHeight: number | null
  totalBoxCount: number | null
  boxes: { labelCode: string; confidence: number | null; xyxy: number[] }[] | null
  groupPath: string[] | null
  lastRevision: number | null
  evidenceRef: string | null
  imageErrorCode: string | null
  timeSource: string | null
}

const businessDate = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
})

export function recentWeek(now = new Date()): [string, string] {
  const end = businessDate.format(now)
  const start = new Date(end + 'T00:00:00Z')
  start.setUTCDate(start.getUTCDate() - 6)
  return [start.toISOString().slice(0, 10), end]
}

export const evidenceLabels: Record<string, string> = {
  READY: '可查看',
  PENDING: '图片暂未送达',
  MISSING: '图片缺失',
  DISABLED: '未保存图片',
  EXPIRED: '图片已过期',
  LEGACY_UNKNOWN: '暂无图片信息',
}

const resultTypes: Record<string, string> = {
  FIRE_DETECTED: '火焰检测',
  SMOKE_DETECTED: '烟雾检测',
  NO_HELMET_DETECTED: '未佩戴安全帽',
  HELMET_NOT_WORN: '未佩戴安全帽',
  VEHICLE_RECOGNIZED: '车辆识别',
}

export function resultType(code: string | null, fallback = '—') {
  return code && Object.hasOwn(resultTypes, code) ? resultTypes[code]! : fallback
}

export function resultKindLabel(kind?: ResultKind) {
  if (kind === 'RECOGNITION') return '识别记录'
  if (kind === 'ALARM') return '异常告警'
  return '检测结果'
}

export function score(value: number | null) {
  return value === null
    ? '无评分'
    : new Intl.NumberFormat('zh-CN', {
        style: 'percent',
        maximumFractionDigits: 2,
      }).format(value)
}
