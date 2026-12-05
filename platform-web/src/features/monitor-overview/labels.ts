import { moduleNames } from '../audit/labels'

const serviceStatusNames: Record<string, string> = {
  RUNNING: '运行中',
  REACHABLE: '端口可达',
  UNREACHABLE: '端口不可达',
  NOT_CONFIGURED: '未配置',
  UNAVAILABLE: '不可用',
}

const brandNames: Record<string, string> = {
  HIKVISION: '海康威视',
  DAHUA: '大华',
  UNIVIEW: '宇视',
  TIANDY: '天地伟业',
  HUAWEI: '华为',
  ONVIF: 'ONVIF 通用',
  UNKNOWN: '未识别',
  OTHER: '其他品牌',
}

const accessCategoryNames: Record<string, string> = {
  DEVICE: '设备直连',
  PLATFORM: '平台导入',
  RTSP: 'RTSP 地址',
  STREAM: '视频流地址',
}

const nodeKindNames: Record<string, string> = {
  LOCAL: '本机',
  MANAGED: '受管节点',
  ZLM_DIRECT: '直连 ZLM',
}

const nodeModeNames: Record<string, string> = {
  LOCAL: '本机调度',
  REMOTE: '远程调度',
  DRAINING: '排空维护',
}

const nodeStateNames: Record<string, string> = {
  READY: '就绪',
  MAINTENANCE: '维护中',
  UNKNOWN: '未知',
  UNREACHABLE: '不可达',
  UNAVAILABLE: '不可用',
}

const storageStatusNames: Record<string, string> = {
  ACCESSIBLE: '可达',
  UNREACHABLE: '不可达',
  AUTH_FAILED: '鉴权失败',
  UNCHECKED: '未检测',
}

const targetTypeNames: Record<string, string> = {
  ...moduleNames,
  AUTH: '登录认证',
  USER: '用户管理',
  ROLE: '角色管理',
  MENU: '菜单管理',
  DEPARTMENT: '部门管理',
  DEPT: '部门管理',
  IP_BLOCK: 'IP 封禁',
  AUDIT: '审计记录',
  CAMERA: '相机管理',
  CAMERA_DEVICE: '相机设备',
  CAMERA_CHANNEL: '相机通道',
  CAMERA_GROUP: '视频分组',
  CAMERA_SCOPE: '相机授权',
  CAMERA_STATUS: '相机状态',
  PREVIEW: '实时预览',
  PREVIEW_NODE: '预览节点',
  STORAGE: '图床管理',
  STORAGE_INSTANCE: '图床实例',
  STORAGE_SCOPE: '图床范围',
}

const sectionReasonNames: Record<string, string> = {
  SERVER_SNAPSHOT_STALE: '主机采集结果已过期或暂不可用，当前展示缓存/降级状态',
  SERVER_SNAPSHOT_TIMEOUT: '主机资源采集超时，请稍后刷新重试',
  SERVER_SNAPSHOT_INTERRUPTED: '主机资源采集被中断，请稍后刷新',
  SERVICE_UNHEALTHY: '存在不可达或异常的项目服务，请核对下方服务列表',
  PREVIEW_NODE_ATTENTION: '存在状态未知或异常的预览/ZLM节点',
  STORAGE_INSTANCE_ABNORMAL: '存在访问异常的图床实例，请前往图床管理核对',
  CAMERA_OBSERVATION_FAILED: '存在最近巡检不可访问的通道',
  SECURITY_ATTENTION: '存在生效中的 IP 封禁或留存安全告警',
  ONLINE_USERS_UNAVAILABLE: 'Redis 在线会话统计暂不可用，其余治理指标正常',
  SECTION_QUERY_FAILED: '该区块聚合查询异常，已自动隔离降级，不影响其他区块展示',
}

export function formatServiceStatus(status: string): string {
  return serviceStatusNames[status] || status
}

export function serviceStatusTagType(status: string): 'success' | 'info' | 'warning' | 'danger' {
  if (status === 'RUNNING' || status === 'REACHABLE') return 'success'
  if (status === 'NOT_CONFIGURED') return 'info'
  return 'danger'
}

export function formatBrand(code: string): string {
  const upper = code.trim().toUpperCase()
  return brandNames[upper] || code
}

export function formatAccessCategory(code: string): string {
  return accessCategoryNames[code] || code
}

export function formatNodeKind(kind: string): string {
  return nodeKindNames[kind] || kind
}

export function formatNodeMode(mode: string): string {
  return nodeModeNames[mode] || mode
}

export function formatNodeState(state: string): string {
  return nodeStateNames[state] || state
}

export function formatStorageStatus(status: string): string {
  return storageStatusNames[status] || status
}

export function storageStatusTagType(status: string): 'success' | 'info' | 'danger' {
  if (status === 'ACCESSIBLE') return 'success'
  if (status === 'UNCHECKED') return 'info'
  return 'danger'
}

export function formatTargetType(code: string): string {
  return targetTypeNames[code] || code
}

export function formatSectionReason(code: string | null): string {
  if (!code) return ''
  return sectionReasonNames[code] || `状态提示：${code}`
}

export function formatTimeShort(iso: string | null | undefined): string {
  if (!iso) return '—'
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  const hours = String(date.getHours()).padStart(2, '0')
  const minutes = String(date.getMinutes()).padStart(2, '0')
  return `${hours}:${minutes}`
}

export function formatMonthDay(isoDate: string): string {
  const parts = isoDate.split('-')
  if (parts.length === 3) return `${parts[1]}-${parts[2]}`
  return isoDate
}
