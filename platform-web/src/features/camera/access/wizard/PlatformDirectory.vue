<script setup lang="ts">
import { ref } from 'vue'
import { ElButton, ElTree } from 'element-plus'
import type { TreeInstance } from 'element-plus'
import type Node from 'element-plus/es/components/tree/src/model/node'
import type { LoadFunction } from 'element-plus/es/components/tree/src/tree.type'
import { getPlatformRegions } from '../api/api'
import type { PlatformRegion } from '../api/api'
import type { AccessConnection } from '../api/types'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { formError } from '../../model/forms'
import { usePageScope } from '../../../../composables/usePageScope'

const props = defineProps<{ connection: AccessConnection; disabled: boolean; selected?: string }>()
export type DirectoryState = 'loading' | 'ready' | 'empty' | 'failed'
const emit = defineEmits<{ select: [region: PlatformRegion]; state: [value: DirectoryState] }>()
interface Entry extends PlatformRegion {
  more?: boolean
  nextPage?: number
  leaf?: boolean
}
const tree = ref<TreeInstance>()
const error = ref<unknown>(null)
const rootState = ref<DirectoryState>('loading')
function setRootState(state: DirectoryState) {
  rootState.value = state
  emit('state', state)
}
const treeKey = ref(0)
const loadingMore = ref(false)
const capture = usePageScope()
let loaded = 0
let generation = 0
async function read(parentCode?: string, page = 1): Promise<Entry[]> {
  const current = generation
  if (loaded >= 2000) throw formError('已展开 2000 个区域，请重新加载目录后按需展开。')
  const result = await getPlatformRegions({
    connection: props.connection,
    parentCode,
    page,
    size: 100,
  })
  if (current !== generation) return []
  if (loaded + result.items.length > 2000)
    throw formError('已接近 2000 个区域的显示上限，请重新加载目录后按需展开。')
  loaded += result.items.length
  const entries: Entry[] = [...result.items]
  if (parentCode && page * result.size < result.total)
    entries.push({
      indexCode: `more:${parentCode}:${page}`,
      parentIndexCode: parentCode,
      name: '加载更多区域',
      more: true,
      nextPage: page + 1,
      leaf: true,
    })
  return entries
}
const load: LoadFunction = async (node, resolve, reject) => {
  const active = capture()
  const current = generation
  error.value = null
  if (node.level === 0) setRootState('loading')
  try {
    const rows = await read(node.level === 0 ? undefined : node.data.indexCode)
    if (active() && current === generation) {
      if (node.level === 0) setRootState(rows.length ? 'ready' : 'empty')
      resolve(rows)
    }
  } catch (cause) {
    if (active() && current === generation) {
      if (node.level === 0) setRootState('failed')
      error.value = cause
      reject()
    }
  }
}
async function select(entry: Entry, node: Node) {
  if (props.disabled || loadingMore.value) return
  if (!entry.more) {
    emit('select', entry)
    return
  }
  const active = capture()
  const current = generation
  loadingMore.value = true
  error.value = null
  try {
    const rows = await read(entry.parentIndexCode!, entry.nextPage!)
    const parent = node.parent
    if (!active() || current !== generation || !parent) return
    tree.value?.remove(node)
    for (const row of rows) tree.value?.append(row, parent)
  } catch (cause) {
    if (active() && current === generation) error.value = cause
  } finally {
    if (active()) loadingMore.value = false
  }
}
function reset() {
  generation++
  loaded = 0
  setRootState('loading')
  error.value = null
  treeKey.value++
}
</script>

<template>
  <aside class="platform-directory" aria-label="平台区域目录">
    <header>
      <strong>平台区域</strong
      ><ElButton link type="primary" :disabled="disabled || loadingMore" @click="reset">{{
        error ? '重新加载目录' : '刷新目录'
      }}</ElButton>
    </header>
    <RequestError :error="error" action="加载目录" />
    <ElTree
      v-if="rootState !== 'failed'"
      ref="tree"
      :key="treeKey"
      node-key="indexCode"
      lazy
      :load="load"
      :props="{ label: 'name', isLeaf: 'leaf' }"
      :default-expand-all="false"
      :expand-on-click-node="false"
      :highlight-current="true"
      :current-node-key="selected"
      :empty-text="rootState === 'loading' ? '正在读取区域…' : '暂无可查看的区域'"
      :class="{ 'is-disabled': disabled }"
      @node-click="select"
    >
      <template #default="{ data }"
        ><span :class="{ 'load-more': data.more }" :title="data.name">{{
          data.name
        }}</span></template
      >
    </ElTree>
  </aside>
</template>

<style scoped>
.platform-directory {
  min-width: 0;
  border-right: 1px solid var(--el-border-color-lighter);
  padding-right: 16px;
}
header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.el-tree {
  max-height: 55vh;
  overflow: auto;
}
.el-tree.is-disabled {
  pointer-events: none;
  opacity: 0.65;
}
.el-tree span {
  overflow: hidden;
  text-overflow: ellipsis;
}
.load-more {
  color: var(--el-color-primary);
}
@media (max-width: 760px) {
  .platform-directory {
    border-right: 0;
    border-bottom: 1px solid var(--el-border-color-lighter);
    padding: 0 0 16px;
  }
  .el-tree {
    max-height: 200px;
  }
}
</style>
