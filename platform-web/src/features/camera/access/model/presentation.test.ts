import { describe, expect, it } from 'vitest'
import type { AccessAdapter } from '../api/types'
import {
  accessJobLabel,
  accessJobMessage,
  accessMethodLabel,
  connectionLabel,
  importItemMessage,
} from './presentation'

describe('adapter metadata and job context', () => {
  it('prefers server labels and displays new adapter types without a client release', () => {
    const adapters = [
      { type: 'HIKVISION', label: '海康新版接入' },
      { type: 'NEW_VENDOR', label: '新品牌设备' },
    ] as AccessAdapter[]
    expect(accessMethodLabel('HIKVISION', adapters)).toBe('海康新版接入')
    expect(accessMethodLabel('NEW_VENDOR', adapters)).toBe('新品牌设备')
    expect(connectionLabel('NEW_VENDOR', 'DEVICE', adapters)).toBe('新品牌设备')
    expect(accessMethodLabel('HIKVISION')).toBe('海康设备')
    expect(accessMethodLabel('RTSP')).toBe('RTSP')
    expect(accessMethodLabel('CRTSP')).toBe('CRTSP')
    expect(
      accessMethodLabel('RTSP', [{ type: 'RTSP', label: '已知 RTSP 地址' } as AccessAdapter]),
    ).toBe('RTSP')
    expect(
      accessMethodLabel('CRTSP', [
        { type: 'CRTSP', label: 'cRTSP（相机主动推流）' } as AccessAdapter,
      ]),
    ).toBe('CRTSP')
    expect(accessMethodLabel('FUTURE')).toBe('FUTURE')
    expect(connectionLabel(null, 'PLATFORM')).toBe('平台连接')
  })
  it('distinguishes a catalog read, network scan and import with the same status', () => {
    expect(accessJobLabel({ kind: 'CATALOG', status: 'RUNNING' })).toBe('正在读取设备')
    expect(accessJobLabel({ kind: 'SCAN', status: 'RUNNING' })).toBe('正在搜索')
    expect(accessJobLabel({ kind: 'BULK_IMPORT', status: 'RUNNING' })).toBe('正在导入')
  })
  it('does not invent reasons or use backend hints for unknown jobs and import items', () => {
    const diagnostic = {
      reasonCode: 'UNKNOWN_VENDOR_ERROR',
      actionHint: 'raw internal details',
      occurredAt: null,
      originTraceId: null,
    }
    expect(accessJobMessage({ kind: 'BULK_IMPORT', diagnostic })).toBe(
      '导入未全部完成，请核对导入结果。',
    )
    expect(accessJobMessage({ kind: 'SCAN', diagnostic })).toBe(
      '搜索未完成，请核对搜索范围后重试。',
    )
    expect(importItemMessage(diagnostic.reasonCode)).toBe('这台相机未导入，请联系管理员核对。')
    expect(importItemMessage(null)).not.toContain('资料')
  })
})
