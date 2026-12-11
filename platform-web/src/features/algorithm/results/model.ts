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

export interface ResultRow {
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
  | 'taskName'
  | 'cameraName'
  | 'scenarioName'
  | 'reasonCode'
  | 'observedAt'
  | 'confidence'
  | 'annotatedState'
  | 'annotatedImageUrl'
>

export interface ResultDetail extends ResultRow {
  resultKind?: 'ALARM' | 'RECOGNITION'
  output?: { schemaVersion: number; data: Record<string, unknown> } | null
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
  PENDING: '等待补图',
  MISSING: '图片缺失',
  DISABLED: '历史未保存',
  EXPIRED: '图片已过期',
  LEGACY_UNKNOWN: '历史状态未知',
}

const resultTypes: Record<string, string> = {
  FIRE_DETECTED: '火焰检测',
  SMOKE_DETECTED: '烟雾检测',
  NO_HELMET_DETECTED: '未佩戴安全帽',
  HELMET_NOT_WORN: '未佩戴安全帽',
  VEHICLE_RECOGNIZED: '车辆识别',
}

export function resultType(code: string | null, fallback = '—') {
  return code ? (resultTypes[code] ?? fallback) : fallback
}

export function score(value: number | null) {
  return value === null
    ? '无评分'
    : new Intl.NumberFormat('zh-CN', {
        style: 'percent',
        maximumFractionDigits: 2,
      }).format(value)
}
