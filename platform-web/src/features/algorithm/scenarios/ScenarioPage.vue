<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ApiRequestError } from '../../../lib/http/error'
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElEmpty,
  ElFormItem,
  ElInput,
  ElOption,
  ElPopover,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import {
  formatExtraValue,
  formatHitRule,
  resolveDefaults,
  type ExtraParameter,
  type Parameters,
} from '../parameters'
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
const filtered = computed(() => Object.values(filter.value).some((v) => v !== undefined))
const mutation = ref<unknown>(null)
const busy = ref(false)
const form = ref<Scene | null | undefined>(undefined)

async function load() {
  await run(
    async (current) => {
      try {
        return await listScenes({ ...filter.value, page: page.value, size: size.value })
      } catch (cause) {
        if (
          current() &&
          cause instanceof ApiRequestError &&
          ([401, 403].includes(cause.status ?? 0) || cause.code === 'FORBIDDEN')
        ) {
          rows.value = []
          total.value = 0
        }
        throw cause
      }
    },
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
async function usagePage(pageNum: number) {
  if (!usageScene.value) return
  const scene = usageScene.value
  try {
    const result = await sceneUsage(scene.id, pageNum)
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

function sceneExtras(values?: Parameters | null): ExtraParameter[] {
  return values?.extras ?? []
}
</script>

<template>
  <ElDialog
    :model-value="!!usage"
    :title="usageScene ? `「${usageScene.name}」被任务占用` : '场景被任务占用'"
    width="min(660px, 95vw)"
    class="management-dialog"
    append-to-body
    @close="closeUsage"
  >
    <div class="usage-dialog-body">
      <ElAlert
        type="warning"
        show-icon
        :closable="false"
        title="请先在任务管理中移除该场景绑定或删除占用任务；已运行的任务修改后需重新发布生效。"
      />
      <ElTable
        v-if="usage"
        :data="usage.tasks.items"
        border
        empty-text="占用任务不在你的可见范围，请联系任务管理员"
      >
        <ElTableColumn prop="name" label="可查看的任务" min-width="200" show-overflow-tooltip />
        <ElTableColumn label="任务 ID" width="180">
          <template #default="{ row }">
            <span class="sf-mono">{{ row.id }}</span>
          </template>
        </ElTableColumn>
      </ElTable>
      <div v-if="usage && usage.tasks.total > usage.tasks.size" class="usage-pagination">
        <StandardPagination
          :page="usage.tasks.page"
          :size="usage.tasks.size"
          :total="usage.tasks.total"
          :page-sizes="[usage.tasks.size]"
          @change="usagePage"
        />
      </div>
    </div>
    <template #footer>
      <ElButton type="primary" @click="closeUsage">知道了</ElButton>
    </template>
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

    <RequestError v-if="error" :error="error" action="加载场景列表" @retry="load" />
    <RequestError v-else :error="mutation" />

    <TablePanel v-if="!error || rows.length" :initial-loading="loading && !rows.length">
      <template #actions>
        <ElButton type="primary" @click="form = null">新增场景</ElButton>
        <span v-if="total > 0" class="sf-count-pill">共 {{ total }} 个场景</span>
      </template>
      <template #tools>
        <ElButton v-if="!error" :loading="loading" @click="load">刷新</ElButton>
      </template>

      <ElTable v-loading="loading" :data="rows" row-key="id" border>
        <template #empty>
          <ElEmpty :image-size="64" :description="filtered ? '未找到符合条件的场景' : '暂无场景'">
            <ElButton v-if="filtered" @click="reset">清空筛选</ElButton>
          </ElEmpty>
        </template>

        <ElTableColumn prop="name" label="场景名称" min-width="130" show-overflow-tooltip />
        <ElTableColumn label="场景编码" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ row.scenarioCode }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn prop="categoryName" label="分类" min-width="96" show-overflow-tooltip />
        <ElTableColumn label="默认检测设置" min-width="270">
          <template #default="{ row }">
            <div class="param-cell">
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
              <ElPopover
                v-if="sceneExtras(row.contract?.defaults).length"
                trigger="hover"
                placement="top-start"
                :width="300"
              >
                <template #reference>
                  <span class="extra-count-badge">
                    +{{ sceneExtras(row.contract?.defaults).length }} 项扩展参数
                  </span>
                </template>
                <div class="extra-popover-list">
                  <div
                    v-for="ext in sceneExtras(row.contract?.defaults)"
                    :key="ext.key"
                    class="extra-popover-item"
                  >
                    <div class="extra-popover-item__name">
                      <span>{{ ext.label }}</span>
                      <span class="sf-mono extra-popover-item__key">{{ ext.key }}</span>
                    </div>
                    <span class="extra-popover-item__val">
                      {{ formatExtraValue(ext.type, ext.defaultValue) }}
                    </span>
                  </div>
                </div>
              </ElPopover>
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
        <ElTableColumn label="更新时间" width="160">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </ElTableColumn>
        <ElTableColumn
          label="操作"
          width="156"
          fixed="right"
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

      <template v-if="total > 0" #footer>
        <StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load" />
      </template>
    </TablePanel>

    <SceneForm v-if="form !== undefined" :scene="form" @close="form = undefined" @saved="saved" />
  </div>
</template>

<style scoped>
.usage-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.usage-pagination {
  display: flex;
  justify-content: flex-end;
}

.param-cell {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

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

.extra-count-badge {
  display: inline-flex;
  align-items: center;
  align-self: flex-start;
  padding: 1px 8px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-primary-soft);
  border: 1px solid var(--sf-primary-border);
  color: var(--sf-primary);
  font-size: 11px;
  font-weight: 500;
  cursor: default;
}

.extra-popover-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.extra-popover-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: var(--sf-fs-caption);
}

.extra-popover-item__name {
  display: flex;
  flex-direction: column;
  min-width: 0;
  color: var(--sf-text-primary);
  font-weight: 500;
}

.extra-popover-item__key {
  color: var(--sf-text-muted);
  font-weight: 400;
}

.extra-popover-item__val {
  flex-shrink: 0;
  color: var(--sf-text-regular);
  font-weight: 500;
}
</style>
