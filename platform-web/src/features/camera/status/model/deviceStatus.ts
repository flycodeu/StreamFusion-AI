import type { CameraDeviceGroup } from '../../device/api/types'

export function deviceStatus(device: Pick<CameraDeviceGroup, 'statusSummary'>) {
  const summary = device.statusSummary
  const state = summary?.state ?? 'NEVER'
  const labels = {
    ACCESSIBLE: '上次连接正常',
    FAILED: '上次连接异常',
    PARTIAL: '部分未确认 / 异常',
    CHECKING: '检测中',
    STALE: '配置已变更',
    NEVER: '未检测',
  }
  return {
    label: labels[state],
    tone:
      state === 'ACCESSIBLE'
        ? ('success' as const)
        : state === 'FAILED' || state === 'PARTIAL'
          ? ('warning' as const)
          : ('info' as const),
  }
}
