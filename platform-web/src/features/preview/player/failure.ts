import { ApiRequestError, isUtcTimestamp } from '../../../lib/http/error'
import { isTraceId } from '../../../lib/http/traceId'
import { formatDateTime } from '../../../utils/dateTime'

export interface PreviewFailure {
  code: string
  message: string
  traceId: string | null
  timestamp: string
  cameraId: string | null
  cameraName: string | null
  streamProfileId: string | null
  profileName: string | null
  leaseId: string | null
  requestCode: string | null
}

export interface PreviewFailureContext {
  code?: string
  cameraId?: string | null
  cameraName?: string | null
  streamProfileId?: string | null
  profileName?: string | null
  leaseId?: string | null
}

function diagnosticCode(value: unknown): string | null {
  return typeof value === 'string' && /^[A-Z][A-Z0-9_]{0,79}$/.test(value) ? value : null
}

function requestError(cause: unknown): ApiRequestError | null {
  // Cleanup can wrap the failed request without exposing its body or raw error text.
  for (let depth = 0; depth < 4 && cause instanceof Error; depth++) {
    if (cause instanceof ApiRequestError) return cause
    cause = cause.cause
  }
  return null
}

/** Operator copy is independent of the node administrator's technical reason dictionary. */
export function previewPlaybackMessage(code: string): string {
  switch (code) {
    case 'PREVIEW_CAPACITY':
    case 'NODE_EGRESS_CAPACITY':
      return '这路画面暂时无法增加观看人数，请稍后重试。'
    case 'PREVIEW_CAPACITY_EXCEEDED':
      return '全站观看数量已达上限，请关闭不用的画面后重试。'
    case 'NODE_NO_CAPACITY':
    case 'NODE_START_CAPACITY':
    case 'NODE_SOURCE_CAPACITY':
    case 'NODE_INGRESS_CAPACITY':
    case 'NODE_HOST_OVERLOADED':
    case 'NODE_BITRATE_EXCEEDED':
    case 'TRANSCODE_CAPACITY':
    case 'TRANSCODE_CAPACITY_EXCEEDED':
    case 'PREVIEW_BUSY':
    case 'RATE_LIMITED':
      return '预览服务繁忙，请稍后重试。'
    case 'FORBIDDEN':
    case 'HTTP_403':
      return '当前账号无权查看这路画面，请联系管理员。'
    case 'UNAUTHORIZED':
    case 'HTTP_401':
      return '登录已过期，请重新登录后继续。'
    case 'BROWSER_UNSUPPORTED':
      return '当前浏览器不支持视频预览，请更换浏览器。'
    case 'SOURCE_UNAVAILABLE':
    case 'SOURCE_CONNECTION_REFUSED':
    case 'SIGNAL_REJECTED':
    case 'GB_DEVICE_NOT_REGISTERED':
    case 'PUSH_STREAM_NOT_ONLINE':
      return '暂时无法连接相机，请稍后重试。'
    case 'STREAM_URI_AUTH_REJECTED':
    case 'UPSTREAM_REJECTED':
      return '相机拒绝了连接，请联系管理员核对连接资料。'
    case 'NO_MAIN_PROFILE':
    case 'NO_SUB_PROFILE':
    case 'PROFILE_UNAVAILABLE':
    case 'PROFILE_DISABLED':
    case 'PROFILE_NOT_FOUND':
      return '所选画质暂不可用。'
    case 'CAMERA_DISABLED':
      return '这路画面已停用，请联系管理员。'
    case 'NOT_FOUND':
    case 'HTTP_404':
      return '找不到这路画面，请刷新相机列表后重新选择。'
    case 'FIRST_FRAME_TIMEOUT':
      return '长时间没有收到视频画面，请重新连接。'
    case 'CONNECT_TIMEOUT':
    case 'REQUEST_TIMEOUT':
    case 'PREVIEW_TIMEOUT':
      return '等待画面超时，请重新连接。'
    case 'CONNECTION_FAILED':
    case 'LEASE_EXPIRED':
    case 'VIDEO_PLAYBACK_FAILED':
    case 'NETWORK_ERROR':
      return '画面连接已中断，请重新连接。'
    case 'LEASE_RELEASE_FAILED':
    case 'CLEANUP_PENDING':
      return '上一次预览还未确认关闭，请稍后重试。'
    case 'VIDEO_CODEC_NEGOTIATION_FAILED':
    case 'VIDEO_DECODE_FAILED':
    case 'CODEC_UNSUPPORTED':
    case 'UNSUPPORTED_CODEC':
    case 'TRANSCODE_DISABLED':
    case 'TRANSCODE_NOT_CONFIGURED':
      return '当前视频格式无法播放，请联系管理员。'
    case 'FFMPEG_UNAVAILABLE':
    case 'ZLM_UNAVAILABLE':
    case 'NODE_MEDIA_UNAVAILABLE':
    case 'RUNTIME_UNAVAILABLE':
      return '预览服务暂不可用，请联系管理员。'
    default:
      return '暂时无法打开这路画面，请稍后重试。'
  }
}

/** Export only validated identifiers. Free-text names and upstream responses stay out of the clipboard. */
export function previewDiagnosticText(failure: PreviewFailure): string {
  const lines = ['视频预览', formatDateTime(failure.timestamp), diagnosticCode(failure.code)]
  if (diagnosticCode(failure.requestCode)) lines.push('请求错误码 ' + failure.requestCode)
  if (failure.cameraId && /^\d{1,19}$/.test(failure.cameraId))
    lines.push('通道 ' + failure.cameraId)
  if (failure.streamProfileId && /^\d{1,19}$/.test(failure.streamProfileId))
    lines.push('码流 ' + failure.streamProfileId)
  if (isTraceId(failure.traceId)) lines.push('请求标识 ' + failure.traceId)
  return lines.filter(Boolean).join(' · ')
}

/** Only explicit diagnostic fields leave the player; request data and secrets stay out. */
export function previewFailure(
  cause: unknown,
  context: PreviewFailureContext = {},
): PreviewFailure {
  const request = requestError(cause)
  const candidate =
    context.code ??
    (cause instanceof ApiRequestError ? cause.code : cause instanceof Error ? cause.message : cause)
  const requestCode = diagnosticCode(request?.code)
  const code = diagnosticCode(candidate) ?? requestCode ?? 'PREVIEW_FAILED'
  const occurred = isUtcTimestamp(request?.timestamp) ? request.timestamp : request?.receivedAt
  return {
    code,
    message: previewPlaybackMessage(code),
    traceId: isTraceId(request?.traceId) ? request.traceId : null,
    timestamp: isUtcTimestamp(occurred) ? occurred : new Date().toISOString(),
    cameraId: context.cameraId ?? null,
    cameraName: context.cameraName ?? null,
    streamProfileId: context.streamProfileId ?? null,
    profileName: context.profileName ?? null,
    leaseId: context.leaseId ?? null,
    requestCode: requestCode && requestCode !== code ? requestCode : null,
  }
}
