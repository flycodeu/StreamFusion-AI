import type {
  AccessConnection,
  AccessMethod,
  AccessCandidate,
  CandidateSelection,
  AccessAdapter,
} from '../api/types'
import { getPlatformConnection } from '../../model/platformConnection'

export { methodLabels } from './presentation'
const warningLabels: Record<string, string> = {
  STREAM_CONFIGURATION_ONLY: '保存后可预览视频。',
  RTSP_CONFIGURATION_ONLY: '保存后可预览视频。',
  DEVICE_IDENTITY_UNVERIFIED: '未确认设备唯一标识，请核对设备信息后再导入。',
  FIRMWARE_UNAVAILABLE: '未获取到固件版本，其他已读取的信息仍可查看。',
  PROFILE_ENABLE_UNKNOWN: '部分码流未返回启用状态，请在设备端核对。',
  PROFILE_ENABLE_UNVERIFIED:
    '部分码流配置完整，但设备未声明启用，已保留为候选；是否可播放需另行验证。',
  AUTO_NATIVE_AUTH_REJECTED:
    '厂商接口拒绝了本次凭据，已通过 ONVIF 读取目录；两种接口的账号权限可能不同。',
  AUTO_NATIVE_CATALOG_PARTIAL: '厂商目录不完整，已通过 ONVIF 读取目录，请核对通道后导入。',
  PROFILE_CONFIGURATION_INCOMPLETE: '部分码流配置不完整，仅可导入已明确识别的码流。',
  PLATFORM_STREAM_CAPABILITY_UNVERIFIED: '已读取平台目录，视频地址与播放能力尚未验证。',
  DIRECTORY_CHANGED_DURING_READ: '读取过程中设备目录发生变化，请重新读取后核对通道。',
  DIRECTORY_LIMIT_REACHED: '目录已达到本次读取上限，当前仅显示已读取的通道。',
  DIRECTORY_INCOMPLETE: '目录未完整读取，请核对当前通道，必要时重新读取。',
  CHANNEL_MAPPING_REQUIRED: '部分码流无法明确归属到通道，已暂停这些通道的导入。',
  NON_VIDEO_PROFILE_SKIPPED: '已跳过不包含视频的配置。',
  PROFILE_URI_UNAVAILABLE: '部分码流未获取到视频地址，请核对设备权限与码流配置。',
  PLATFORM_DIRECTORY_ONLY: '已读取平台相机目录，未申请视频地址。可以直接保存设备。',
  SCAN_TIME_LIMIT_REACHED: '搜索已达到时间上限，当前显示已发现的端口候选。',
  NO_CHANNEL_IDENTITIES: '已读取设备信息，但没有获得可靠的通道标识。可返回并保存设备。',
}
export function accessWarningLabel(code: string): string {
  return Object.hasOwn(warningLabels, code)
    ? warningLabels[code]!
    : '部分信息未确认，请核对设备资料。'
}
export interface ConnectionDraft {
  method: AccessMethod
  name: string
  host: string
  port: number
  scheme: 'http' | 'https'
  username: string
  password: string
  rtspPort: number
  rtspUrls: string[]
  reuse: boolean
  sourceId: string | null
  sourceVersion: string | null
}
export function newConnection(scheme: ConnectionDraft['scheme'] = 'http'): ConnectionDraft {
  return {
    method: 'AUTO',
    name: '',
    host: '',
    port: scheme === 'https' ? 443 : 80,
    scheme,
    username: '',
    password: '',
    rtspPort: 554,
    rtspUrls: [''],
    reuse: false,
    sourceId: null,
    sourceVersion: null,
  }
}

export type DeviceConnectionPreset = Pick<ConnectionDraft, 'host' | 'port' | 'scheme'>

export function isIngressMethod(method: string) {
  return method === 'CRTSP' || method === 'GB28181'
}

const streamSchemes: Record<string, readonly string[]> = {
  RTSP: ['rtsp:'],
  RTMP: ['rtmp:'],
  FLV: ['http:', 'https:'],
  HLS: ['http:', 'https:'],
  CRTSP: ['rtsp:'],
  GB28181: ['gb28181:'],
}

function usesStreamUrls(method: string, adapter?: AccessAdapter): boolean {
  return (
    isStreamMethod(method) ||
    adapter?.inputKind === 'RTSP_URL' ||
    adapter?.inputKind === 'STREAM_URL'
  )
}

export function connectionError(draft: ConnectionDraft, adapter?: AccessAdapter): string {
  const platform = getPlatformConnection(draft.method)
  if (draft.reuse && (!draft.sourceId || !draft.sourceVersion)) return '请选择已保存的连接。'
  if (usesStreamUrls(draft.method, adapter)) {
    if (!draft.name.trim()) return '请填写相机名称。'
    if (!draft.rtspUrls.length || draft.rtspUrls.length > 8) return '请提供 1～8 个码流地址。'
    for (const raw of draft.rtspUrls) {
      try {
        const url = new URL(raw.trim())
        const schemes = streamSchemes[draft.method] ?? streamSchemes.RTSP!
        if (
          !schemes.includes(url.protocol) ||
          !url.hostname ||
          !url.pathname.startsWith('/') ||
          (url.port !== '' && (Number(url.port) < 1 || Number(url.port) > 65535)) ||
          url.hash ||
          [...raw].some(
            (character) => character.charCodeAt(0) < 32 || character.charCodeAt(0) === 127,
          )
        )
          return '请填写与所选协议一致的完整地址，不含锚点或控制字符。'
        if (draft.method === 'FLV' && !url.pathname.toLowerCase().endsWith('.flv'))
          return 'HTTP-FLV 地址路径应以 .flv 结尾。'
        if (draft.method === 'HLS' && !url.pathname.toLowerCase().endsWith('.m3u8'))
          return 'HLS 地址路径应以 .m3u8 结尾。'
        if (
          ['CRTSP', 'GB28181'].includes(draft.method) &&
          (url.username || url.password || url.search)
        )
          return '主动接入地址不填写账号、密码或推流令牌。'
        if (draft.method === 'CRTSP' && !/^\/sf_ingress\/[a-f0-9]{32}$/.test(url.pathname))
          return 'cRTSP 路径格式为 /sf_ingress/32位小写十六进制流ID。'
        if (draft.method === 'GB28181' && !/^\/[0-9]{20}\/[0-9]{20}$/.test(url.pathname))
          return 'GB28181 路径格式为 /20位设备ID/20位通道ID。'
      } catch {
        return draft.method === 'RTSP' ? '请填写完整的 rtsp:// 地址。' : '请填写完整的视频流地址。'
      }
    }
  } else if (
    !draft.reuse &&
    (!draft.host.trim() || !Number.isInteger(draft.port) || draft.port < 1 || draft.port > 65535)
  )
    return '请填写设备地址和有效端口。'
  if (
    !draft.reuse &&
    (adapter?.inputKind === 'PLATFORM_APPKEY' || platform) &&
    (!draft.username.trim() || !draft.password)
  )
    return platform?.missingCredentialsMessage ?? '请填写平台提供的接入凭据。'
  if (!draft.reuse && ((draft.username && !draft.password) || (!draft.username && draft.password)))
    return '账号和密码请一起填写，或同时留空。'
  return ''
}
export function connectionInput(draft: ConnectionDraft, adapter?: AccessAdapter): AccessConnection {
  const stream = usesStreamUrls(draft.method, adapter)
  const urls =
    draft.method === 'RTSP'
      ? { rtspUrls: draft.rtspUrls.map((url) => url.trim()) }
      : { streamUrls: draft.rtspUrls.map((url) => url.trim()) }
  if (draft.reuse)
    return {
      method: draft.method,
      sourceId: draft.sourceId!,
      sourceVersion: draft.sourceVersion!,
      ...(stream ? { name: draft.name.trim(), ...urls } : {}),
    }
  return {
    method: draft.method,
    name: draft.name.trim(),
    ...(stream
      ? urls
      : {
          host: draft.host.trim(),
          port: draft.port,
          scheme: draft.scheme,
          rtspPort: draft.rtspPort,
        }),
    ...(draft.username ? { username: draft.username, password: draft.password } : {}),
  }
}
export function isStreamMethod(method: string): boolean {
  return Object.hasOwn(streamSchemes, method)
}
export function initialSelections(candidates: AccessCandidate[]): CandidateSelection[] {
  return candidates
    .filter((candidate) => !candidate.mappingRequired)
    .map((candidate) => ({
      candidateId: candidate.candidateId,
      profileIds: candidate.profiles.map((profile) => profile.profileId),
      ...(candidate.profiles.length
        ? {
            defaultProfileId: (candidate.profiles.find(
              (profile) => (profile.classification?.usageHint ?? profile.usageHint) === 'MAIN',
            ) ?? candidate.profiles[0])!.profileId,
          }
        : {}),
    }))
}
