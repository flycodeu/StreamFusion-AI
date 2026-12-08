export class ApiError extends Error {
  status: number
  code: string
  traceId: string | null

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
    throw new ApiError(0, 'NETWORK_ERROR', '无法连接到节点服务，请确认 node-agent 正在运行')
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

  return payload as T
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

export function errorText(err: unknown, fallback = '操作失败，请重试'): string {
  if (err instanceof ApiError) {
    const parts = [err.message]
    if (err.code) parts.push(`错误码: ${err.code}`)
    if (err.traceId) parts.push(`traceId: ${err.traceId}`)
    if (parts.length === 1) return err.message
    return `${parts[0]}（${parts.slice(1).join('，')}，请检查节点与 Runtime 状态后重试）`
  }
  if (err instanceof Error && err.message) return err.message
  return fallback
}
