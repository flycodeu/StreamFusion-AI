export class ApiError extends Error {
  status: number
  code: string
  traceId: string | null
  readonly time = new Date().toISOString()

  constructor(status: number, code: string, message: string, traceId: string | null = null) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.traceId = traceId
  }
}

let unauthorizedHook: (() => void) | null = null
let csrfCache: string | null = null
let csrfDirty = false

export function setUnauthorizedHandler(handler: () => void): void {
  unauthorizedHook = handler
}

export function setCsrfToken(token: string | null): void {
  csrfCache = token
  if (token !== null) csrfDirty = false
}

function readCsrfCookie(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)csrftoken=([^;]+)/)
  return match ? decodeURIComponent(match[1]) : null
}

export async function ensureCsrfToken(force = false): Promise<string> {
  if (!force && !csrfDirty) {
    const existing = readCsrfCookie() || csrfCache
    if (existing) return existing
  }
  let res: Response
  try {
    res = await fetch('/node/api/auth/csrf/', {
      method: 'GET',
      credentials: 'same-origin',
      headers: { Accept: 'application/json' },
    })
  } catch {
    throw new ApiError(0, 'CSRF_FETCH_FAILED', '无法获取安全校验凭证')
  }
  if (!res.ok) throw new ApiError(res.status, 'CSRF_FETCH_FAILED', '无法获取安全校验凭证')
  const data = (await res.json()) as { csrfToken?: string }
  csrfCache = data.csrfToken ?? readCsrfCookie()
  csrfDirty = false
  if (!csrfCache) throw new ApiError(500, 'CSRF_UNAVAILABLE', '安全校验凭证缺失')
  return csrfCache
}

export interface RequestParams {
  method?: 'GET' | 'POST' | 'PATCH' | 'PUT' | 'DELETE'
  body?: unknown
  params?: Record<string, string | number | boolean | undefined | null>
  signal?: AbortSignal
  skipUnauthorizedRedirect?: boolean
}

function buildUrl(
  path: string,
  params?: Record<string, string | number | boolean | undefined | null>,
): string {
  const url = new URL(path, window.location.origin)
  if (params) {
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined && value !== null && value !== '') {
        url.searchParams.set(key, String(value))
      }
    }
  }
  return url.pathname + url.search
}

export async function requestJson<T>(path: string, options: RequestParams = {}): Promise<T> {
  return (await requestJsonWithTrace<T>(path, options)).data
}

export async function requestJsonWithTrace<T>(path: string, options: RequestParams = {}) {
  const method = options.method ?? 'GET'
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (method !== 'GET') {
    headers['X-CSRFToken'] = await ensureCsrfToken()
  }
  let body: string | undefined
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
    body = JSON.stringify(options.body)
  }

  let response: Response
  try {
    response = await fetch(buildUrl(path, options.params), {
      method,
      headers,
      body,
      credentials: 'same-origin',
      signal: options.signal,
    })
  } catch (err) {
    if ((err as { name?: string })?.name === 'AbortError') {
      throw new ApiError(0, 'REQUEST_ABORTED', '请求已取消')
    }
    throw new ApiError(0, 'NETWORK_ERROR', '无法连接到节点服务，请确认 node-agent 正在运行')
  }

  const traceId = response.headers.get('X-Trace-Id')
  let payload: unknown = null
  const contentType = response.headers.get('Content-Type') ?? ''
  if (contentType.includes('application/json')) {
    try {
      payload = await response.json()
    } catch {
      payload = null
    }
  }

  if (!response.ok) {
    const obj = (typeof payload === 'object' && payload !== null ? payload : {}) as {
      code?: string
      message?: string
    }
    const code = obj.code || `HTTP_${response.status}`
    const message = obj.message || `请求失败（HTTP ${response.status}）`
    if (response.status === 401 && !options.skipUnauthorizedRedirect) {
      unauthorizedHook?.()
    }
    if (code === 'CSRF_INVALID') {
      csrfCache = null
      csrfDirty = true
    }
    throw new ApiError(response.status, code, message, traceId)
  }

  if (payload == null && response.status !== 204) {
    throw new ApiError(response.status, 'INVALID_RESPONSE', '未收到有效的返回结果', traceId)
  }
  return { data: payload as T, traceId, status: response.status }
}

export async function uploadFormFile<T>(
  path: string,
  file: File,
  fieldName = 'file',
): Promise<T> {
  const formData = new FormData()
  formData.append(fieldName, file)
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'X-CSRFToken': await ensureCsrfToken(),
  }

  let response: Response
  try {
    response = await fetch(path, {
      method: 'POST',
      headers,
      body: formData,
      credentials: 'same-origin',
    })
  } catch {
    throw new ApiError(0, 'NETWORK_ERROR', '无法连接到节点服务，请确认 node-agent 正在运行')
  }

  const traceId = response.headers.get('X-Trace-Id')
  let payload: unknown = null
  const contentType = response.headers.get('Content-Type') ?? ''
  if (contentType.includes('application/json')) {
    try {
      payload = await response.json()
    } catch {
      payload = null
    }
  }

  if (!response.ok) {
    const obj = (typeof payload === 'object' && payload !== null ? payload : {}) as {
      code?: string
      message?: string
    }
    const code = obj.code || `HTTP_${response.status}`
    const message = obj.message || `上传失败（HTTP ${response.status}）`
    if (response.status === 401) unauthorizedHook?.()
    if (code === 'CSRF_INVALID') {
      csrfCache = null
      csrfDirty = true
    }
    throw new ApiError(response.status, code, message, traceId)
  }

  if (payload == null) {
    throw new ApiError(response.status, 'INVALID_RESPONSE', '未收到有效的上传结果', traceId)
  }
  return payload as T
}

export async function requestText(path: string, signal?: AbortSignal): Promise<string> {
  let response: Response
  try {
    response = await fetch(path, {
      method: 'GET',
      credentials: 'same-origin',
      signal,
    })
  } catch (err) {
    if ((err as { name?: string })?.name === 'AbortError') {
      throw new ApiError(0, 'REQUEST_ABORTED', '请求已取消')
    }
    throw new ApiError(0, 'NETWORK_ERROR', '无法连接到节点服务，请确认 node-agent 正在运行')
  }
  const traceId = response.headers.get('X-Trace-Id')
  if (!response.ok) {
    if (response.status === 401) unauthorizedHook?.()
    let message = '读取内容失败'
    let code = `HTTP_${response.status}`
    if ((response.headers.get('Content-Type') ?? '').includes('application/json')) {
      try {
        const obj = (await response.json()) as { code?: string; message?: string }
        if (obj.code) code = obj.code
        if (obj.message) message = obj.message
      } catch {
        // ignore parse failure
      }
    }
    throw new ApiError(response.status, code, message, traceId)
  }
  try {
    return await response.text()
  } catch (err) {
    if ((err as { name?: string })?.name === 'AbortError') {
      throw new ApiError(0, 'REQUEST_ABORTED', '请求已取消')
    }
    throw new ApiError(0, 'NETWORK_ERROR', '读取响应内容中断，请重试')
  }
}

const uncertainWrite = '暂时无法确认操作结果，请先刷新核对，避免重复提交。'

// Only local copy belongs in feedback. Response messages can include addresses and service internals.
export function errorText(
  err: unknown,
  fallback = '操作未完成，请稍后重试。',
  mode: 'read' | 'write' | 'login' = 'read',
): string {
  if (!(err instanceof ApiError)) return mode === 'write' ? uncertainWrite : fallback
  const { code, status } = err
  if (code === 'CSRF_INVALID' || code === 'CSRF_FETCH_FAILED' || code === 'CSRF_UNAVAILABLE') {
    return '安全验证未完成，请刷新页面后重试。'
  }
  if (status === 429 || code === 'RATE_LIMITED') return '操作过于频繁，请稍后再试。'
  if (mode === 'login') {
    if (code === 'LOGIN_FAILED' || status === 401) return '登录失败，请检查账号和密码。'
    if (code === 'VALIDATION_ERROR') return '请输入账号和密码。'
    return '暂时无法登录，请检查网络后重试。'
  }
  if (status === 401 || code === 'UNAUTHORIZED') return '登录已过期，请重新登录。'
  switch (code) {
    case 'INVALID_PASSWORD': return '当前密码不正确，请重新输入。'
    case 'USERNAME_TAKEN': return '这个账号已被使用，请换一个账号。'
    case 'SELF_PROTECTED': return '无法对当前登录账号执行此操作。'
    case 'VALIDATION_ERROR':
    case 'INVALID_PARAMS': return '请检查填写的内容后重新提交。'
    case 'INVALID_LOCAL_TASK': return '请检查任务名称、视频源和场景设置。'
    case 'INVALID_VIDEO_UPLOAD':
    case 'INVALID_VIDEO_FILE': return '无法使用这个视频，请检查文件格式和大小。'
    case 'SOURCE_DECRYPT_FAILED': return '无法读取已保存的视频源，请重新填写。'
    case 'PROBE_FAILED': return '无法获取画面，请检查视频源后重试。'
    case 'MODEL_CAPACITY_EXCEEDED': return '模型可用名额已满，请联系管理员调整。'
    case 'CAPACITY_EXCEEDED': return '节点运行的任务已达上限，请联系管理员调整。'
    case 'RUN_NOT_FOUND': return '找不到正在运行的任务，请刷新列表查看状态。'
    case 'PREVIEW_FORBIDDEN': return '当前画面未开放预览，请联系管理员。'
    case 'PREVIEW_CONFLICT': return '当前无法预览，请刷新列表查看任务状态。'
    case 'PREVIEW_STREAM_NOT_READY': return '画面还未准备好，请稍后重连。'
    case 'ZLM_NOT_CONFIGURED':
    case 'FFMPEG_NOT_FOUND': return '预览服务暂不可用，请联系管理员。'
    case 'WEBRTC_FAILED': return '连接画面失败，请稍后重连。'
    case 'PLAYBACK_UNSUPPORTED': return '当前浏览器不支持预览，请更换浏览器。'
    case 'IMAGE_NOT_AVAILABLE':
    case 'STAGING_FILE_MISSING': return '图片暂不可用，请联系管理员检查图片是否存在。'
    case 'RUNTIME_REJECTED': return '任务未能启动，请检查设置或联系管理员。'
  }
  if (status === 403 || code === 'FORBIDDEN') return '你没有此操作的权限，请联系管理员。'
  if (status === 404) return '找不到对应的内容，请刷新后查看。'
  if (status === 409) return '当前状态不允许此操作，请刷新后核对。'
  if (status === 413) return '文件过大，请选择较小的文件。'
  if (mode === 'write' && (status === 0 || status === 408 || status >= 500 || code === 'INVALID_RESPONSE')) {
    return uncertainWrite
  }
  return fallback
}

export function diagnosticId(value: unknown): string {
  return typeof value === 'string' && /^[a-zA-Z0-9_-]{1,128}$/.test(value) ? value : ''
}
