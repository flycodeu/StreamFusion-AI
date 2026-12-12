import { ApiRequestError } from './error'
import { isTraceId } from './traceId'
import { fieldNames, validationFieldLabel } from './presentation'
import { formatDateTime } from '../../utils/dateTime'

// Only local copy reaches the operator. The transport still retains its original metadata.
const messages: Readonly<Record<string, string>> = {
  USERNAME_TAKEN: '这个账号已有人使用，请更换账号。',
  PROTECTED_ACCOUNT: '请到个人中心修改本人资料。受保护的账号请联系超级管理员处理。',
  CURRENT_PASSWORD_INVALID: '原密码不正确，请重新输入。',
  INITIAL_PASSWORD_UNAVAILABLE: '暂时无法设置初始密码，请联系管理员。',
  PASSWORD_CHANGE_REQUIRED: '请先修改密码。',
  IP_BLOCKED: '当前网络的访问已受限，请联系管理员。',
  CSRF_INVALID: '页面已过期，请刷新后重试。',
  CSRF_UNAVAILABLE: '页面还没准备好，请刷新后重试。',
  VERSION_EXHAUSTED: '暂时无法保存，请联系管理员维护。',
  VALIDATION_ERROR: '请检查填写的内容和必填项。',
  VERSION_CONFLICT: '资料已更新，请刷新后核对最新内容。',
  PRECONDITION_FAILED: '资料已更新，请刷新后核对最新内容。',
  PRECONDITION_REQUIRED: '请重新打开最新资料后再操作。',
  CONFLICT: '操作与当前状态冲突，请核对名称、使用情况或最新状态。',
  CAMERA_REFERENCED: '这台相机仍在使用，请先解除关联。',
  CAMERA_PLATFORM_TIMEOUT: '连接视频平台超时，暂时无法加载目录。',
  CAMERA_PLATFORM_TLS_FAILED: '无法安全连接视频平台，请联系管理员。',
  CAMERA_PLATFORM_UNREACHABLE: '暂时无法连接视频平台，请检查网络或联系管理员。',
  CAMERA_PLATFORM_AUTH_FAILED: '视频平台验证未通过，请联系管理员核对连接资料和访问权限。',
  CAMERA_PLATFORM_NETWORK_BLOCKED: '此平台地址不在允许接入的范围内，请联系管理员。',
  CAMERA_PLATFORM_PROTOCOL_ERROR: '暂时无法读取视频平台目录，请联系管理员核对连接设置。',
  CAMERA_PLATFORM_REJECTED: '视频平台拒绝读取目录，请联系管理员核对访问权限。',
  TASK_PREVIEW_NODE_UNAVAILABLE: '暂时看不到带检测框的画面，请稍后重新连接。',
  TASK_PREVIEW_NODE_NOT_CONFIGURED: '检测画面尚未配置，请联系管理员。',
  TASK_PREVIEW_NOT_RUNNING: '任务尚未运行，请先确认任务状态。',
  TASK_PREVIEW_DISABLED: '此任务已关闭检测画面。',
  SCENARIO_IN_USE: '还有任务使用这个场景。可以停用场景并保留记录。',
  CATEGORY_IN_USE: '还有场景使用这个分类，请先为这些场景更换分类。',
  STORAGE_SCOPE_OVERLAP: '所选存储范围与已有目录重叠，请选择其他目录。',
  STORAGE_CHECK_REQUIRED: '请先按当前设置完成存储检查。',
  STORAGE_DELETE_UNSUPPORTED: '暂时无法安全删除文件，当前仅可查看。',
  STORAGE_TASK_BUSY: '已有任务正在处理，请查看任务记录。',
  STORAGE_PLAN_STALE: '清理计划已过期或设置已变化，请重新预览。',
  STORAGE_OBJECT_CHANGED: '文件已变化，请刷新后重新选择。',
  STORAGE_FILE_EXISTS: '同名文件已存在，请重命名后上传。',
  STORAGE_UPSTREAM_ERROR: '暂时无法访问存储，请查看任务记录或联系管理员。',
  STORAGE_RANGE_INVALID: '暂时无法读取这部分内容，请重新打开文件。',
  STORAGE_SELECTION_EXPIRED: '操作超过时限，请刷新后重新选择。',
  STORAGE_DELETE_NOT_CONFIRMED: '暂时无法确认删除结果，请查看任务记录。',
  API_DOCS_DISABLED: '当前环境未启用接口文档。',
  INVALID_REQUEST: '操作未提交，请检查填写的内容。',
  REQUEST_CANCELLED: '操作已取消。',
  INVALID_RESPONSE: '未能读取操作结果，请刷新页面核对。',
  PAYLOAD_TOO_LARGE: '提交的内容过多，请减少数量或缩小范围。',
  UNSUPPORTED_MEDIA_TYPE: '当前文件或内容格式不受支持，请检查后重试。',
}

export function operatorErrorMessage(error: unknown, action?: string): string {
  const unavailable = action ? `暂时无法${action}` : '操作未完成'
  if (!(error instanceof ApiRequestError)) return unavailable + '，请稍后重试。'
  const { code, status, retryAfter } = error
  if (
    status == null &&
    !error.traceId &&
    (code === 'CLIENT_FEEDBACK' || code === 'VALIDATION_ERROR') &&
    error.message
  )
    return error.message
  if (code === 'NETWORK_ERROR')
    return action
      ? unavailable + '，请检查网络连接。'
      : '网络连接中断，请检查网络连接后核对操作结果。'
  if (code === 'REQUEST_TIMEOUT')
    return action ? unavailable + '，等待响应超时。' : '服务响应时间较长，请先核对操作结果。'
  if (Object.hasOwn(messages, code)) return messages[code]!
  if (code === 'UNAUTHORIZED' || status === 401) return '登录已过期，请重新登录后继续。'
  if (code === 'FORBIDDEN' || status === 403) return '当前账号没有操作权限，请联系管理员。'
  if (code === 'NOT_FOUND' || status === 404) return '找不到这条记录或已无法查看，请刷新列表。'
  if (status === 412) return messages.VERSION_CONFLICT!
  if (status === 409) return messages.CONFLICT!
  if (code === 'RATE_LIMITED' || status === 429)
    return retryAfter && Number.isSafeInteger(retryAfter) && retryAfter > 0
      ? `操作过于频繁，请在 ${retryAfter} 秒后重试。`
      : '操作过于频繁，请稍后重试。'
  if (action) return unavailable + '，请稍后重试。'
  if (code === 'DEPENDENCY_UNAVAILABLE' || (status && status >= 500))
    return '服务暂不可用，请稍后核对操作结果。'
  return '操作未完成，请核对当前状态。仍有问题时请联系管理员。'
}

export function fieldFeedback(
  error: unknown,
  overrides?: Readonly<Record<string, string>>,
): string[] {
  if (
    !(error instanceof ApiRequestError) ||
    error.code !== 'VALIDATION_ERROR' ||
    !error.data ||
    typeof error.data !== 'object' ||
    !('fieldErrors' in error.data)
  )
    return []
  const fields: unknown = error.data.fieldErrors
  if (!Array.isArray(fields) || fields.length > 20) return []
  const messages = new Set<string>()
  for (const entry of fields) {
    if (!entry || typeof entry.field !== 'string' || entry.code !== 'INVALID') continue
    const key = entry.field
    if (key === 'networkPolicyKey')
      messages.add('请核对设备地址或搜索范围。地址正确时，请联系管理员检查允许接入的网段或域名。')
    else if (key === 'moduleKey')
      messages.add('业务模块：新建页面的唯一标识须对应已实现的模块，请核对菜单配置。')
    else if (key === 'componentKey') messages.add('页面文件：请核对页面路径与已发布的页面文件。')
    else if (Object.hasOwn(fieldNames, key) || (overrides && Object.hasOwn(overrides, key)))
      messages.add(`${validationFieldLabel(key, overrides)}：格式不正确，请检查后重试。`)
  }
  return [...messages]
}

export function diagnosticSummary(error: unknown, action?: string) {
  if (!(error instanceof ApiRequestError) || !/^[A-Z][A-Z0-9_]{0,79}$/.test(error.code)) return null
  if (error.code === 'VALIDATION_ERROR' || error.code === 'INVALID_REQUEST') return null
  const traceId = isTraceId(error.traceId) ? error.traceId : null
  if (!traceId && !error.status && !['NETWORK_ERROR', 'REQUEST_TIMEOUT'].includes(error.code))
    return null
  const time = error.timestamp || error.receivedAt
  const lines = [action, formatDateTime(time), error.code, traceId && '请求标识 ' + traceId].filter(
    Boolean,
  )
  return { traceId, time, text: lines.join(' · ') }
}
