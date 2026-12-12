import assert from 'node:assert/strict'
import test from 'node:test'
import { ApiError, diagnosticId, errorText, requestJson, requestJsonWithTrace } from '../src/api/client.ts'
import { taskScenarioNames } from '../src/features/tasks/localTypes.ts'
import {
  desiredStateLabel,
  failureAdvice,
  platformTaskName,
  requestHint,
  runStateLabel,
} from '../src/features/tasks/taskStates.ts'

const serverMessage = 'Runtime Worker rtsp://name:secret@example.test/video'
const traceId = '9'.repeat(32)

test('读取失败仅使用操作提示，排查信息可单独取用', () => {
  const error = new ApiError(503, 'SERVICE_UNAVAILABLE', serverMessage, traceId)
  assert.equal(errorText(error, '暂时无法读取任务'), '暂时无法读取任务')
  assert.equal(errorText(new Error(serverMessage), '请刷新'), '请刷新')
  assert.equal(diagnosticId(error.code), 'SERVICE_UNAVAILABLE')
  assert.equal(diagnosticId(error.traceId), traceId)
  assert.ok(Number.isFinite(Date.parse(error.time)))
  assert.equal(diagnosticId(serverMessage), '')
  assert.equal(diagnosticId('token=secret'), '')
  assert.equal(diagnosticId(['NOT_AN_ID']), '')
})

test('首次登录与会话过期分开提示，未知错误不推测密码错误', () => {
  const error = new ApiError(401, 'LOGIN_FAILED', serverMessage, traceId)
  assert.match(errorText(error, '', 'login'), /账号和密码/)
  assert.match(errorText(error), /重新登录/)
  assert.doesNotMatch(errorText(new ApiError(503, 'UNKNOWN', serverMessage), '', 'login'), /密码|Runtime/)
  assert.match(errorText(new ApiError(429, 'RATE_LIMITED', serverMessage), '', 'login'), /稍后/)
})

test('写入结果未知时先核对，明确拒绝时按具体原因反馈', () => {
  for (const error of [
    new ApiError(0, 'NETWORK_ERROR', serverMessage),
    new ApiError(503, 'SERVICE_UNAVAILABLE', serverMessage),
    new ApiError(200, 'INVALID_RESPONSE', serverMessage),
    new Error(serverMessage),
  ]) {
    assert.match(errorText(error, '请再次提交', 'write'), /先刷新核对/)
  }
  assert.match(errorText(new ApiError(409, 'CAPACITY_EXCEEDED', serverMessage), '', 'write'), /任务已达上限/)
  assert.match(errorText(new ApiError(403, 'FORBIDDEN', serverMessage), '', 'write'), /权限/)
  assert.match(errorText(new ApiError(0, 'CSRF_FETCH_FAILED', serverMessage), '', 'write'), /安全验证/)
})

test('预览和任务故障使用已知原因，隐去媒体地址及内部进程信息', () => {
  assert.equal(failureAdvice('STREAM_OPEN_FAILED', '西门入口'), '无法打开西门入口画面，请检查视频源。')
  assert.equal(failureAdvice('STREAM_OPEN_FAILED', serverMessage), '无法打开画面，请检查视频源。')
  assert.doesNotMatch(failureAdvice('UNKNOWN'), /Worker|Runtime|重试次数/)
  assert.doesNotMatch(errorText(new ApiError(409, 'PREVIEW_CONFLICT', serverMessage)), /Runtime|rtsp|任务已结束/)
})

test('任务实际状态与期望状态可区分，已完成的文件任务无需误报等待启动', () => {
  assert.equal(runStateLabel('FAILED'), '运行异常')
  assert.equal(runStateLabel('NEW_STATE'), '状态未知')
  assert.equal(requestHint({ desiredState: 'RUNNING', actualState: 'FAILED' }), '已请求启动')
  assert.equal(requestHint({ desiredState: 'STOPPED', actualState: 'RUNNING' }), '已请求停止')
  assert.equal(requestHint({ desiredState: 'RUNNING', actualState: 'STOPPED', phase: 'COMPLETED' }), '')
  assert.equal(requestHint({ desiredState: '已接收（期望运行）', actualState: 'RUNNING' }), '')
  assert.equal(desiredStateLabel('已接收（期望运行）'), '运行中')
})

test('任务名等于编号时补上来源，已知场景展示中文', () => {
  assert.equal(platformTaskName({ taskId: '501', taskName: '501' }), '平台任务 #501')
  assert.equal(platformTaskName({ taskId: '501', taskName: '门口' }), '门口')
  assert.equal(taskScenarioNames('helmet_missing (demo), vehicle_recognition (car)'), '未戴安全帽、车辆识别')
  assert.equal(taskScenarioNames('自定义场景、fire_detect'), '自定义场景、火焰检测')
})

test('只有成功空列表才是空结果，错误和无效响应携带定位编号', async (t) => {
  const headers = { 'X-Trace-Id': traceId, 'Content-Type': 'application/json' }
  globalThis.window = { location: { origin: 'https://example.test' } }
  t.after(() => { delete globalThis.window })
  const fetch = t.mock.method(globalThis, 'fetch', async () => Response.json({ items: [] }, { headers }))
  const result = await requestJsonWithTrace('/node/api/tasks/')
  assert.deepEqual(result.data, { items: [] })
  assert.equal(result.traceId, traceId)
  fetch.mock.mockImplementation(async () => new Response('{', { headers }))
  await assert.rejects(requestJson('/node/api/tasks/'), { code: 'INVALID_RESPONSE', traceId })
  fetch.mock.mockImplementation(async () => Response.json({ code: 'SERVER_ERROR', message: serverMessage }, { status: 503, headers }))
  await assert.rejects(requestJson('/node/api/tasks/'), { code: 'SERVER_ERROR', traceId })
})
