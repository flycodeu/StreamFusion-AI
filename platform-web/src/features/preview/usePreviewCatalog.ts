import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { CameraGroup } from '../../api/camera-groups/types'
import {
  getPreviewChannel,
  getPreviewDeviceChannels,
  getPreviewDevices,
} from '../../api/preview/api'
import type { PreviewChannel, PreviewDevice } from '../../api/preview/types'
import { usePageScope } from '../../composables/usePageScope'
import { ApiRequestError } from '../../lib/http/error'

interface CatalogQuery {
  deviceMode: boolean
  deviceId?: string
  trialChannelId?: string
}

interface DeviceEntry {
  channels: PreviewChannel[]
  total: number
  trialChannelId?: string
  isCurrent: () => boolean
}

export interface PreviewChildPage {
  channels: PreviewChannel[]
  page: number
  total: number
  loading: boolean
  failed: boolean
}

export function usePreviewCatalog(
  query: () => CatalogQuery,
  openDevice: (entry: DeviceEntry) => Promise<void>,
) {
  const captureScope = usePageScope()
  const devices = ref<PreviewDevice[]>([])
  const groups = ref<CameraGroup[]>([])
  const childPages = ref(new Map<string, PreviewChildPage>())
  const extraChannels = ref<PreviewChannel[]>([])
  const rootPage = ref(0)
  const loadedName = ref<string>()
  const directDevice = ref<string>()
  const loading = ref(false)
  const error = ref<unknown>(null)
  const missingTrialChannel = ref(false)
  const search = ref('')
  const total = ref(0)
  const channels = computed(() => {
    const rows = [...childPages.value.values()].flatMap((page) => page.channels)
    return [
      ...new Map([...extraChannels.value, ...rows].map((item) => [item.channelId, item])).values(),
    ]
  })
  const loadedDeviceCount = computed(() => devices.value.length)
  const deviceTitle = computed(() => channels.value[0]?.deviceName || '相机预览')
  const searching = computed(() => Boolean(search.value.trim()))
  const hasMore = computed(() =>
    query().deviceMode
      ? !!directDevice.value &&
        (childPages.value.get(directDevice.value)?.channels.length ?? total.value) < total.value
      : loadedName.value === search.value.trim() && rootPage.value * 100 < total.value,
  )
  let pending: AbortController | undefined
  const childRequests = new Map<string, AbortController>()
  let searchTimer: ReturnType<typeof globalThis.setTimeout> | undefined

  function invalidate() {
    globalThis.clearTimeout(searchTimer)
    pending?.abort()
    pending = undefined
    for (const [id, request] of childRequests) {
      request.abort()
      const page = childPages.value.get(id)
      if (page) page.loading = false
    }
    childRequests.clear()
    loading.value = false
  }

  function reset() {
    invalidate()
    devices.value = []
    groups.value = []
    extraChannels.value = []
    childPages.value.clear()
    rootPage.value = 0
    loadedName.value = undefined
    directDevice.value = undefined
    total.value = 0
    missingTrialChannel.value = false
    error.value = null
  }

  async function loadDeviceChannels(deviceId: string, append = false) {
    if (!childPages.value.has(deviceId))
      childPages.value.set(deviceId, {
        channels: [],
        page: 0,
        total: 0,
        loading: false,
        failed: false,
      })
    const state = childPages.value.get(deviceId)!
    if (state.loading || (!append && state.page > 0 && !state.failed)) return
    if (state.page * 100 >= state.total && state.page > 0 && !state.failed) return
    const controller = new AbortController()
    const active = captureScope()
    const current = () =>
      active() && childRequests.get(deviceId) === controller && !controller.signal.aborted
    childRequests.set(deviceId, controller)
    state.loading = true
    state.failed = false
    try {
      const result = await getPreviewDeviceChannels(
        deviceId,
        { page: state.page + 1, size: 100 },
        controller.signal,
      )
      if (!current()) return
      state.channels = [
        ...new Map(
          [...state.channels, ...result.items].map((channel) => [channel.channelId, channel]),
        ).values(),
      ]
      state.page = result.page
      state.total = result.total
      if (query().deviceMode && directDevice.value === deviceId) total.value = result.total
    } catch {
      if (current()) state.failed = true
    } finally {
      if (current()) {
        state.loading = false
        childRequests.delete(deviceId)
      }
    }
  }

  async function load(append = false) {
    if (append && (!hasMore.value || loading.value)) return
    const { deviceMode, deviceId, trialChannelId } = query()
    if (append && deviceMode && directDevice.value) {
      await loadDeviceChannels(directDevice.value, true)
      return
    }
    if (!append) {
      invalidate()
      childPages.value.clear()
      directDevice.value = undefined
      rootPage.value = 0
    }
    const controller = new AbortController()
    const active = captureScope()
    pending = controller
    const isCurrent = () => active() && pending === controller && !controller.signal.aborted
    const name = search.value.trim()
    error.value = null
    missingTrialChannel.value = false
    loading.value = true
    try {
      if (!deviceMode) {
        const result = await getPreviewDevices(
          { page: rootPage.value + 1, size: 100, name: name || undefined },
          controller.signal,
        )
        if (!isCurrent()) return
        devices.value = [
          ...new Map(
            [...(append ? devices.value : []), ...result.items].map((item) => [
              item.deviceId,
              item,
            ]),
          ).values(),
        ]
        groups.value = result.groups
        rootPage.value = result.page
        loadedName.value = name
        total.value = result.total
        return
      }
      const trial = trialChannelId
        ? await getPreviewChannel(trialChannelId, controller.signal)
        : null
      if (!isCurrent()) return
      const owner = trial?.deviceId ?? deviceId
      if (!owner || (deviceId && deviceId !== owner)) {
        missingTrialChannel.value = !!trialChannelId
        return
      }
      directDevice.value = owner
      if (trial) {
        include([trial])
        await openDevice({ channels: [trial], total: 1, trialChannelId, isCurrent })
        return
      }
      await loadDeviceChannels(owner)
      if (!isCurrent()) return
      const result = childPages.value.get(owner)
      if (!result || result.failed) throw new Error('preview device channels')
      await openDevice({ channels: result.channels, total: result.total, isCurrent })
    } catch (cause) {
      if (isCurrent()) {
        if (trialChannelId && cause instanceof ApiRequestError && cause.status === 404)
          missingTrialChannel.value = true
        else error.value = cause
      }
    } finally {
      if (isCurrent()) {
        pending = undefined
        loading.value = false
      }
    }
  }

  function include(restored: PreviewChannel[]) {
    extraChannels.value = [
      ...new Map(
        [...extraChannels.value, ...restored].map((channel) => [channel.channelId, channel]),
      ).values(),
    ]
  }

  watch(search, () => {
    invalidate()
    searchTimer = globalThis.setTimeout(() => void load(), 300)
  })
  onBeforeUnmount(invalidate)

  return {
    devices,
    channels,
    groups,
    childPages,
    loading,
    error,
    missingTrialChannel,
    search,
    searching,
    total,
    hasMore,
    loadedDeviceCount,
    deviceTitle,
    load,
    loadDeviceChannels,
    invalidate,
    reset,
    include,
  }
}
