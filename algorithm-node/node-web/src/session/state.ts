import { reactive } from 'vue'
import { requestJson, setCsrfToken } from '../api/client'

export interface NodeUserInfo {
  id: number
  username: string
  isSuperuser: boolean
  role: string
}

export interface NodeRuntimeSummary {
  environment: string
  host?: string
  agentPort?: number
  runtimePort?: number
  platformMode?: string
  tlsEnabled?: boolean
  runtimeHealthy?: boolean | null
}

interface SessionPayload {
  authenticated: boolean
  user: NodeUserInfo | null
  node: NodeRuntimeSummary
  csrfToken?: string
}

export const sessionState = reactive({
  ready: false,
  authenticated: false,
  user: null as NodeUserInfo | null,
  node: { environment: 'local' } as NodeRuntimeSummary,
})

let loadingPromise: Promise<void> | null = null

function applySession(payload: SessionPayload): void {
  sessionState.authenticated = payload.authenticated
  sessionState.user = payload.user
  sessionState.node = payload.node
  if (payload.csrfToken) setCsrfToken(payload.csrfToken)
  sessionState.ready = true
}

export function clearSessionState(): void {
  sessionState.authenticated = false
  sessionState.user = null
  setCsrfToken(null)
}

export async function refreshSession(force = false): Promise<void> {
  if (loadingPromise && !force) return loadingPromise
  loadingPromise = (async () => {
    try {
      const payload = await requestJson<SessionPayload>('/node/api/auth/session/', {
        skipUnauthorizedRedirect: true,
      })
      applySession(payload)
    } finally {
      loadingPromise = null
    }
  })()
  return loadingPromise
}

export async function ensureSessionReady(): Promise<void> {
  if (sessionState.ready) return
  await refreshSession()
}

export async function signIn(username: string, password: string): Promise<void> {
  const payload = await requestJson<SessionPayload>('/node/api/auth/login/', {
    method: 'POST',
    body: { username, password },
    skipUnauthorizedRedirect: true,
  })
  applySession(payload)
}

export async function signOut(): Promise<void> {
  try {
    await requestJson('/node/api/auth/logout/', {
      method: 'POST',
      skipUnauthorizedRedirect: true,
    })
  } finally {
    clearSessionState()
  }
}

export async function changeOwnPassword(
  currentPassword: string,
  newPassword: string,
  confirmPassword: string,
): Promise<void> {
  await requestJson('/node/api/auth/password/', {
    method: 'POST',
    body: { currentPassword, newPassword, confirmPassword },
  })
}
