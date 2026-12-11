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
      return state || '—'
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
    default:
      return 'danger'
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
      return img.storageState
  }
}
