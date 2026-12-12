<script setup lang="ts">
import { computed, onMounted, onScopeDispose, ref, watch } from 'vue'
import { ElButton, ElCheckbox, ElIcon, ElInput } from 'element-plus'
import { ArrowDown, ArrowRight, Folder, Search, VideoCamera } from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { usePageScope } from '../../../composables/usePageScope'
import { options } from './api'
import { allVisible, type Option, type Scope } from './model'
import { ancestry, singleScope, toggleScope, type TreeItem } from './scope'

const scope = defineModel<Scope>({ required: true })
const emit = defineEmits<{ selectName: [name: string] }>()
function selectItem(item: TreeItem) {
  emit('selectName', item.name)
  scope.value = singleScope(item)
}
const props = defineProps<{ taskView?: boolean; refreshKey?: number }>()
const groups = ref<Option[]>([])
const groupMap = computed(() => new Map(groups.value.map((g) => [g.id, g])))
const open = ref(new Set<string>())
type Branch = { items: Option[]; page: number; total: number }
const branches = ref(new Map<string, Branch>())
const busy = ref(new Set<string>())
const parents = new Map<string, string | null>()
const branchErrors = ref(new Map<string, unknown>())
const capture = usePageScope()
const initial = useAsyncLoader()
const searching = useAsyncLoader()
const keyword = ref('')
const pendingSearch = ref(false)
const matches = ref<Branch>({ items: [], page: 0, total: 0 })
let timer: ReturnType<typeof globalThis.setTimeout> | undefined
const root = '0'

function treeOptions(kind: 'GROUP' | 'CAMERA', filters: Parameters<typeof options>[1]) {
  return options(kind, filters, props.taskView ? '/algorithm/tasks/camera-options' : undefined)
}

async function loadCameras(parentId: string) {
  if (busy.value.has(parentId)) return
  const prior = branches.value.get(parentId)
  if (prior && prior.items.length >= prior.total) return
  busy.value.add(parentId)
  branchErrors.value.delete(parentId)
  const alive = capture()
  try {
    const page = await treeOptions('CAMERA', { parentId, page: (prior?.page ?? 0) + 1, size: 50 })
    if (!alive()) return
    for (const row of page.items) parents.set(row.id, row.parentId)
    branches.value.set(parentId, {
      items: [...(prior?.items ?? []), ...page.items],
      page: page.page,
      total: page.total,
    })
  } catch (e) {
    if (alive()) branchErrors.value.set(parentId, e)
  } finally {
    if (alive()) busy.value.delete(parentId)
  }
}

function initialize() {
  void initial.run(
    async (guard) => {
      let p = 1
      const items: Option[] = []
      while (guard()) {
        const page = await treeOptions('GROUP', { page: p, size: 100 })
        items.push(...page.items)
        if (!page.items.length || items.length >= page.total) break
        p++
      }
      return items
    },
    (result) => {
      groups.value = result
      const first = result.find((group) => group.parentId === null)
      if (first && !open.value.size) expand(first.id)
    },
  )
  void loadCameras(root)
}

function find(text: string, append = false) {
  const prior = matches.value
  return searching.run(
    () => treeOptions('CAMERA', { keyword: text, page: append ? prior.page + 1 : 1, size: 50 }),
    (page) => {
      if (keyword.value.trim() !== text) return
      for (const row of page.items) parents.set(row.id, row.parentId)
      matches.value = {
        items: [...(append ? prior.items : []), ...page.items],
        page: page.page,
        total: page.total,
      }
    },
  )
}
watch(keyword, (text) => {
  globalThis.clearTimeout(timer)
  matches.value = { items: [], page: 0, total: 0 }
  pendingSearch.value = !!text.trim()
  if (text.trim())
    timer = globalThis.setTimeout(() => {
      pendingSearch.value = false
      void find(text.trim())
    }, 200)
})
onScopeDispose(() => globalThis.clearTimeout(timer))
onMounted(initialize)
watch(
  () => props.refreshKey,
  () => {
    // Refresh the group counts and the open branches while keeping the filter selection.
    for (const id of [root, ...open.value]) {
      if (busy.value.has(id)) continue
      branches.value.delete(id)
      if (id !== root) void loadCameras(id)
    }
    initialize()
    if (keyword.value.trim()) void find(keyword.value.trim())
  },
)

type Row =
  | { item: TreeItem; depth: number; expanded: boolean }
  | { parent: string; depth: number; loading: boolean }
const rows = computed<Row[]>(() => {
  const text = keyword.value.trim().toLocaleLowerCase()
  const visibleGroups = new Set<string>()
  const searchCameras = new Map<string, Option[]>()
  const groupsByParent = new Map<string, Option[]>()
  for (const group of groups.value) {
    const parent = group.parentId ?? root
    const items = groupsByParent.get(parent) ?? []
    items.push(group)
    groupsByParent.set(parent, items)
    if (text && group.name.toLocaleLowerCase().includes(text))
      ancestry(group.id, groupMap.value).forEach((id) => visibleGroups.add(id))
  }
  if (text)
    for (const cam of matches.value.items) {
      const parent = cam.parentId ?? root
      const siblings = searchCameras.get(parent) ?? []
      siblings.push(cam)
      searchCameras.set(parent, siblings)
      ancestry(cam.parentId, groupMap.value).forEach((id) => visibleGroups.add(id))
    }
  const result: Row[] = []
  function place(parent: string, depth: number) {
    if (depth > 16) return
    for (const group of groupsByParent.get(parent) ?? []) {
      if (text && !visibleGroups.has(group.id)) continue
      const expanded = text ? true : open.value.has(group.id)
      result.push({ item: { ...group, kind: 'GROUP' }, depth, expanded })
      if (expanded) place(group.id, depth + 1)
    }
    const branch = branches.value.get(parent)
    for (const cam of (text ? searchCameras.get(parent) : branch?.items) ?? [])
      result.push({ item: { ...cam, kind: 'CAMERA' }, depth, expanded: false })
    if (!text && (!branch || branch.items.length < branch.total))
      result.push({ parent, depth, loading: busy.value.has(parent) })
  }
  place(root, 0)
  return result
})

function expand(groupId: string) {
  if (open.value.has(groupId)) open.value.delete(groupId)
  else {
    open.value.add(groupId)
    if (!branches.value.has(groupId)) void loadCameras(groupId)
  }
}
function inherited(item: TreeItem) {
  return ancestry(item.parentId, groupMap.value).some((id) => scope.value.groupIds.includes(id))
}
function checked(item: TreeItem) {
  return (
    inherited(item) ||
    (item.kind === 'GROUP' ? scope.value.groupIds : scope.value.cameraIds).includes(item.id)
  )
}
const partialGroups = computed(() => {
  const result = new Set<string>()
  for (const group of scope.value.groupIds)
    ancestry(groupMap.value.get(group)?.parentId ?? null, groupMap.value).forEach((id) =>
      result.add(id),
    )
  for (const cam of scope.value.cameraIds)
    ancestry(parents.get(cam) ?? null, groupMap.value).forEach((id) => result.add(id))
  return result
})
</script>

<template>
  <aside class="scope-tree" :aria-label="taskView ? '任务相机' : '相机范围'">
    <h2>{{ taskView ? '任务相机' : '相机范围' }}</h2>
    <ElInput
      v-model="keyword"
      aria-label="搜索分组或相机"
      placeholder="搜索分组或相机"
      clearable
      :prefix-icon="Search"
    />
    <div class="scope-tools">
      <small v-if="taskView">运行中 / 总任务</small>
      <small v-else-if="scope.scopeMode === 'ALL_VISIBLE'">全部可见相机</small>
      <small v-else-if="scope.groupIds.length || scope.cameraIds.length"
        >已选 {{ scope.groupIds.length }} 个分组、{{ scope.cameraIds.length }} 路相机</small
      >
      <small v-else>尚未选择相机</small>
      <ElButton
        v-if="scope.scopeMode === 'SELECTED'"
        link
        type="primary"
        @click="scope = allVisible()"
      >
        {{ taskView ? '清除选择' : '查看全部' }}
      </ElButton>
    </div>
    <RequestError
      v-if="initial.error.value"
      :error="initial.error.value"
      action="加载分组"
      @retry="initialize"
    />
    <RequestError
      v-if="keyword.trim() && !pendingSearch && searching.error.value"
      :error="searching.error.value"
      action="搜索相机"
      @retry="find(keyword.trim())"
    />
    <div class="scope-items" aria-label="分组和相机">
      <div
        v-for="row in rows"
        :key="'item' in row ? row.item.kind + row.item.id : 'more' + row.parent"
        class="scope-row"
        :style="{ paddingInlineStart: row.depth * 14 + 'px' }"
      >
        <template v-if="'item' in row">
          <button
            v-if="row.item.kind === 'GROUP' && !keyword.trim()"
            class="expander"
            type="button"
            :aria-label="(row.expanded ? '收起' : '展开') + row.item.name"
            :aria-expanded="row.expanded"
            @click="expand(row.item.id)"
          >
            <ElIcon><component :is="row.expanded ? ArrowDown : ArrowRight" /></ElIcon>
          </button>
          <span v-else class="expander"></span>
          <ElCheckbox
            v-if="!taskView"
            :aria-label="'勾选' + row.item.name"
            :model-value="checked(row.item)"
            :indeterminate="
              row.item.kind === 'GROUP' && !checked(row.item) && partialGroups.has(row.item.id)
            "
            :disabled="inherited(row.item)"
            @change="scope = toggleScope(scope, row.item, groupMap, parents)"
          />
          <button
            type="button"
            class="scope-name"
            :title="row.item.name"
            :aria-pressed="checked(row.item)"
            @click="selectItem(row.item)"
          >
            <ElIcon><component :is="row.item.kind === 'GROUP' ? Folder : VideoCamera" /></ElIcon
            ><span>{{ row.item.name }}</span>
          </button>
          <span v-if="row.item.taskCount != null" class="scope-count">
            <strong>{{ row.item.runningCount }}</strong> / {{ row.item.taskCount }}
          </span>
        </template>
        <RequestError
          v-else-if="branchErrors.has(row.parent)"
          :error="branchErrors.get(row.parent)"
          action="加载相机"
          @retry="loadCameras(row.parent)"
        />
        <ElButton v-else link :loading="row.loading" @click="loadCameras(row.parent)"
          >加载相机</ElButton
        >
      </div>
      <ElButton
        v-if="keyword.trim() && matches.items.length < matches.total"
        link
        :loading="searching.loading.value"
        @click="find(keyword.trim(), true)"
        >更多匹配相机</ElButton
      >
      <small v-if="pendingSearch || (keyword.trim() && searching.loading.value)">正在搜索…</small>
      <template
        v-else-if="
          !rows.length &&
          !initial.loading.value &&
          !initial.error.value &&
          !(keyword.trim() && searching.error.value)
        "
      >
        <small>{{
          keyword.trim()
            ? '未找到匹配的分组或相机'
            : taskView
              ? '暂无已配置任务的相机'
              : '暂无可查看的相机'
        }}</small>
        <ElButton v-if="keyword.trim()" link type="primary" @click="keyword = ''"
          >清空搜索</ElButton
        >
      </template>
    </div>
  </aside>
</template>
<style scoped>
.scope-tree {
  padding: 14px;
  min-width: 0;
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-lg);
  align-self: start;
}
.scope-tree h2 {
  margin: 0 0 12px;
  font-size: var(--sf-fs-section);
}
.scope-tools {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-top: 8px;
}
.scope-tools .el-button {
  margin-inline-start: auto;
}
.scope-items {
  margin-top: 8px;
  max-height: 65vh;
  overflow: auto;
}
.scope-row {
  display: flex;
  align-items: center;
  min-height: 36px;
  gap: 4px;
}
.scope-row :deep(.el-checkbox) {
  margin: 0;
  height: auto;
}
.expander,
.scope-name {
  border: 0;
  background: transparent;
  color: inherit;
  cursor: pointer;
  padding: 3px;
  display: inline-flex;
  align-items: center;
}
.expander {
  width: 20px;
  flex: none;
}
.scope-name {
  gap: 6px;
  min-width: 0;
  text-align: start;
  font: inherit;
}
.scope-name span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.scope-name:hover,
.scope-name[aria-pressed='true'] {
  color: var(--el-color-primary);
}
.scope-count {
  flex: none;
  margin-inline-start: auto;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
  font-variant-numeric: tabular-nums;
}
small {
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-regular);
}
</style>
