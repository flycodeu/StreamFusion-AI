import { ref } from 'vue'
import { getCameraDevices, getCameraOptions, type CameraSearch } from './api/api'
import type { CameraDeviceGroup } from './api/types'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { sessionState } from '../../../session/state'

export function useCameraDevicePage(
  query: () => CameraSearch,
  setPage: (page: number) => void,
  onLoaded: (items: CameraDeviceGroup[], requested: CameraSearch) => void,
) {
  const rows = ref<CameraDeviceGroup[]>([])
  const total = ref(0)
  const canManage = ref(false)
  const storageReady = ref(true)
  const { run, loading, error } = useAsyncLoader()
  let optionsEpoch: number | undefined

  async function loadDevices(refreshOptions: boolean) {
    const requested = query()
    const epoch = sessionState.epoch
    const readOptions = refreshOptions || optionsEpoch !== epoch
    await run(
      () =>
        Promise.all([
          getCameraDevices(requested),
          readOptions ? getCameraOptions() : Promise.resolve(null),
        ]),
      async ([result, options]) => {
        if (options) {
          canManage.value = options.canManageShared
          storageReady.value = options.manualStorageReady
          optionsEpoch = epoch
        }
        const lastPage = Math.max(1, Math.ceil(result.total / requested.size))
        if (requested.page > lastPage) {
          setPage(lastPage)
          await loadDevices(false)
          return
        }
        rows.value = result.items
        total.value = result.total
        onLoaded(result.items, requested)
      },
    )
  }

  return { rows, total, canManage, storageReady, loading, error, loadDevices }
}
