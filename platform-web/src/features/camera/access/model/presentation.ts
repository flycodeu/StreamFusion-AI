import type { AccessAdapter, AccessJob, JobStatus } from '../api/types'
import { labelOf } from '../../../../utils/display'
import { hikPlatformConnection } from '../../model/platformConnection'

/** Compatibility names for old/offline data; registered adapters own their current labels. */
export const methodLabels: Readonly<Record<string, string>> = {
  AUTO: '设备自动识别',
  ONVIF: 'ONVIF 设备',
  HIKVISION: '海康设备',
  DAHUA: '大华设备',
  HIK_PLATFORM: hikPlatformConnection.defaultName,
  RTSP: 'RTSP',
  RTMP: 'RTMP',
  FLV: 'HTTP-FLV',
  HLS: 'HLS',
  CRTSP: 'CRTSP',
  GB28181: 'GB28181',
}
const conciseProtocolLabels: Readonly<Record<string, string>> = {
  '已知 RTSP 地址': 'RTSP',
  'cRTSP（相机主动推流）': 'CRTSP',
}
export function accessMethodLabel(method: string, adapters: readonly AccessAdapter[] = []): string {
  const serverLabel = adapters.find((adapter) => adapter.type === method)?.label
  if (serverLabel) return conciseProtocolLabels[serverLabel] ?? serverLabel
  return labelOf(methodLabels, method)
}
export function connectionLabel(
  type: string | null | undefined,
  category?: string | null,
  adapters: readonly AccessAdapter[] = [],
): string {
  return type
    ? accessMethodLabel(type, adapters)
    : category === 'PLATFORM'
      ? '平台连接'
      : '设备连接（未指定方式）'
}
const catalogStates = {
  QUEUED: '等待读取',
  RUNNING: '正在读取设备',
  SUCCEEDED: '读取完成',
  PARTIAL: '读取到部分目录',
  FAILED: '读取失败',
  CANCELLED: '已取消',
  EXPIRED: '读取结果已过期',
} as const satisfies Record<JobStatus, string>
const importStates = {
  QUEUED: '等待导入',
  RUNNING: '正在导入',
  SUCCEEDED: '导入完成',
  PARTIAL: '部分完成',
  FAILED: '导入中断',
  CANCELLED: '已取消',
  EXPIRED: '已到期',
} as const satisfies Record<JobStatus, string>
const scanStates = {
  QUEUED: '等待搜索',
  RUNNING: '正在搜索',
  SUCCEEDED: '搜索完成',
  PARTIAL: '部分完成',
  FAILED: '搜索失败',
  CANCELLED: '已取消',
  EXPIRED: '搜索结果已过期',
} as const satisfies Record<JobStatus, string>
const jobStates = {
  CATALOG: catalogStates,
  BULK_IMPORT: importStates,
  SCAN: scanStates,
} satisfies Record<AccessJob['kind'], Record<JobStatus, string>>
export function accessJobLabel(job: Pick<AccessJob, 'kind' | 'status'>): string {
  const labels = Object.hasOwn(jobStates, job.kind) ? jobStates[job.kind] : catalogStates
  return Object.hasOwn(labels, job.status) ? labels[job.status] : '状态未确认'
}

const jobMessages: Readonly<Record<string, string>> = {
  AUTHENTICATION_FAILED: '登录未通过，请核对账号和密码。',
  TLS_VALIDATION_FAILED: '无法建立安全连接，请联系管理员。',
  CONNECTION_TIMEOUT: '连接超时，请检查地址和网络后重试。',
  DISCOVERY_TIMEOUT: '读取设备信息超时，请稍后重试。',
  CONNECTION_FAILED: '无法连接，请核对地址和网络后重试。',
  NETWORK_UNREACHABLE: '无法连接设备，请检查设备网络。',
  PLATFORM_API_REJECTED: '视频平台拒绝访问，请联系管理员检查连接设置。',
  DESTINATION_REJECTED: '该地址不在允许接入的范围内，请联系管理员。',
  DNS_REJECTED: '该地址不在允许接入的范围内，请联系管理员。',
  ACTOR_REVOKED: '登录已过期或权限已变更，请重新登录后确认相机管理权限。',
  SOURCE_CHANGED: '连接设置已变化，请重新读取目录。',
  IMPORT_SCOPE_CHANGED: '分组或授权已变化，请核对范围后重新导入。',
  IMPORT_TIME_LIMIT_REACHED: '本次导入已超时，请核对导入结果。',
  IMPORT_LIMIT_REACHED: '已达到本次导入上限。',
  IMPORT_ITEM_FAILED: '部分相机未导入，请查看失败明细。',
  DIRECTORY_CHANGED: '视频平台目录已变化，请重新读取目录。',
  DIRECTORY_INCOMPLETE: '暂时无法读取完整目录，请稍后重试。',
  IMPORT_UNAVAILABLE: '导入中断，请先查看已导入的相机。',
  DISCOVERY_EXPIRED: '读取结果已过期，请重新连接。',
}

export function accessJobMessage(job: Pick<AccessJob, 'kind' | 'diagnostic'>): string {
  const code = job.diagnostic?.reasonCode
  if (code && Object.hasOwn(jobMessages, code)) return jobMessages[code]!
  if (job.kind === 'BULK_IMPORT') return '导入未全部完成，请核对导入结果。'
  if (job.kind === 'SCAN') return '搜索未完成，请核对搜索范围后重试。'
  return '未能读取完整信息，请检查连接设置后重试。'
}

export function importItemMessage(code: string | null): string {
  return code === 'IMPORT_ITEM_INVALID'
    ? '这台相机未导入，请核对相机资料。'
    : '这台相机未导入，请联系管理员核对。'
}
