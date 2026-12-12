import { parseResultOutput } from './output'
import { request } from '../../../api/client'
import { id, integer, list, object, optionalString, page, string } from '../../../api/parse'
import type {
  AlarmVideo,
  Option,
  OptionKind,
  ResultDetail,
  ResultQuery,
  ResultRow,
  ResultTableRow,
} from './model'

const base = '/algorithm/events'
const nullableInt = (v: unknown) => (v == null ? null : integer(v))

function number(value: unknown) {
  if (typeof value !== 'number' || !Number.isFinite(value)) throw new Error('number')
  return value
}
const nullableNumber = (v: unknown) => (v == null ? null : number(v))
// Java's LocalDateTime is a Shanghai wall time. Keep it absolute for viewers in other zones.
function eventTime(value: unknown) {
  const stamp = string(value)
  return /(?:Z|[+-]\d{2}:\d{2})$/i.test(stamp) ? stamp : stamp + '+08:00'
}
function eventKey(v: unknown) {
  const key = string(v)
  if (!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(key)) throw new Error('eventId')
  return key
}

export function resultTableRow(value: unknown, imageBase: string): ResultTableRow {
  const r = object(value)
  const eventId = eventKey(r.eventId)
  const url = optionalString(r.annotatedImageUrl)
  if (url !== null && url !== '/api' + imageBase + '/' + eventId + '/images/annotated')
    throw new Error('annotatedImageUrl')
  return {
    eventId,
    resultKind:
      r.resultKind === 'RECOGNITION' || r.resultKind === 'ALARM' ? r.resultKind : undefined,
    runMode: optionalString(r.runMode) ?? undefined,
    taskName: string(r.taskName),
    cameraName: string(r.cameraName),
    scenarioName: string(r.scenarioName),
    reasonCode: optionalString(r.reasonCode),
    observedAt: eventTime(r.observedAt),
    confidence: nullableNumber(r.confidence),
    annotatedState: optionalString(r.annotatedState) ?? 'LEGACY_UNKNOWN',
    annotatedImageUrl: url,
  }
}

function row(value: unknown): ResultRow {
  const r = object(value)
  return {
    ...resultTableRow(r, base),
    taskId: id(r.taskId),
    cameraId: id(r.cameraId),
    scenarioCode: string(r.scenarioCode),
    receivedAt: r.receivedAt == null ? null : eventTime(r.receivedAt),
    runMode: string(r.runMode),
    sourceNodeId: optionalString(r.sourceNodeId),
    sourceNodeName: optionalString(r.sourceNodeName),
  }
}

function alarmVideo(value: unknown, eventId: string): AlarmVideo | null {
  if (value == null) return null
  const video = object(value)
  const state = string(video.state)
  if (state !== 'READY' && state !== 'PARTIAL' && state !== 'MISSING')
    throw new Error('video.state')
  const url = optionalString(video.url)
  const expected = state === 'MISSING' ? null : `/api${base}/${eventId}/video`
  if (url !== expected) throw new Error('video.url')
  const preMs = integer(video.preMs)
  const postMs = integer(video.postMs)
  if (preMs < 0 || postMs < 0) throw new Error('video.duration')
  return {
    evidenceId: string(video.evidenceId),
    state,
    preMs,
    postMs,
    url,
    sizeBytes: nullableInt(video.sizeBytes),
    errorCode: optionalString(video.errorCode),
  }
}

function detail(value: unknown, eventId: string): ResultDetail {
  const r = object(value)
  const item = row(r)
  if (item.eventId !== eventId) throw new Error('eventId')
  return {
    ...item,
    video: item.resultKind === 'ALARM' ? alarmVideo(r.video, item.eventId) : null,
    output: parseResultOutput(r.output),
    taskVersion: optionalString(r.taskVersion),
    assignmentId: optionalString(r.assignmentId),
    assignmentEpoch: optionalString(r.assignmentEpoch),
    runId: optionalString(r.runId),
    bindingId: optionalString(r.bindingId),
    subjectKey: optionalString(r.subjectKey),
    sourceInstanceId: optionalString(r.sourceInstanceId),
    modelCode: optionalString(r.modelCode),
    modelSha256: optionalString(r.modelSha256),
    sourceWidth: nullableInt(r.sourceWidth),
    sourceHeight: nullableInt(r.sourceHeight),
    totalBoxCount: nullableInt(r.totalBoxCount),
    boxes:
      r.boxes == null
        ? null
        : list(r.boxes, (v) => {
            const b = object(v)
            const xyxy = list(b.xyxy, number)
            if (xyxy.length !== 4) throw new Error('xyxy')
            return {
              labelCode: string(b.labelCode),
              confidence: nullableNumber(b.confidence),
              xyxy,
            }
          }),
    groupPath: r.groupPath == null ? null : list(r.groupPath, string),
    lastRevision: nullableInt(r.lastRevision),
    evidenceRef: optionalString(r.evidenceRef),
    imageErrorCode: optionalString(r.imageErrorCode),
    timeSource: optionalString(r.timeSource),
  }
}

export const searchResults = async (body: ResultQuery) =>
  (
    await request({
      path: base + '/search',
      method: 'POST',
      body,
      successStatus: 200,
      decode: (v) => page(v, row),
    })
  ).data

export const getResult = async (eventId: string) =>
  (
    await request({
      path: base + '/' + eventKey(eventId),
      method: 'GET',
      successStatus: 200,
      decode: (v) => detail(v, eventId),
    })
  ).data

export async function options(
  kind: OptionKind,
  filters: {
    parentId?: string
    keyword?: string
    dateFrom?: string
    dateTo?: string
    page?: number
    size?: number
  } = {},
  path = base + '/filter-options',
) {
  return (
    await request({
      path,
      method: 'GET',
      params: { kind, page: 1, size: 100, ...filters },
      successStatus: 200,
      decode: (v) =>
        page(v, (entry): Option => {
          const r = object(entry)
          return {
            id: string(r.id),
            name: string(r.name),
            parentId: optionalString(r.parentId),
            ...(r.taskCount == null
              ? {}
              : { taskCount: integer(r.taskCount), runningCount: integer(r.runningCount) }),
          }
        }),
    })
  ).data
}
