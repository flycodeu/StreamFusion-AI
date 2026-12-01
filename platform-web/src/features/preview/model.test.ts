import { describe, expect, it } from 'vitest'
import type { PreviewChannel } from './api/types'
import { defaultPlaybackProfile, selectProfile } from './model'
import { previewReason } from '../../lib/media/previewReason'
import { deviceLayout, layoutCount, MAX_PREVIEW_SLOTS } from './workspace/layouts'

const channel = (cameraId: string): PreviewChannel => ({
  channelId: cameraId,
  name: `通道${cameraId}`,
  deviceId: '1',
  deviceName: '双通道相机',
  profiles: [
    {
      streamProfileId: `${cameraId}1`,
      label: 'Profile',
      usage: 'MAIN',
      enabled: true,
      configured: true,
      videoCodec: 'H264',
      width: 1920,
      height: 1080,
      frameRate: 25,
      bitrateKbps: 4000,
    },
  ],
})
describe('preview catalog selection', () => {
  it('explains restart reconciliation without promising playback restoration', () => {
    expect(previewReason('PREVIEW_RECOVERY_REQUIRED')).toContain('重启后的预览资源正在核对')
    expect(previewReason('PREVIEW_RECOVERY_REQUIRED')).toContain('管理员')
  })
  it('does not silently play main stream when auxiliary stream is missing', () => {
    expect(selectProfile(channel('1'), 'SUB')).toBeNull()
    expect(selectProfile(channel('1'), 'MAIN')?.streamProfileId).toBe('11')
  })
  it('plays a manually registered stream whose usage is unknown', () => {
    const manual = channel('1')
    manual.profiles[0]!.usage = 'UNKNOWN'
    expect(selectProfile(manual, 'SUB')?.streamProfileId).toBe('11')
  })
  it('ignores disabled or unconfigured profiles', () => {
    const row = channel('1')
    row.profiles[0]!.enabled = false
    expect(selectProfile(row, 'MAIN')).toBeNull()
    row.profiles[0]!.enabled = true
    row.profiles[0]!.configured = false
    expect(selectProfile(row, 'MAIN')).toBeNull()
  })
  it('plays the configured default in a single view while the grid still prefers sub streams', () => {
    const row = channel('1')
    const main = row.profiles[0]!
    row.profiles.push(
      { ...main, streamProfileId: '12', usage: 'SUB' },
      { ...main, streamProfileId: '13', usage: 'CUSTOM' },
    )
    row.defaultPreviewProfileId = '13'
    expect(defaultPlaybackProfile(row)?.streamProfileId).toBe('13')
    expect(selectProfile(row, 'SUB')?.streamProfileId).toBe('12')
  })
  it('uses an available stream when the configured default can no longer play', () => {
    const row = channel('1')
    const main = row.profiles[0]!
    row.profiles.push({ ...main, streamProfileId: '12', usage: 'SUB', enabled: false })
    row.defaultPreviewProfileId = '12'
    expect(defaultPlaybackProfile(row)?.streamProfileId).toBe('11')
    expect(selectProfile(row, 'SUB')).toBeNull()
    main.configured = false
    expect(defaultPlaybackProfile(row)).toBeUndefined()
  })
  it('fits two channels in a 1 by 2 layout and keeps the 1 plus 5 layout to six slots', () => {
    expect(deviceLayout(2)).toBe('2')
    expect(deviceLayout(7)).toBe('8')
    expect(layoutCount('1+5')).toBe(6)
  })
  it('uses eight by eight for larger cameras and caps the grid at 64 slots', () => {
    expect(deviceLayout(16)).toBe('16')
    expect(deviceLayout(17)).toBe('25')
    expect(deviceLayout(100)).toBe('64')
    expect(layoutCount('64')).toBe(MAX_PREVIEW_SLOTS)
  })
})
