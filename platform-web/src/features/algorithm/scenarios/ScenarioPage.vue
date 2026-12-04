<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  ElButton,
  ElEmpty,
  ElDialog,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import { formatHitRule, resolveDefaults, type Parameters } from '../parameters'
import FilterBar from '../../../components/ui/FilterBar.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import TablePanel from '../../../components/table/TablePanel.vue'
import TableActions from '../../../components/table/TableActions.vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { confirmDanger } from '../../../utils/confirm'
import { formatDateTime } from '../../../utils/dateTime'
import type { Scene } from './types'
import CategorySelect from '../categories/CategorySelect.vue'
import { deleteScene, listScenes, toggleScene, sceneUsage } from './api/api'
import SceneForm from './SceneForm.vue'

defineOptions({ name: 'AlgorithmScenarios' })

const keyword = ref('')
const category = ref('')
const enabled = ref<'' | 'true' | 'false'>('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const rows = ref<Scene[]>([])
const filter = ref<{ keyword?: string; category?: string; enabled?: boolean }>({})
const { run, loading, error, captureScope } = useAsyncLoader()
const mutation = ref<unknown>(null)
const busy = ref(false)
const form = ref<Scene | null | undefined>(undefined)

async function load() {
  await run(
    () => listScenes({ ...filter.value, page: page.value, size: size.value }),
    (result) => {
      rows.value = result.items
      total.value = result.total
      if (!rows.value.length && page.value > 1 && (page.value - 1) * size.value >= total.value) {
        page.value = Math.max(1, Math.ceil(total.value / size.value))
        void load()
      }
    },
  )
}

function search() {
  page.value = 1
  filter.value = {
    keyword: keyword.value.trim() || undefined,
    category: category.value || undefined,
    enabled: enabled.value === 'true' ? true : enabled.value === 'false' ? false : undefined,
  }
  void load()
}

function reset() {
  keyword.value = ''
  category.value = ''
  enabled.value = ''
  search()
}

function saved() {
  form.value = undefined
  void load()
}

const usage = ref<Awaited<ReturnType<typeof sceneUsage>>>()
const usageScene = ref<Scene>()
function closeUsage() {
  usage.value = undefined
  usageScene.value = undefined
}
async function usagePage(page: number) {
  if (!usageScene.value) return
  const scene = usageScene.value
  try {
    const result = await sceneUsage(scene.id, page)
    if (usageScene.value?.id === scene.id) usage.value = result
  } catch (e) {
    mutation.value = e
  }
}

async function change(scene: Scene, remove: boolean) {
  if (busy.value) return
  const action = remove ? '删除' : scene.enabled ? '停用' : '启用'
  let message = remove
    ? '删除后无法恢复。'
    : scene.enabled
      ? '停用后，此场景将从启用列表中移除。'
      : '将此场景恢复为启用状态？'
  const alive = captureScope()
  busy.value = true
  mutation.value = null
  try {
    if (remove) {
      const result = await sceneUsage(scene.id)
      if (!alive()) return
      if (result.occupied) {
        usageScene.value = scene
        usage.value = result
        return
      }
      if (result.historical)
        message = '该场景仅有历史引用。移出目录后保留原任务记录，编码可用于新场景。'
    }
    if (!(await confirmDanger(message, action + '场景「' + scene.name + '」', action)) || !alive())
      return
    if (remove) await deleteScene(scene)
    else await toggleScene(scene)
    if (alive()) await load()
  } catch (e) {
    if (alive()) mutation.value = e
  } finally {
    busy.value = false
  }
}

onMounted(load)

function parameterItems(values?: Parameters | null) {
  const effective = resolveDefaults(values)
  return [
    { label: '置信度', value: effective.confidence?.toFixed(2) ?? '—' },
    { label: '持续', value: effective.holdSeconds != null ? `${effective.holdSeconds}s` : '—' },
    {
      label: '冷却',
      value: effective.cooldownSeconds != null ? `${effective.cooldownSeconds}s` : '—',
    },
    { label: '命中', value: formatHitRule(effective.hitRule, effective.overlapFraction) },
  ]
}
</script>

<template>
  <ElDialog
    :model-value="!!usage"
    title="场景被任务占用"
    width="min(620px,95vw)"
    @close="closeUsage"
  >
    <p>请在任务管理中移除绑定或删除占用任务。已发布的任务需重新发布变更。</p>
    <ElTable
      v-if="usage"
      :data="usage.tasks.items"
      empty-text="占用任务不在你的可见范围，请联系任务管理员"
    >
      <ElTableColumn prop="name" label="可查看的任务" /><ElTableColumn prop="id" label="任务 ID" />
    </ElTable>
    <ElButton v-if="usage && usage.tasks.page > 1" @click="usagePage(usage.tasks.page - 1)"
      >上一页</ElButton
    >
    <ElButton
      v-if="usage && usage.tasks.page * usage.tasks.size < usage.tasks.total"
      @click="usagePage(usage.tasks.page + 1)"
      >下一页</ElButton
    >
  </ElDialog>
  <div class="content-page">
    <FilterBar :loading="loading" @search="search" @reset="reset">
      <ElFormItem label="场景">
        <ElInput v-model="keyword" clearable placeholder="名称或编码" />
      </ElFormItem>
      <ElFormItem label="分类">
        <CategorySelect
          v-model="category"
          clearable
          placeholder="全部分类"
          empty-text="暂无分类"
          style="width: 155px"
        />
      </ElFormItem>
      <ElFormItem label="状态">
        <ElSelect v-model="enabled" clearable placeholder="全部状态" style="width: 120px">
          <ElOption label="启用" value="true" />
          <ElOption label="停用" value="false" />
        </ElSelect>
      </ElFormItem>
    </FilterBar>

    <RequestError :error="error || mutation" />

    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions>
        <ElButton type="primary" @click="form = null">新增场景</ElButton>
      </template>
      <template #tools>
        <ElButton :loading="loading" @click="load">刷新</ElButton>
      </template>

      <ElTable v-loading="loading" :data="rows" row-key="id" border>
        <template #empty>
          <ElEmpty
            :image-size="64"
            :description="
              error
                ? '场景列表读取失败'
                : Object.values(filter).some((v) => v !== undefined)
                  ? '未找到符合条件的场景'
                  : '暂无场景'
            "
          >
            <ElButton v-if="error" @click="load">重新加载</ElButton>
            <ElButton v-else-if="Object.values(filter).some((v) => v !== undefined)" @click="reset">
              清除筛选
            </ElButton>
            <ElButton v-else @click="form = null">新增场景</ElButton>
          </ElEmpty>
        </template>

        <ElTableColumn prop="name" label="场景名称" min-width="120" show-overflow-tooltip />
        <ElTableColumn label="场景编码" min-width="125" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ row.scenarioCode }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn prop="categoryName" label="分类" min-width="92" show-overflow-tooltip />
        <ElTableColumn label="布控默认参数" min-width="290">
          <template #default="{ row }">
            <div class="param-matrix">
              <div
                v-for="item in parameterItems(row.contract?.defaults)"
                :key="item.label"
                class="param-chip"
              >
                <span class="param-chip__label">{{ item.label }}</span>
                <span class="param-chip__value">{{ item.value }}</span>
              </div>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="状态" width="76" align="center">
          <template #default="{ row }">
            <ElTag :type="row.enabled ? 'success' : 'info'" effect="plain">
              {{ row.enabled ? '启用' : '停用' }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="更新时间" min-width="150">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </ElTableColumn>
        <ElTableColumn
          label="操作"
          width="156"
          class-name="table-actions-column"
          :resizable="false"
        >
          <template #default="{ row }">
            <TableActions compact>
              <ElButton link type="primary" @click="form = row as Scene">编辑</ElButton>
              <ElButton link :disabled="busy" @click="change(row as Scene, false)">
                {{ row.enabled ? '停用' : '启用' }}
              </ElButton>
              <ElButton link type="danger" :disabled="busy" @click="change(row as Scene, true)">
                删除
              </ElButton>
            </TableActions>
          </template>
        </ElTableColumn>
      </ElTable>

      <template #footer>
        <StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load" />
      </template>
    </TablePanel>

    <SceneForm v-if="form !== undefined" :scene="form" @close="form = undefined" @saved="saved" />
  </div>
</template>

<style scoped>
.param-matrix {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 5px 8px;
}

.param-chip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  min-width: 0;
  padding: 3px 8px;
  border-radius: 5px;
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border-light);
  font-size: var(--sf-fs-caption);
  line-height: 1.4;
}

.param-chip__label {
  flex-shrink: 0;
  color: var(--sf-text-secondary);
}

.param-chip__value {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
  color: var(--sf-text-primary);
  font-variant-numeric: tabular-nums;
}
</style>
