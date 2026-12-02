/**
 * Composable managing preview node Ops catalogs, direct ZLM listings, and local runtime status.
 */
import { onBeforeUnmount, onMounted, ref, watch, type ComputedRef } from 'vue'
import { getMediaRuntime } from '../../runtime/api/api'
import type { MediaRuntimeCandidate } from '../../runtime/api/types'
import { getDirectZlmInstances, getOpsPreviewInstances, getOpsZlmInstances } from '../api/api'

export function usePreviewNodeCatalogs(
  canManage: ComputedRef<boolean>,
  captureScope: () => () => boolean,
) {
  function createCatalogResource<T>(fetcher: (signal: globalThis.AbortSignal) => Promise<T>) {
    const data = ref<T | null>(null)
    const loading = ref(false)
    const failure = ref<unknown>(null)
    let controller: globalThis.AbortController | undefined

    function reset() {
      controller?.abort()
      controller = undefined
      loading.value = false
      failure.value = null
      data.value = null
    }

    async function load(replacePending = false) {
      if (!canManage.value || (loading.value && !replacePending)) return
      const active = captureScope()
      controller?.abort()
      const next = new globalThis.AbortController()
      controller = next
      loading.value = true
      failure.value = null
      data.value = null
      try {
        const value = await fetcher(next.signal)
        if (active() && !next.signal.aborted && canManage.value) data.value = value
      } catch (cause) {
        if (active() && !next.signal.aborted && canManage.value) failure.value = cause
      } finally {
        if (controller === next) loading.value = false
      }
    }

    return { data, loading, failure, load, reset, abort: () => controller?.abort() }
  }

  const localZlm = ref<MediaRuntimeCandidate | null>(null)
  const opsCatalog = createCatalogResource(getOpsPreviewInstances)
  const opsZlmCatalog = createCatalogResource(getOpsZlmInstances)
  const directCatalog = createCatalogResource(getDirectZlmInstances)
  let runtimeController: globalThis.AbortController | undefined

  async function loadLocalZlm() {
    const active = captureScope()
    const nextController = new globalThis.AbortController()
    runtimeController = nextController
    try {
      const runtime = await getMediaRuntime(nextController.signal)
      if (active() && !nextController.signal.aborted)
        localZlm.value =
          runtime.candidates.find((candidate) => candidate.id === runtime.selected.zlmId) ?? null
    } catch {
      // Node status remains available when local software inspection fails.
    }
  }

  function loadManagementCatalogs() {
    void opsCatalog.load()
    void opsZlmCatalog.load()
    void directCatalog.load()
  }

  function resetCatalogs() {
    opsCatalog.reset()
    opsZlmCatalog.reset()
    directCatalog.reset()
  }

  function abortRuntime() {
    runtimeController?.abort()
    runtimeController = undefined
  }

  onBeforeUnmount(() => {
    abortRuntime()
    opsCatalog.abort()
    opsZlmCatalog.abort()
    directCatalog.abort()
  })

  onMounted(() => void loadLocalZlm())

  watch(
    canManage,
    (enabled) => {
      if (enabled) loadManagementCatalogs()
      else resetCatalogs()
    },
    { immediate: true },
  )

  return {
    localZlm,
    opsCatalog,
    opsZlmCatalog,
    directCatalog,
    loadLocalZlm,
    loadManagementCatalogs,
    resetCatalogs,
    abortRuntime,
  }
}
