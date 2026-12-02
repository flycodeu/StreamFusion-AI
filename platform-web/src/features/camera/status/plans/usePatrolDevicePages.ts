import { computed, onScopeDispose, ref, watch, type Ref } from 'vue'
import { getPatrolDevices, type PatrolDevice } from '../api/planTargets'
import { usePageScope } from '../../../../composables/usePageScope'
import { sessionState } from '../../../../session/state'
import { mergePatrolDevices } from './patrolSelection'

export interface DevicePage {
  items: PatrolDevice[]
  page: number
  total: number
  loading: boolean
  error: unknown
}

function emptyPage(): DevicePage {
  return { items: [], page: 0, total: 0, loading: false, error: null }
}

export function usePatrolDevicePages(
  name: Ref<string>,
  locked: Readonly<Ref<boolean>>,
  loadError: Ref<unknown>,
) {
  const pages = ref(new Map<string, DevicePage>())
  const searchPage = ref(emptyPage())
  const searching = computed(() => Boolean(name.value.trim()))
  const capture = usePageScope()
  const groupRequests = new Map<string, AbortController>()
  let searchRequest: AbortController | undefined
  let timer: ReturnType<typeof globalThis.setTimeout> | undefined

  function canLoad(page: DevicePage, size: number) {
    return !locked.value && !page.loading && (!page.page || page.page * size < page.total)
  }

  async function loadGroup(groupId: string) {
    if (locked.value || searching.value) return
    if (!pages.value.has(groupId)) pages.value.set(groupId, emptyPage())
    const page = pages.value.get(groupId)!
    if (!canLoad(page, 50)) return
    const controller = new globalThis.AbortController()
    groupRequests.set(groupId, controller)
    const active = capture()
    const current = () =>
      active() && !controller.signal.aborted && pages.value.get(groupId) === page
    page.loading = true
    page.error = null
    loadError.value = null
    try {
      const result = await getPatrolDevices(
        { page: page.page + 1, size: 50, groupId },
        controller.signal,
      )
      if (!current()) return
      page.items = mergePatrolDevices(page.items, result.items)
      page.page++
      page.total = result.total
    } catch (cause) {
      if (current()) page.error = loadError.value = cause
    } finally {
      if (groupRequests.get(groupId) === controller) groupRequests.delete(groupId)
      if (current()) page.loading = false
    }
  }

  async function searchMore() {
    const page = searchPage.value
    const keyword = name.value.trim()
    if (!keyword || !canLoad(page, 20)) return
    const controller = (searchRequest = new globalThis.AbortController())
    const active = capture()
    const current = () =>
      active() &&
      !controller.signal.aborted &&
      searchPage.value === page &&
      name.value.trim() === keyword
    page.loading = true
    page.error = null
    try {
      const result = await getPatrolDevices(
        { page: page.page + 1, size: 20, name: keyword },
        controller.signal,
      )
      if (!current()) return
      page.items = mergePatrolDevices(page.items, result.items)
      page.page++
      page.total = result.total
    } catch (cause) {
      if (current()) page.error = cause
    } finally {
      if (searchRequest === controller) searchRequest = undefined
      if (current()) page.loading = false
    }
  }

  function cancelRequests() {
    globalThis.clearTimeout(timer)
    searchRequest?.abort()
    for (const [key, request] of groupRequests) {
      request.abort()
      const page = pages.value.get(key)
      if (page) page.loading = false
    }
    groupRequests.clear()
  }

  watch(name, () => {
    cancelRequests()
    searchPage.value = emptyPage()
    loadError.value = null
    const active = capture()
    if (searching.value)
      timer = globalThis.setTimeout(() => {
        if (active()) void searchMore()
      }, 200)
  })
  watch(locked, (value) => {
    if (!value && searching.value && !searchPage.value.page && !searchPage.value.error)
      void searchMore()
  })
  watch(
    () => sessionState.epoch,
    () => {
      cancelRequests()
      pages.value.clear()
      searchPage.value = emptyPage()
      loadError.value = null
    },
  )
  onScopeDispose(cancelRequests)

  return { pages, searchPage, searching, loadGroup, searchMore }
}
