import { describe, expect, it } from 'vitest'
import { ApiRequestError } from '../../../lib/http/error'
import { previewFailure, previewDiagnosticText } from './failure'

const traceId = 'abcdef0123456789abcdef0123456789'
const timestamp = '2026-10-17T02:00:00Z'

describe('preview diagnostic boundary', () => {
  it('preserves request and resource identity without including response data', () => {
    const failure = previewFailure(
      new ApiRequestError('SOURCE_UNAVAILABLE', '上游暂不可用', {
        traceId,
        timestamp,
        data: { password: 'do-not-display', rtsp: 'rtsp://secret' },
      }),
      {
        cameraId: '10',
        cameraName: '门口',
        streamProfileId: '20',
        profileName: '主码流',
        leaseId: 'lease-1',
      },
    )
    expect(failure).toMatchObject({
      code: 'SOURCE_UNAVAILABLE',
      message: '暂时无法连接相机，请稍后重试。',
      traceId,
      timestamp,
      cameraId: '10',
      streamProfileId: '20',
      leaseId: 'lease-1',
      requestCode: null,
    })
    expect(JSON.stringify(failure)).not.toContain('do-not-display')
    expect(JSON.stringify(failure)).not.toContain('rtsp://')
  })

  it('keeps cleanup classification and its underlying request trace together', () => {
    const request = new ApiRequestError('REQUEST_TIMEOUT', '请求超时', { traceId, timestamp })
    const failure = previewFailure(new Error('LEASE_RELEASE_FAILED', { cause: request }), {
      leaseId: 'lease-1',
    })
    expect(failure).toMatchObject({
      code: 'LEASE_RELEASE_FAILED',
      requestCode: 'REQUEST_TIMEOUT',
      traceId,
      timestamp,
      leaseId: 'lease-1',
    })
    expect(failure.message).toContain('还未确认关闭')
  })

  it.each([
    ['PREVIEW_CAPACITY', '这路画面暂时无法增加观看人数'],
    ['PREVIEW_CAPACITY_EXCEEDED', '全站观看数量已达上限'],
    ['NODE_MEDIA_UNAVAILABLE', '预览服务暂不可用'],
    ['VIDEO_DECODE_FAILED', '当前视频格式无法播放'],
    ['UNKNOWN_FAILURE', '暂时无法打开这路画面'],
  ])(
    'translates %s without passing upstream strings or free text into copied reports',
    (code, message) => {
      const failure = previewFailure(
        new ApiRequestError(code, 'secret rtsp://user:pass@host', { traceId, timestamp }),
        {
          cameraId: '123',
          cameraName: 'secret',
          profileName: 'secret',
          streamProfileId: '345',
          leaseId: 'secret',
        },
      )
      expect(failure.message).toContain(message)
      expect(failure.message).not.toContain('secret')
      const copy = previewDiagnosticText(failure)
      expect(copy).toContain(code)
      expect(copy).toContain('通道 123')
      expect(copy).toContain('码流 345')
      expect(copy).toContain(traceId)
      expect(copy).not.toContain('secret')
    },
  )

  it('does not display raw browser exception text or invalid diagnostic metadata', () => {
    const failure = previewFailure(new Error('rtsp://user:password@camera/private'))
    expect(failure.code).toBe('PREVIEW_FAILED')
    expect(failure.message).not.toContain('password')
    const invalid = previewFailure(
      new ApiRequestError('SOURCE_UNAVAILABLE', '不可用', {
        traceId: 'not-a-trace',
        timestamp: 'invalid',
        receivedAt: 'invalid',
      }),
    )
    expect(invalid.traceId).toBeNull()
    expect(Number.isFinite(Date.parse(invalid.timestamp))).toBe(true)
  })
})
