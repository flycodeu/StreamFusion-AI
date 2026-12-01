import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { AuthUser } from '../features/auth/api/types'

const auth = vi.hoisted(() => ({
  getCsrf: vi.fn(),
  getMe: vi.fn(),
  login: vi.fn(),
  logout: vi.fn(),
  changePassword: vi.fn(),
}))
const signal = vi.hoisted(() => ({ notify: vi.fn() }))
const captcha = { captchaId: '0123456789abcdef0123456789abcdef', captchaAnswer: 'A2B3C' }
vi.mock('../features/auth/api/api', () => auth)
vi.mock('./crossTab', () => ({ notifyOtherTabs: signal.notify }))
vi.mock('./rememberedLogin', () => ({
  forgetRememberedLogin: vi.fn().mockResolvedValue(undefined),
}))

const identity: AuthUser = {
  user: {
    id: '1',
    username: 'operator',
    nickname: null,
    avatarKey: null,
    phone: null,
    email: null,
    gender: 0,
    status: 1,
    mustChangePassword: false,
    version: '0',
  },
  modules: [],
  roles: [],
  routes: [],
  isSuperAdmin: false,
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((yes) => {
    resolve = yes
  })
  return { promise, resolve }
}

beforeEach(() => {
  vi.resetModules()
  vi.clearAllMocks()
  for (const mock of Object.values(auth)) mock.mockReset()
  vi.stubGlobal('location', { replace: vi.fn() })
})
afterEach(() => vi.unstubAllGlobals())

describe('shared cookie identity rebuilding', () => {
  it('clears identity immediately, reloads once, and rejects a pending old restoration', async () => {
    const { sessionState, setIdentity } = await import('./state')
    const { reloadSharedSession, restoreSession } = await import('./session')
    setIdentity(identity)
    const oldEpoch = sessionState.epoch
    const pending = deferred<{ headerName: string; token: string }>()
    auth.getCsrf.mockReturnValue(pending.promise)
    const restoring = restoreSession()
    const rejected = expect(restoring).rejects.toMatchObject({ code: 'REQUEST_CANCELLED' })

    reloadSharedSession()
    reloadSharedSession()
    expect(sessionState.epoch).toBe(oldEpoch + 1)
    expect(sessionState.me).toBeNull()
    expect(globalThis.location.replace).toHaveBeenCalledExactlyOnceWith('/login')

    pending.resolve({ headerName: 'X-CSRF-TOKEN', token: 'old' })
    await rejected
    expect(auth.getMe).not.toHaveBeenCalled()
    expect(sessionState.me).toBeNull()
  })

  it('does not restore an in-flight local login after another tab requests rebuilding', async () => {
    const { sessionState } = await import('./state')
    const { reloadSharedSession, signIn } = await import('./session')
    sessionState.csrf = { headerName: 'X-CSRF-TOKEN', token: 'csrf' }
    const pending = deferred<void>()
    auth.login.mockReturnValue(pending.promise)
    const signingIn = signIn('operator', 'example', captcha)
    const rejected = expect(signingIn).rejects.toMatchObject({ code: 'REQUEST_CANCELLED' })
    reloadSharedSession()
    pending.resolve()
    await rejected
    expect(signal.notify).not.toHaveBeenCalled()
    expect(auth.getMe).not.toHaveBeenCalled()
  })

  it('notifies after successful server login even when the following identity refresh fails', async () => {
    const { ApiRequestError } = await import('../lib/http/error')
    const { sessionState } = await import('./state')
    const { signIn } = await import('./session')
    sessionState.csrf = { headerName: 'X-CSRF-TOKEN', token: 'csrf' }
    auth.login.mockResolvedValue(undefined)
    auth.getCsrf.mockRejectedValue(
      new ApiRequestError('NETWORK_ERROR', 'network unavailable', {
        traceId: '0123456789abcdef0123456789abcdef',
        status: 503,
      }),
    )
    await expect(signIn('operator', 'example', captcha)).rejects.toMatchObject({
      code: 'LOGIN_RESTORE_FAILED',
      traceId: '0123456789abcdef0123456789abcdef',
      status: 503,
    })
    expect(signal.notify).toHaveBeenCalledOnce()
  })

  it('preserves an authentication rejection received while reading the newly established session', async () => {
    const { ApiRequestError } = await import('../lib/http/error')
    const { sessionState } = await import('./state')
    const { signIn } = await import('./session')
    sessionState.csrf = { headerName: 'X-CSRF-TOKEN', token: 'csrf' }
    auth.login.mockResolvedValue(undefined)
    auth.getCsrf.mockRejectedValue(
      new ApiRequestError('SESSION_REPLACED', 'replaced', { status: 401 }),
    )
    await expect(signIn('operator', 'example', captcha)).rejects.toMatchObject({
      code: 'SESSION_REPLACED',
    })
  })

  it.each(['logout', 'password'] as const)(
    'notifies after a successful %s change',
    async (action) => {
      const { signOut, updatePassword } = await import('./session')
      if (action === 'logout') await signOut()
      else await updatePassword('example-old', 'example-new')
      expect(signal.notify).toHaveBeenCalledOnce()
    },
  )

  it('does not broadcast a rejected login', async () => {
    const { sessionState } = await import('./state')
    const { signIn } = await import('./session')
    sessionState.csrf = { headerName: 'X-CSRF-TOKEN', token: 'csrf' }
    auth.login.mockRejectedValue(new Error('rejected'))
    await expect(signIn('operator', 'example', captcha)).rejects.toThrow('rejected')
    expect(signal.notify).not.toHaveBeenCalled()
  })
})
