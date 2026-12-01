import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import * as api from './api/api'
import type { StorageInstance, StorageOptions } from './api/types'

export const storageViews = [
  { key: 'files', label: '文件库' },
  { key: 'resources', label: '资源概览' },
  { key: 'checks', label: '连接检测' },
  { key: 'settings', label: '设置' },
] as const
type View = (typeof storageViews)[number]['key']

export function useStorageWorkspace() {
  const route = useRoute(),
    router = useRouter()
  const currentView = computed<View>(() =>
    storageViews.some((v) => v.key === route.query.view) ? (route.query.view as View) : 'files',
  )
  const instances = ref<StorageInstance[]>([]),
    instance = ref<StorageInstance | null>(null),
    selectedId = ref('')
  const listPage = ref(1),
    listSize = ref(20),
    total = ref(0),
    keyword = ref(''),
    search = ref('')
  const loading = ref(false),
    error = ref<unknown>(null),
    editor = ref(false),
    editing = ref<StorageInstance | null>(null)
  const options = ref<StorageOptions>({
    networkPolicies: [],
    credentialProtectionReady: false,
    deleteReady: false,
    deleteReason: '',
  })
  let sequence = 0,
    listing = 0,
    editingSequence = 0,
    refreshing = 0,
    disposed = false
  onBeforeUnmount(() => {
    disposed = true
    sequence++
    listing++
  })
  function navigate(view: View) {
    void router.replace({ query: { ...route.query, view: view === 'files' ? undefined : view } })
  }
  async function select(id: string) {
    selectedId.value = id
    const current = ++sequence
    instance.value = null
    error.value = null
    loading.value = !!id
    if (!id) return
    loading.value = true
    try {
      const value = await api.getInstance(id)
      if (!disposed && current === sequence) instance.value = value
    } catch (e) {
      if (!disposed && current === sequence) error.value = e
    } finally {
      if (!disposed && current === sequence) loading.value = false
    }
  }
  async function loadInstances() {
    const current = ++listing
    loading.value = true
    error.value = null
    try {
      const result = await api.listInstances(listPage.value, search.value, listSize.value)
      if (disposed || current !== listing) return
      if (listPage.value > 1 && !result.items.length) {
        listPage.value--
        await loadInstances()
        return
      }
      instances.value = result.items
      total.value = result.total
    } catch (e) {
      if (!disposed && current === listing) error.value = e
    } finally {
      if (!disposed && current === listing) loading.value = false
    }
  }
  function enter(id: string) {
    void router.push({ query: { instance: id } })
  }
  function back() {
    void router.push({ query: {} })
  }
  function query() {
    search.value = keyword.value.trim()
    listPage.value = 1
    void loadInstances()
  }
  function resetSearch() {
    keyword.value = ''
    query()
  }
  async function saved() {
    if (selectedId.value) await refresh()
    else await loadInstances()
  }
  async function refresh() {
    const revision = ++refreshing
    const current = sequence,
      id = selectedId.value
    if (!id) return
    try {
      const value = await api.getInstance(id)
      if (!disposed && current === sequence && revision === refreshing && id === selectedId.value) {
        instance.value = value
        error.value = null
      }
    } catch (e) {
      if (!disposed && current === sequence) error.value = e
    }
  }
  async function edit(row: StorageInstance | null) {
    const current = ++editingSequence
    error.value = null
    try {
      const value = row ? await api.getInstance(row.instanceId) : null
      if (!disposed && current === editingSequence) {
        editing.value = value
        editor.value = true
      }
    } catch (e) {
      error.value = e
    }
  }
  watch(currentView, () => {
    if (instance.value) void refresh()
  })
  watch(
    () => route.query.instance,
    (value) => {
      const id = typeof value === 'string' && /^[1-9]\d*$/.test(value) ? value : ''
      void select(id)
      if (!id) void loadInstances()
    },
    { immediate: true },
  )
  onMounted(async () => {
    try {
      options.value = await api.getOptions()
    } catch (e) {
      if (!disposed) error.value = e
    }
  })

  return {
    currentView,
    instances,
    instance,
    selectedId,
    listPage,
    listSize,
    total,
    keyword,
    loading,
    error,
    editor,
    editing,
    options,
    navigate,
    loadInstances,
    enter,
    back,
    query,
    resetSearch,
    saved,
    refresh,
    edit,
  }
}
