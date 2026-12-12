import { describe, expect, it } from 'vitest'
import { createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { ApiRequestError } from '../../lib/http/error'
import RequestError from './RequestError.vue'

describe('request error feedback', () => {
  it('explains hidden menu module validation without exposing submitted values', async () => {
    const error = new ApiRequestError('VALIDATION_ERROR', '请检查请求参数', {
      status: 400,
      traceId: 'a'.repeat(32),
      data: {
        fieldErrors: [
          {
            field: 'moduleKey',
            code: 'INVALID',
            msg: '字段格式不正确',
            rejectedValue: 'private-value',
          },
          { field: 'phone', code: 'INVALID', msg: 'private-error-detail' },
        ],
      },
    })
    const html = await renderToString(createSSRApp(RequestError, { error }))
    expect(html).toContain('新建页面的唯一标识须对应已实现的模块')
    expect(html).toContain('电话：格式不正确')
    expect(html).not.toContain('排查信息')
    expect(html).not.toContain('private-value')
    expect(html).not.toContain('private-error-detail')
  })

  it('does not suggest refreshing a duplicate account or exhausted version', async () => {
    for (const code of ['USERNAME_TAKEN', 'VERSION_EXHAUSTED']) {
      const html = await renderToString(
        createSSRApp(RequestError, {
          error: new ApiRequestError(code, '请求被拒绝', { status: 409 }),
        }),
      )
      expect(html).not.toContain('数据已变化')
      expect(html).toContain(code === 'USERNAME_TAKEN' ? '请更换账号' : '请联系管理员维护')
    }
  })

  it.each([
    ['DEPENDENCY_UNAVAILABLE', 503, '服务暂不可用'],
    ['TASK_PREVIEW_NODE_UNAVAILABLE', 503, '暂时看不到带检测框的画面'],
    ['CAMERA_PLATFORM_TLS_FAILED', 502, '无法安全连接视频平台'],
    ['CAMERA_PLATFORM_TIMEOUT', 504, '连接视频平台超时'],
    ['HTTP_502', 502, '服务暂不可用'],
    ['INITIAL_PASSWORD_UNAVAILABLE', 503, '联系管理员'],
    ['CLIENT_FEEDBACK', 500, '服务暂不可用'],
  ] as const)('uses local copy for %s, never raw server text', async (code, status, expected) => {
    const traceId = 'b'.repeat(32)
    const error = new ApiRequestError(code, 'FFmpeg private-value', { status, traceId })
    const html = await renderToString(createSSRApp(RequestError, { error }))
    expect(html).toContain(expected)
    expect(html).not.toMatch(/FFmpeg|private-value|SF_AUTH_INITIAL_PASSWORD/)
    expect(html).toContain('复制排查信息')
    expect(html).toContain(traceId)
    expect(html.indexOf(code)).toBeGreaterThan(html.indexOf('<details'))
  })

  it('localizes unknown fields without displaying internal names or values', async () => {
    const error = new ApiRequestError('VALIDATION_ERROR', 'unknown server message', {
      status: 400,
      data: {
        fieldErrors: [
          { field: 'unknownCode', code: 'INVALID' },
          { field: '__proto__', code: 'INVALID' },
        ],
      },
    })
    const html = await renderToString(createSSRApp(RequestError, { error }))
    expect(html).toContain('请检查填写的内容')
    expect(html).not.toMatch(/unknown|__proto__/)
  })
  it('has a single action-specific recovery message and only an explicitly wired retry', async () => {
    const error = new ApiRequestError('HTTP_502', 'Bad Gateway', { status: 502 })
    const html = await renderToString(
      createSSRApp(RequestError, {
        error,
        action: '加载相机列表',
        onRetry: () => {},
        compact: true,
      }),
    )
    expect(html).toContain('暂时无法加载相机列表')
    expect(html).toContain('重新加载')
    expect(html).not.toMatch(/Bad Gateway|502/)
    const unknown = await renderToString(
      createSSRApp(RequestError, { error, advice: '请先确认启动结果。', action: '启动任务' }),
    )
    expect(unknown).toContain('请先确认启动结果。')
    expect(unknown).not.toMatch(/重新加载|重试/)
  })

  it.each([
    ['NETWORK_ERROR', '请检查网络连接'],
    ['REQUEST_TIMEOUT', '服务响应时间较长'],
  ])(
    'offers a recovery action for %s while preserving diagnostic metadata',
    async (code, advice) => {
      const html = await renderToString(
        createSSRApp(RequestError, {
          error: new ApiRequestError(code, '请求未完成', {
            traceId: 'a'.repeat(32),
            timestamp: '2026-09-26T02:30:00Z',
          }),
        }),
      )
      expect(html).toContain(advice)
      expect(html).toContain('排查信息')
      expect(html).toContain(code)
      expect(html).toContain('2026/9/26 10:30:00')
      expect(html).toContain('a'.repeat(32))
      expect(html).not.toContain('请检查输入')
    },
  )
})
