import type { LayerStatus, StatusCheck } from '../api/types'

import { factLabels } from './presentation'
export { executionLabels } from './presentation'
export function isTerminal(check: StatusCheck): boolean {
  return check.executionState !== 'QUEUED' && check.executionState !== 'RUNNING'
}
const reasons: Record<string, string> = {
  PLAN_REQUEST_REUSED: '巡检设置已变化，请核对已有任务后再提交',
  PLAN_ACTIVE_LIMIT: '执行中的巡检任务已达到上限',
  PLAN_TARGET_RANGE_INVALID: '巡检范围为空或超过设备数量上限',
  PLAN_TARGET_UNAVAILABLE: '巡检目标已移除或不在授权范围',
  PLAN_PROFILE_MISSING: '部分设备没有可检查的视频',
  PLAN_VERSION_CHANGED: '任务已变化，请刷新后重试',

  RTSP_ACCESSIBLE: '检查时可以连接相机并读取视频信息',
  AUTH_REJECTED: '设备登录未通过，请核对账号和密码',
  AUTH_UNSUPPORTED: '暂不支持此设备的登录方式',
  RTSP_PATH_NOT_FOUND: '找不到视频，请核对视频地址',
  RTSP_TIMEOUT: '连接相机超时，请稍后重新检查',
  RTSP_CONNECTION_FAILED: '无法连接相机，请核对设备地址和网络',
  SDP_INVALID: '无法识别设备返回的视频信息',
  RTSP_REDIRECT_REJECTED: '视频地址发生跳转，请联系管理员核对地址',
  RTSP_REJECTED: '相机拒绝了连接，请核对设备权限',
  RTSP_UNSUPPORTED: '暂不支持此设备的视频连接方式',
  RTSP_INVALID_RESPONSE: '无法识别设备返回的视频信息',
  STREAM_URI_TIMEOUT: '获取视频地址超时，请稍后重新检查',
  STREAM_URI_AUTH_REJECTED: '无法获取视频地址，请核对设备账号和密码',
  STREAM_URI_UNAVAILABLE: '暂时无法获取视频地址',
  STREAM_URI_INVALID: '设备返回的视频地址无效',
  NETWORK_BLOCKED: '设备地址不在允许接入的范围内，请联系管理员',
  INVALID_TARGET: '检查目标无效',
  PROBE_UNAVAILABLE: '检查服务暂不可用',
  DNS_UNAVAILABLE: '地址解析失败',
  WORKER_BUSY: '检查容量已满',
  PROBE_BUSY: '检查服务繁忙，请稍后再试',
  SOURCE_BUSY: '此连接正在检查',
  PROFILE_BUSY: '这路视频正在检查',
  ENDPOINT_BUSY: '设备正在检查',
  DNS_BUSY: '地址解析繁忙',
  START_BUDGET_BUSY: '已有多项检查正在启动，请稍后再试',
  QUEUE_DEADLINE_EXCEEDED: '等待执行超时',
  CANCELLED: '检查已取消',
  INTERRUPTED: '检查已中断',
  CONFIGURATION_CHANGED: '连接配置已变化',
  CAMERA_DISABLED: '通道未启用',
  PROFILE_DISABLED: '码流未启用',
  LOCATOR_NOT_CONFIGURED: '请先填写视频地址',
  RTSP_ENDPOINT_NOT_CONFIGURED: '请先设置设备地址和视频端口',
  ONVIF_MEDIA_NOT_CONFIGURED: '缺少视频信息，请重新读取设备信息',
  PROFILE_NOT_CONFIGURED: '请先启用要检查的视频',
  TARGET_UNAVAILABLE: '目标未启用、已移除或不在当前授权范围',
  UNSUPPORTED_LOCATOR: '此地址类型的连接检测尚未适配',
  FORBIDDEN: '没有手动检查权限',
  SOURCE_DISABLED: '接入来源未启用',
  TARGET_DELETED: '检查目标已删除',
  LOCATOR_INVALID: '请核对视频地址',
  SOURCE_PROTOCOL_NOT_SUPPORTED: '此接入方式的连接检测尚未适配',
  STATUS_LAYER_NOT_APPLICABLE: '此来源不支持当前检测方式',
  PLATFORM_ONLINE: '平台报告在线',
  PLATFORM_OFFLINE: '平台报告离线',
  PLATFORM_STATUS_UNKNOWN: '平台返回未知状态',
  PLATFORM_STATUS_MISSING: '平台未返回此相机的状态',
  PLATFORM_STATUS_TIMEOUT: '平台状态查询超时',
  PLATFORM_STATUS_UNAVAILABLE: '平台状态暂不可获取',
  PLATFORM_API_REJECTED: '视频平台拒绝访问，请联系管理员检查连接设置',
  PLAN_CAPACITY_EXCEEDED: '巡检容量不足，请增加检查间隔或减少目标',
  MEDIA_PLAN_CAPACITY_EXCEEDED: '视频采样容量不足，请增加检查间隔或减少目标',
  PLAN_TARGET_NOT_CHECKABLE: '部分巡检目标不可检测，请核对设备、码流配置和授权范围',
  PLAN_EXPIRED: '任务已经到期',
  CONFIGURATION_UNAVAILABLE: '连接配置暂不可用',
  CHANNEL_DISABLED: '通道未启用',
  DEVICE_DISABLED: '设备未启用',
  ACTOR_REVOKED: '检查资格已失效',
  CHECK_NO_LONGER_ACTIVE: '检查已结束或中断',
  CHECK_EXPIRED: '检查期限已过',
  SESSION_STORE_UNAVAILABLE: '会话校验服务暂不可用',
  SERVICE_RESTARTED: '服务重启，检查已中断',
  PLAN_NO_LONGER_ACTIVE: '巡检计划已停止或到期',
  MISSED_SLOT: '错过检测时间，等待下一轮',
  MEDIA_RECEIVING: '检查期间收到了视频数据',
  MEDIA_NO_FRAMES: '检查期间没有收到视频数据',
  MEDIA_EVIDENCE_INSUFFICIENT: '暂时无法确认是否收到视频数据',
  MEDIA_INSTANCE_CHANGED: '视频服务有变化，请重新检查',
  MEDIA_COUNTER_RESET: '视频数据统计已重置，请重新检查',
  MEDIA_BUSY: '视频检查繁忙',
  MEDIA_RECOVERY_REQUIRED: '上次视频检查尚未结束，请稍后重试',
  MEDIA_TIMEOUT: '视频检查超时，未取得有效结果',
  MEDIA_RUNTIME_UNAVAILABLE: '媒体服务暂不可用',
  GB_DEVICE_NOT_REGISTERED: '设备还没有连接到平台，请检查设备网络',
  GB_CHANNEL_NOT_FOUND: '平台没有返回这路通道，请核对设备目录',
  GB_INVITE_TIMEOUT: '设备响应超时，请稍后重新检查',
  GB_INVITE_REJECTED: '设备拒绝了视频请求，请联系管理员',
  GB_SDP_UNSUPPORTED: '暂不支持此设备的视频格式',
  PUSH_STREAM_NOT_ONLINE: '还没有收到设备发送的视频',
  HTTP_MEDIA_UPSTREAM_REJECTED: '视频来源拒绝了访问，请核对地址和账号',
  HTTP_MEDIA_UPSTREAM_UNAVAILABLE: '读取视频中断或超时，请稍后重试',
  HTTP_MEDIA_CAPACITY: '视频接入已达上限，请稍后重试',
}
export function reasonLabel(reasonCode: string | null): string {
  if (!reasonCode) return ''
  if (Object.hasOwn(reasons, reasonCode)) return reasons[reasonCode]!
  if (/^(GB_|INGRESS_|PUSH_STREAM_|HTTP_MEDIA_|HLS_)/.test(reasonCode))
    return '暂时无法获取视频，请联系管理员检查接入设置'
  return '原因暂不明确，请联系管理员核对'
}
export function factPresentation(profile: LayerStatus | null) {
  if (!profile) return { label: '状态未读取', tone: 'info' as const, historical: false }
  if (!profile.observation) return { label: '尚未检查', tone: 'info' as const, historical: false }
  if (!profile.configurationCurrent)
    return { label: '设置已变更，请重新检查', tone: 'info' as const, historical: true }
  if (profile.freshness !== 'CURRENT')
    return { label: '请重新检查', tone: 'info' as const, historical: true }
  return {
    label: factLabels[profile.layer][profile.observation.value],
    tone:
      profile.observation.value === 'ACCESSIBLE'
        ? ('success' as const)
        : profile.observation.value === 'FAILED'
          ? ('warning' as const)
          : ('info' as const),
    historical: false,
  }
}
