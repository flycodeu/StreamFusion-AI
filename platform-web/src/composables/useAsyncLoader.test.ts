import { describe, expect, it } from 'vitest'
import { effectScope } from 'vue'
import { useAsyncLoader } from './useAsyncLoader'

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

describe('useAsyncLoader', () => {
  it('discards stale responses when a newer load starts and clears loading cleanly', async () => {
    const scope = effectScope()
    const loader = scope.run(() => useAsyncLoader())!
    const first = deferred<string>()
    const second = deferred<string>()
    const applied: string[] = []

    const p1 = loader.run(
      () => first.promise,
      (v) => {
        applied.push(v)
      },
    )
    const p2 = loader.run(
      () => second.promise,
      (v) => {
        applied.push(v)
      },
    )

    expect(loader.loading.value).toBe(true)
    expect(loader.revision()).toBe(2)
    first.resolve('stale')
    await p1
    expect(applied).toEqual([])
    expect(loader.loading.value).toBe(true)

    second.resolve('latest')
    await p2
    expect(applied).toEqual(['latest'])
    expect(loader.loading.value).toBe(false)
    expect(loader.error.value).toBeNull()
    scope.stop()
  })

  it('ignores errors resolved after the page scope is disposed', async () => {
    const scope = effectScope()
    const loader = scope.run(() => useAsyncLoader())!
    const pending = deferred<string>()
    const runPromise = loader.run(() => pending.promise)

    scope.stop()
    pending.reject(new Error('network'))
    await runPromise
    expect(loader.error.value).toBeNull()
  })
})
