import { ref, type Ref } from 'vue'
import { usePageScope } from './usePageScope'

export interface AsyncLoader {
  loading: Ref<boolean>
  error: Ref<unknown>
  captureScope: () => () => boolean
  revision: () => number
  run: <T>(
    task: (guard: () => boolean) => Promise<T>,
    onSuccess?: (result: T) => void | Promise<void>,
  ) => Promise<void>
}

/**
 * Race-safe async loader composable encapsulating monotonic sequence guarding, page-unmount scope
 * checks, and standard `loading` / `error` state management.
 */
export function useAsyncLoader(): AsyncLoader {
  const loading = ref(false)
  const error = ref<unknown>(null)
  const captureScope = usePageScope()
  let sequence = 0

  async function run<T>(
    task: (guard: () => boolean) => Promise<T>,
    onSuccess?: (result: T) => void | Promise<void>,
  ): Promise<void> {
    const current = ++sequence
    const inScope = captureScope()
    const guard = () => current === sequence && inScope()
    loading.value = true
    error.value = null
    try {
      const result = await task(guard)
      if (!guard()) return
      if (onSuccess) await onSuccess(result)
    } catch (cause) {
      if (guard()) error.value = cause
    } finally {
      if (guard()) loading.value = false
    }
  }

  return {
    loading,
    error,
    captureScope,
    revision: () => sequence,
    run,
  }
}
