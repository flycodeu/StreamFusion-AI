export interface EventImageMeta {
  imageId: string
  kind: 'ANNOTATED_IMAGE' | 'RAW_IMAGE'
  storageState: string
  sizeBytes: number
  available: boolean
  url: string | null
  lastError: string | null
}

export interface EventRecordItem {
  resultKind?: 'ALARM' | 'RECOGNITION'
  output?: { schemaVersion: number; data: Record<string, unknown> } | null
  eventId: string
  sourceType: 'LOCAL' | 'PLATFORM' | string
  assignmentId: string
  taskName: string
  deviceName?: string | null
  cameraName?: string | null
  taskVersion: number
  runId: string
  bindingId: string
  scenarioCode: string
  subjectKey: string
  observedAt: string
  modelDigestShort: string
  confidence: number
  reasonCode: string
  saveRawImage: boolean
  saveAnnotatedImage: boolean
  platformState: string
  lastError: string | null
  annotatedImage: EventImageMeta | null
  rawImage: EventImageMeta | null
}

export interface EventsPayload {
  items: EventRecordItem[]
  page: number
  pageSize: number
  total: number
  hasPrevious: boolean
  hasNext: boolean
  canViewRaw: boolean
  scenarios: string[]
}

export function recordKind(kind: unknown): string {
  return kind === 'ALARM' ? '告警' : kind === 'RECOGNITION' ? '识别' : '检测'
}

const fieldNames = new Map(
  Object.entries({
    vehicleType: '车辆类型',
    plateText: '车牌号码',
    plateNumber: '车牌号码',
    licensePlate: '车牌号码',
    plateColor: '车牌颜色',
    color: '颜色',
    mark: '标识',
    segments: '分段内容',
    values: '数值',
    text: '文字',
    number: '号码',
    count: '数量',
    name: '名称',
    type: '类型',
    value: '内容',
  }),
)
const vehicles = new Map(
  Object.entries({
    car: '小汽车',
    truck: '货车',
    bus: '客车',
    motorcycle: '摩托车',
    vehicle: '车辆',
  }),
)

// 只把能解释的字段放到摘要，完整场景输出可在排查信息中查看。
export function resultSummary(output: EventRecordItem['output']) {
  const fields: { label: string; value: string }[] = []
  for (const [key, value] of Object.entries(output?.data ?? {})) {
    const label = fieldNames.get(key) ?? (/[\u3400-\u9fff]/u.test(key) ? key : '')
    if (!label || value == null || value === '' || typeof value === 'object') continue
    const text = typeof value === 'boolean' ? (value ? '是' : '否') : String(value)
    fields.push({ label, value: key === 'vehicleType' ? (vehicles.get(text) ?? text) : text })
  }
  return fields
}

export const IMAGE_STORAGE_STATE = {
  STAGED: 'STAGED',
  VERIFIED: 'VERIFIED',
  MISSING: 'MISSING',
  FAILED: 'FAILED',
} as const

export const EVENT_PLATFORM_STATE = {
  LOCAL_ONLY: 'LOCAL_ONLY',
  ACKED: 'ACKED',
  PENDING_EVIDENCE: 'PENDING_EVIDENCE',
  PENDING_SEND: 'PENDING_SEND',
  CONFLICT: 'CONFLICT',
  FAILED: 'FAILED',
} as const

export function platformStateLabel(state: string): string {
  switch (state) {
    case EVENT_PLATFORM_STATE.LOCAL_ONLY:
      return '仅本地留存'
    case EVENT_PLATFORM_STATE.ACKED:
      return '平台已收'
    case EVENT_PLATFORM_STATE.PENDING_EVIDENCE:
      return '待图片归档'
    case EVENT_PLATFORM_STATE.PENDING_SEND:
      return '待上报平台'
    case EVENT_PLATFORM_STATE.CONFLICT:
    case EVENT_PLATFORM_STATE.FAILED:
      return '上报异常'
    default:
      return '状态待确认'
  }
}

export function platformStateTone(state: string): 'success' | 'warning' | 'danger' | 'info' {
  switch (state) {
    case EVENT_PLATFORM_STATE.ACKED:
      return 'success'
    case EVENT_PLATFORM_STATE.LOCAL_ONLY:
      return 'info'
    case EVENT_PLATFORM_STATE.PENDING_EVIDENCE:
    case EVENT_PLATFORM_STATE.PENDING_SEND:
      return 'warning'
    case EVENT_PLATFORM_STATE.CONFLICT:
    case EVENT_PLATFORM_STATE.FAILED:
      return 'danger'
    default:
      return 'info'
  }
}

export function imageStateText(img: EventImageMeta | null, enabled: boolean): string {
  if (!enabled) return '未开启采集'
  if (!img) return '待生成'
  switch (img.storageState) {
    case IMAGE_STORAGE_STATE.VERIFIED:
      return '已归档'
    case IMAGE_STORAGE_STATE.STAGED:
      return '待上传'
    case IMAGE_STORAGE_STATE.MISSING:
      return '已缺失'
    case IMAGE_STORAGE_STATE.FAILED:
      return '上传失败'
    default:
      return '状态待确认'
  }
}
