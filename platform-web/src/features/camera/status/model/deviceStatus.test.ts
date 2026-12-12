import { describe, it, expect } from 'vitest'
import { deviceStatus } from './deviceStatus'
import type { CameraDeviceGroup } from '../../device/api/types'

describe('device CONTROL summary', () => {
  it('retains the last result and distinguishes configuration changes from missing evidence', () => {
    const device = {
      statusSummary: { state: 'ACCESSIBLE' },
    } as CameraDeviceGroup
    expect(deviceStatus(device).label).toBe('上次连接正常')
    expect(
      deviceStatus({ ...device, statusSummary: { ...device.statusSummary!, state: 'STALE' } })
        .label,
    ).toBe('配置已变更')
    expect(deviceStatus({} as CameraDeviceGroup).label).toBe('未检测')
  })
  it('does not label failed CONTROL or a partially observed recorder as offline', () => {
    expect(deviceStatus({ statusSummary: { state: 'FAILED' } } as CameraDeviceGroup).label).toBe(
      '上次连接异常',
    )
    expect(
      deviceStatus({ statusSummary: { state: 'PARTIAL' } } as CameraDeviceGroup).label,
    ).toContain('部分')
  })
})
